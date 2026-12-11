package app.pdfinspector.core.c2pa

import app.pdfinspector.core.util.Bytes
import app.pdfinspector.core.util.Fmt
import java.io.ByteArrayOutputStream

/**
 * JUMBF (ISO/IEC 19566-5) box tree. All offsets refer to [src].
 */
sealed class JNode(val src: ByteArray, val start: Int, val headerLen: Int, val length: Int, val type: String) {
    val payloadStart get() = start + headerLen
    val payloadEnd get() = start + length
    fun payload(): ByteArray = src.copyOfRange(payloadStart, payloadEnd)
    fun whole(): ByteArray = src.copyOfRange(start, payloadEnd)
}

class JBox(src: ByteArray, start: Int, headerLen: Int, length: Int, type: String) : JNode(src, start, headerLen, length, type)

class JSuper(
    src: ByteArray, start: Int, headerLen: Int, length: Int,
    val uuid: ByteArray,
    val toggles: Int,
    val label: String?,
    val id: Long?,
    val hash: ByteArray?,
    val children: List<JNode>,
) : JNode(src, start, headerLen, length, "jumb") {
    val uuidHex: String get() = Fmt.hex(uuid)
    /** First 4 UUID bytes as ASCII, e.g. "c2pa", "c2ma", "cbor". */
    val uuidTag: String get() = String(uuid, 0, 4, Charsets.ISO_8859_1)
    fun child(label: String): JSuper? = children.filterIsInstance<JSuper>().firstOrNull { it.label == label }
    fun supers(): List<JSuper> = children.filterIsInstance<JSuper>()
    fun contentBoxes(): List<JBox> = children.filterIsInstance<JBox>().filter { it.type != "jumd" }
    fun firstContent(type: String): JBox? = contentBoxes().firstOrNull { it.type == type }
}

object Jumbf {
    /** 16-byte C2PA UUID suffix: XXXXXXXX-0011-0010-8000-00AA00389B71 */
    private val SUFFIX = byteArrayOf(0x00, 0x11, 0x00, 0x10, 0x80.toByte(), 0x00, 0x00, 0xAA.toByte(), 0x00, 0x38, 0x9B.toByte(), 0x71)
    val UUID_STORE = byteArrayOf(0x63, 0x32, 0x70, 0x61) + SUFFIX   // "c2pa"
    val BMFF_C2PA_UUID = hex("d8fec3d61b0e483c92975828877ec481")
    val XMP_UUID = hex("be7acfcb97a942e89c71999491e3afac")
    val EXIF_UUID = "JpgTiffExif->JP2".toByteArray(Charsets.ISO_8859_1)

    fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    fun parse(src: ByteArray, from: Int = 0, to: Int = src.size, depth: Int = 0): List<JNode> {
        val out = ArrayList<JNode>()
        var p = from
        while (p + 8 <= to) {
            var len = Bytes.u32be(src, p)
            val type = String(src, p + 4, 4, Charsets.ISO_8859_1)
            var hl = 8
            if (len == 1L) { if (p + 16 > to) break; len = Bytes.u64be(src, p + 8); hl = 16 }
            else if (len == 0L) len = (to - p).toLong()
            if (len < hl || p + len > to) break
            val l = len.toInt()
            if (type == "jumb" && depth < 32) {
                val node = parseSuper(src, p, hl, l, depth)
                if (node != null) out.add(node) else out.add(JBox(src, p, hl, l, type))
            } else out.add(JBox(src, p, hl, l, type))
            p += l
        }
        return out
    }

    private fun parseSuper(src: ByteArray, start: Int, hl: Int, len: Int, depth: Int): JSuper? {
        val kids = parse(src, start + hl, start + len, depth + 1)
        val d = kids.firstOrNull() as? JBox ?: return null
        if (d.type != "jumd") return null
        val ps = d.payloadStart; val pe = d.payloadEnd
        if (pe - ps < 17) return null
        val uuid = src.copyOfRange(ps, ps + 16)
        val toggles = src[ps + 16].toInt() and 0xff
        var q = ps + 17
        var label: String? = null
        if (toggles and 0x02 != 0) {
            var z = q; while (z < pe && src[z].toInt() != 0) z++
            label = String(src, q, z - q, Charsets.UTF_8); q = minOf(z + 1, pe)
        }
        var id: Long? = null
        if (toggles and 0x04 != 0 && q + 4 <= pe) { id = Bytes.u32be(src, q); q += 4 }
        var hash: ByteArray? = null
        if (toggles and 0x08 != 0 && q + 32 <= pe) { hash = src.copyOfRange(q, q + 32); q += 32 }
        return JSuper(src, start, hl, len, uuid, toggles, label, id, hash, kids)
    }

    fun isC2paStore(n: JNode?): Boolean = n is JSuper && n.uuid.contentEquals(UUID_STORE)

    /** Raw buffer that begins with a JUMBF superbox ('jumb' at offset 4). */
    fun looksLikeJumbf(b: ByteArray, off: Int = 0): Boolean =
        b.size >= off + 32 && b[off + 4] == 'j'.code.toByte() && b[off + 5] == 'u'.code.toByte() && b[off + 6] == 'm'.code.toByte() && b[off + 7] == 'b'.code.toByte()

    /** A located manifest store with the container format it was found in. */
    data class Found(val store: JSuper, val container: String, val offsetInContainer: Long, val note: String? = null)

    fun findIn(b: ByteArray): List<Found> {
        val r = ArrayList<Found>()
        when {
            looksLikeJumbf(b) -> parse(b).forEach { if (isC2paStore(it)) r.add(Found(it as JSuper, "JUMBF", 0)) }
            b.size > 4 && (b[0].toInt() and 0xff) == 0xFF && (b[1].toInt() and 0xff) == 0xD8 -> r.addAll(fromJpeg(b))
            b.size > 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() -> r.addAll(fromPng(b))
            isSfnt(b) -> r.addAll(fromSfnt(b))
            b.size > 12 && String(b, 4, 4, Charsets.ISO_8859_1).let { it == "jP  " || it == "ftyp" } -> r.addAll(fromBoxes(b))
        }
        if (r.isEmpty()) r.addAll(scan(b))
        return r
    }

    /** JPEG: APP11 segments, CI "JP", grouped by box instance (En) and ordered by Z. */
    fun fromJpeg(b: ByteArray): List<Found> {
        data class Seg(val en: Int, val z: Long, val data: ByteArray, val off: Int)
        val segs = ArrayList<Seg>()
        var p = 2
        while (p + 4 <= b.size) {
            if ((b[p].toInt() and 0xff) != 0xFF) { p++; continue }
            val m = b[p + 1].toInt() and 0xff
            if (m == 0xD8 || m == 0x01 || m in 0xD0..0xD7) { p += 2; continue }
            if (m == 0xD9 || m == 0xDA) break
            val l = Bytes.u16be(b, p + 2)
            if (l < 2 || p + 2 + l > b.size) break
            if (m == 0xEB && l >= 10 && b[p + 4] == 'J'.code.toByte() && b[p + 5] == 'P'.code.toByte()) {
                val en = Bytes.u16be(b, p + 6)
                val z = Bytes.u32be(b, p + 8)
                segs.add(Seg(en, z, b.copyOfRange(p + 12, p + 2 + l), p))
            }
            p += 2 + l
        }
        val r = ArrayList<Found>()
        for ((en, list) in segs.groupBy { it.en }) {
            val sorted = list.sortedBy { it.z }
            val out = ByteArrayOutputStream()
            sorted.forEachIndexed { i, s ->
                if (i == 0) out.write(s.data)
                else {
                    // continuation segments repeat LBox/TBox (and XLBox)
                    val skip = if (s.data.size >= 16 && Bytes.u32be(s.data, 0) == 1L) 16 else 8
                    if (s.data.size > skip) out.write(s.data, skip, s.data.size - skip)
                }
            }
            val all = out.toByteArray()
            parse(all).forEach { if (isC2paStore(it)) r.add(Found(it as JSuper, "JPEG APP11", sorted.first().off.toLong(), "En=$en, ${sorted.size}")) }
        }
        return r
    }

    fun fromPng(b: ByteArray): List<Found> {
        val r = ArrayList<Found>()
        var p = 8
        while (p + 12 <= b.size) {
            val l = Bytes.u32be(b, p).toInt()
            val t = String(b, p + 4, 4, Charsets.ISO_8859_1)
            if (l < 0 || p + 12 + l > b.size) break
            if (t == "caBX") {
                val data = b.copyOfRange(p + 8, p + 8 + l)
                parse(data).forEach { if (isC2paStore(it)) r.add(Found(it as JSuper, "PNG caBX", p.toLong())) }
            }
            if (t == "IEND") break
            p += 12 + l
        }
        return r
    }

    /** ISO BMFF / JPEG 2000 top-level boxes ('jumb' or C2PA 'uuid'). */
    fun fromBoxes(b: ByteArray): List<Found> {
        val r = ArrayList<Found>()
        for (n in parse(b)) {
            if (isC2paStore(n)) r.add(Found(n as JSuper, "JP2/BMFF jumb", n.start.toLong()))
            if (n.type == "uuid" && n.length > n.headerLen + 16 && b.copyOfRange(n.payloadStart, n.payloadStart + 16).contentEquals(BMFF_C2PA_UUID)) {
                var q = n.payloadStart + 16 + 4
                while (q < n.payloadEnd && b[q].toInt() != 0) q++
                q += 1 + 8
                if (q < n.payloadEnd) parse(b, q, n.payloadEnd).forEach { if (isC2paStore(it)) r.add(Found(it as JSuper, "BMFF uuid", n.start.toLong())) }
            }
        }
        return r
    }

    fun isSfnt(b: ByteArray): Boolean {
        if (b.size < 12) return false
        val tag = Bytes.u32be(b, 0)
        return tag == 0x00010000L || tag == 0x4F54544FL /*OTTO*/ || tag == 0x74727565L /*true*/
    }

    /** OpenType/TrueType font with a 'C2PA' table. */
    fun fromSfnt(b: ByteArray): List<Found> {
        val r = ArrayList<Found>()
        val num = Bytes.u16be(b, 4)
        for (i in 0 until num) {
            val rec = 12 + i * 16
            if (rec + 16 > b.size) break
            val tag = String(b, rec, 4, Charsets.ISO_8859_1)
            if (tag == "C2PA") {
                val off = Bytes.u32be(b, rec + 8).toInt(); val len = Bytes.u32be(b, rec + 12).toInt()
                if (off < 0 || off + len > b.size || len < 20) continue
                val msOff = Bytes.u32be(b, off + 12).toInt(); val msLen = Bytes.u32be(b, off + 16).toInt()
                val base = off + msOff
                if (msLen > 0 && base >= 0 && base + msLen <= b.size)
                    parse(b, base, base + msLen).forEach { if (isC2paStore(it)) r.add(Found(it as JSuper, "OpenType C2PA", base.toLong())) }
            }
        }
        return r
    }

    /** Last resort: find 'jumb' superboxes whose description carries the C2PA store UUID. */
    fun scan(b: ByteArray): List<Found> {
        val r = ArrayList<Found>()
        val pat = "jumd".toByteArray(Charsets.ISO_8859_1) + UUID_STORE
        for (i in Bytes.allIndexes(b, pat)) {
            // superbox header is 8 bytes before the jumd box header (4 bytes before 'jumd')
            val jumdStart = i - 4
            val superStart = jumdStart - 8
            if (superStart < 0 || !looksLikeJumbf(b, superStart)) continue
            parse(b, superStart, b.size).firstOrNull()?.let { if (isC2paStore(it)) r.add(Found(it as JSuper, "Scan", superStart.toLong())) }
        }
        return r
    }
}
