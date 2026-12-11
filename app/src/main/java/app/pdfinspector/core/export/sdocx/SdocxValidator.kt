package app.pdfinspector.core.export.sdocx

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Inflater

/**
 * Structural validation of a written .sdocx container before it is reported
 * as successful. Checks the ZIP container, the complete integrity chain
 * (note hash → pageIdInfo → page hashes → page signatures), the media manifest
 * (files present, SHA-256 matching), both end tags and the rich-text structure
 * of note.note (frame chains, text-common records, image spans, bind IDs).
 */
object SdocxValidator {

    data class Result(val ok: Boolean, val errors: List<String>, val info: List<String>)

    private class Entry(val name: String, val method: Int, val crc: Long, val csize: Long, val usize: Long, val localOffset: Long)

    fun validate(file: File): Result {
        val errors = ArrayList<String>()
        val info = ArrayList<String>()
        try {
            RandomAccessFile(file, "r").use { raf -> validateInternal(raf, errors, info) }
        } catch (e: Exception) {
            errors.add("Ausnahme bei der Prüfung: ${e.javaClass.simpleName}: ${e.message}")
        }
        return Result(errors.isEmpty(), errors, info)
    }

    private fun validateInternal(raf: RandomAccessFile, errors: MutableList<String>, info: MutableList<String>) {
        val len = raf.length()
        if (len < 100) { errors.add("Datei zu klein"); return }

        // ---- locate EOCD (trailing end tag follows it) -----------------------------------
        val tailLen = minOf(len, 70_000L).toInt()
        val tail = ByteArray(tailLen); raf.seek(len - tailLen); raf.readFully(tail)
        val tb = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        var eocd = -1
        for (i in tailLen - 22 downTo 0) {
            if (tb.getInt(i) == 0x06054b50) {
                val cdSize = tb.getInt(i + 12).toLong() and 0xffffffffL
                val cdOff = tb.getInt(i + 16).toLong() and 0xffffffffL
                if (cdOff + cdSize == len - tailLen + i) { eocd = i; break }
            }
        }
        if (eocd < 0) { errors.add("ZIP-Verzeichnisende (EOCD) nicht gefunden"); return }
        val count = tb.getShort(eocd + 10).toInt() and 0xffff
        val cdSize = tb.getInt(eocd + 12).toLong() and 0xffffffffL
        val cdOff = tb.getInt(eocd + 16).toLong() and 0xffffffffL
        val commentLen = tb.getShort(eocd + 20).toInt() and 0xffff
        val trailer = tail.copyOfRange(eocd + 22 + commentLen, tailLen)

        val cd = ByteArray(cdSize.toInt()); raf.seek(cdOff); raf.readFully(cd)
        val cb = ByteBuffer.wrap(cd).order(ByteOrder.LITTLE_ENDIAN)
        val entries = LinkedHashMap<String, Entry>()
        var p = 0
        repeat(count) {
            if (cb.getInt(p) != 0x02014b50) { errors.add("Beschädigter ZIP-Zentraleintrag"); return }
            val method = cb.getShort(p + 10).toInt() and 0xffff
            val crc = cb.getInt(p + 16).toLong() and 0xffffffffL
            val csize = cb.getInt(p + 20).toLong() and 0xffffffffL
            val usize = cb.getInt(p + 24).toLong() and 0xffffffffL
            val nl = cb.getShort(p + 28).toInt() and 0xffff
            val xl = cb.getShort(p + 30).toInt() and 0xffff
            val cl = cb.getShort(p + 32).toInt() and 0xffff
            val off = cb.getInt(p + 42).toLong() and 0xffffffffL
            val name = String(cd, p + 46, nl, Charsets.UTF_8)
            entries[name] = Entry(name, method, crc, csize, usize, off)
            p += 46 + nl + xl + cl
        }
        info.add("ZIP-Einträge: ${entries.size}")

        fun read(name: String, limit: Long = 64L * 1024 * 1024): ByteArray? {
            val e = entries[name] ?: return null
            if (e.usize > limit) return null
            raf.seek(e.localOffset)
            val lh = ByteArray(30); raf.readFully(lh)
            val lb = ByteBuffer.wrap(lh).order(ByteOrder.LITTLE_ENDIAN)
            if (lb.getInt(0) != 0x04034b50) { errors.add("$name: lokaler Header fehlt"); return null }
            val dataStart = e.localOffset + 30 + (lb.getShort(26).toInt() and 0xffff) + (lb.getShort(28).toInt() and 0xffff)
            val comp = ByteArray(e.csize.toInt()); raf.seek(dataStart); raf.readFully(comp)
            val data = when (e.method) {
                0 -> comp
                8 -> {
                    val inf = Inflater(true); inf.setInput(comp)
                    val out = ByteArrayOutputStream(e.usize.toInt().coerceAtLeast(16)); val buf = ByteArray(65536)
                    while (!inf.finished()) { val n = inf.inflate(buf); if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break; out.write(buf, 0, n) }
                    inf.end(); out.toByteArray()
                }
                else -> { errors.add("$name: unbekannte Kompression ${e.method}"); return null }
            }
            val crc = CRC32().apply { update(data) }.value
            if (crc != e.crc || data.size.toLong() != e.usize) errors.add("$name: CRC/Größe stimmt nicht")
            return data
        }

        for (req in listOf("note.note", "pageIdInfo.dat", "media/mediaInfo.dat", "end_tag.bin")) {
            if (!entries.containsKey(req)) errors.add("Pflichteintrag fehlt: $req")
        }
        if (errors.isNotEmpty()) return

        // ---- note.note + integrity chain ---------------------------------------------------
        val note = read("note.note") ?: run { errors.add("note.note nicht lesbar"); return }
        val noteHash = sha256(note, 0, note.size - 32)
        if (!noteHash.contentEquals(note.copyOfRange(note.size - 32, note.size))) errors.add("note.note: SHA-256-Trailer falsch")
        val pid = read("pageIdInfo.dat") ?: run { errors.add("pageIdInfo.dat nicht lesbar"); return }
        if (!pid.copyOfRange(0, 32).contentEquals(noteHash)) errors.add("pageIdInfo.dat: Notiz-Hash stimmt nicht")
        val pr = Rd(pid, 32)
        val pages = pr.u16()
        if (pages < 1) errors.add("Keine Seiten im Manifest")
        repeat(pages) {
            val id = pr.utf16u16(); val h = pr.bytes(32)
            val page = read("$id.page")
            if (page == null) { errors.add("Seite fehlt: $id.page"); return@repeat }
            validatePage(id, page, h, errors)
        }
        if (pr.remaining() != 0) errors.add("pageIdInfo.dat: überzählige Bytes")
        info.add("Seiten: $pages")

        // ---- media manifest --------------------------------------------------------------------
        val mi = read("media/mediaInfo.dat")!!
        val bindIds = HashSet<Int>()
        runCatching {
            val r = Rd(mi, 0)
            val fmt = r.u32()
            val n = r.u16()
            repeat(n) {
                val size = r.u32().toInt(); val start = r.pos
                val bind = r.i32(); val fname = r.utf16u16()
                val hashLen = 64
                val hash = String(r.bytes(hashLen), Charsets.US_ASCII)
                r.u16(); r.i64(); r.u8()
                if (r.pos - start != size) errors.add("mediaInfo: Datensatzgröße stimmt nicht ($fname)")
                val data = read("media/$fname", 256L * 1024 * 1024)
                if (data == null) errors.add("Mediendatei fehlt: $fname")
                else if (hex(sha256(data, 0, data.size)) != hash) errors.add("Mediendatei-Hash falsch: $fname")
                bindIds.add(bind)
            }
            if (String(r.bytes(4), Charsets.US_ASCII) != "EOFX") errors.add("mediaInfo: EOFX-Signatur fehlt")
            info.add("Medien: $n (Format $fmt)")
        }.onFailure { errors.add("mediaInfo.dat nicht lesbar: ${it.message}") }

        // ---- end tags ------------------------------------------------------------------------------
        val et = read("end_tag.bin")!!
        checkEndTag("end_tag.bin", et, errors)
        if (trailer.isEmpty()) errors.add("Angehängter End-Tag nach dem ZIP fehlt") else checkEndTag("angehängter End-Tag", trailer, errors)

        // ---- note structure ------------------------------------------------------------------------
        runCatching { validateNote(note, bindIds, errors, info) }
            .onFailure { errors.add("note.note Struktur fehlerhaft: ${it.message}") }
    }

    private fun validatePage(id: String, page: ByteArray, manifestHash: ByteArray, errors: MutableList<String>) {
        val sig = "Page for SAMSUNG S-Pen SDK".toByteArray(Charsets.US_ASCII)
        if (page.size < 100 || !page.copyOfRange(page.size - 26, page.size).contentEquals(sig)) { errors.add("$id.page: Signatur fehlt"); return }
        val stored = page.copyOfRange(page.size - 58, page.size - 26)
        if (!stored.contentEquals(manifestHash)) errors.add("$id.page: Seiten-Hash ≠ Manifest")
        val r = Rd(page, 0)
        val layerOff = r.u32().toInt()
        r.u32(); r.mask(); r.mask()
        r.u32(); r.u32(); r.u32(); r.u32(); r.u32()
        val pageId = r.utf16u16(); val pageTime = r.i64()
        if (pageId != id) errors.add("$id.page: UUID im Header weicht ab")
        val lr = Rd(page, layerOff)
        val layers = lr.u16(); lr.u16()
        val layerHashes = ArrayList<ByteArray>()
        repeat(layers) {
            val start = lr.pos
            val hsize = lr.u32().toInt(); val flexAbs = lr.u32().toInt(); lr.mask(); val fm = lr.mask()
            lr.pos = flexAbs
            var uuid = ""; var time = 0L
            if (fm.isNotEmpty() && fm[0].toInt() and 0x04 != 0) lr.utf16u16()
            if (fm.isNotEmpty() && fm[0].toInt() and 0x08 != 0) uuid = lr.utf16u16()
            if (fm.isNotEmpty() && fm[0].toInt() and 0x10 != 0) time = lr.i64()
            lr.pos = start + hsize
            val objects = lr.u32()
            if (objects != 0L) { errors.add("$id.page: Objekte nicht erwartet"); return }
            val h = lr.bytes(32)
            val expect = sha256(identity(uuid, time))
            if (!h.contentEquals(expect)) errors.add("$id.page: Ebenen-Hash falsch")
            layerHashes.add(h)
        }
        val acc = layerHashes.fold(ByteArray(0)) { a, b -> a + b } + identity(pageId, pageTime)
        if (!sha256(acc).contentEquals(stored)) errors.add("$id.page: Seiten-Hash falsch berechnet")
    }

    private fun checkEndTag(label: String, b: ByteArray, errors: MutableList<String>) {
        val sig = "Document for S-Pen SDK".toByteArray(Charsets.US_ASCII)
        if (b.size < 30) { errors.add("$label: zu kurz"); return }
        val size = (b[0].toInt() and 0xff) or ((b[1].toInt() and 0xff) shl 8)
        if (size + 2 != b.size) errors.add("$label: Größenfeld ($size) passt nicht zu ${b.size} Bytes")
        if (!b.copyOfRange(b.size - 22, b.size).contentEquals(sig)) errors.add("$label: Signatur fehlt")
    }

    private fun validateNote(note: ByteArray, bindIds: Set<Int>, errors: MutableList<String>, info: MutableList<String>) {
        val r = Rd(note, 0)
        val flexOff = r.u32().toInt()
        r.mask(); r.mask()
        val fmt = r.u32(); r.utf16u16(); r.u32(); r.i64(); r.i64()
        val w = r.u32(); val h = r.u32(); r.u32(); r.u32(); r.u32()
        val titleSize = r.u32().toInt(); val titleEnd = r.pos + titleSize
        val title = parseTextObject(Rd(note, r.pos, titleEnd), bindIds, errors, "Titel")
        r.pos = titleEnd
        val bodySize = r.u32().toInt(); val bodyEnd = r.pos + bodySize
        val body = parseTextObject(Rd(note, r.pos, bodyEnd), bindIds, errors, "Text")
        r.pos = bodyEnd
        r.u32(); r.u32()
        if (r.pos != flexOff) errors.add("note.note: festes Datenende ${r.pos} ≠ Offset $flexOff")
        info.add("Format $fmt, Fläche ${w}×$h, Titel „${title.take(60)}“, Text ${body.length} Zeichen")
    }

    /** Returns the text; validates frames 0 + 6 + 7 + 2 and the text-common payload. */
    private fun parseTextObject(r: Rd, bindIds: Set<Int>, errors: MutableList<String>, label: String): String {
        val kinds = ArrayList<Int>()
        var text = ""
        while (r.remaining() > 0) {
            val start = r.pos
            val size = r.u32().toInt(); val kind = r.i16(); val flexOff = r.u32().toInt(); r.mask(); val fm = r.mask()
            if (size < 12 || start + size > r.end) throw IllegalStateException("$label: Frame $kind hat ungültige Größe")
            kinds.add(kind)
            if (kind == 7 && fm.isNotEmpty() && fm[0].toInt() and 1 != 0) {
                val fr = Rd(r.b, start + flexOff, start + size)
                val cs = fr.u32().toInt()
                text = parseCommon(Rd(r.b, fr.pos, fr.pos + cs), bindIds, errors, label)
            }
            r.pos = start + size
        }
        if (kinds != listOf(0, 6, 7, 2)) errors.add("$label: Frame-Kette $kinds statt [0, 6, 7, 2]")
        return text
    }

    private fun parseCommon(c: Rd, bindIds: Set<Int>, errors: MutableList<String>, label: String): String {
        val text = c.utf16u32()
        val spans = c.u32().toInt()
        repeat(spans) {
            val sz = c.u16(); val s = Rd(c.b, c.pos, c.pos + sz); s.u32(); val a = s.u32(); val e = s.u32()
            if (a > e || e > text.length) errors.add("$label: Stilbereich $a–$e außerhalb des Textes")
            c.pos += sz
        }
        val paras = c.u32().toInt()
        val paragraphCount = text.count { it == '\n' } + 1
        repeat(paras) {
            val sz = c.u16(); val s = Rd(c.b, c.pos, c.pos + sz); s.u32(); s.u32(); val e = s.u32()
            if (e > paragraphCount) errors.add("$label: Absatzindex $e > $paragraphCount")
            c.pos += sz
        }
        repeat(4) { c.f32() }; c.u8()
        if (c.remaining() >= 2) {
            val n = c.u16()
            var prevStart = 0
            repeat(n) {
                val s = c.i32(); val l = c.i32()
                // Samsung itself writes slightly overlapping sections around embedded objects,
                // so only ordering and bounds are enforced.
                if (s < prevStart || s < 0 || l < 0 || s + l > text.length) errors.add("$label: ungültiger Seitenabschnitt $s+$l (Text ${text.length})")
                prevStart = s
            }
        }
        if (c.remaining() >= 8) {
            val flags = c.u32(); c.u32()
            if (flags and 1L != 0L) {
                val n = c.u32().toInt()
                repeat(n) {
                    val ss = c.u32().toInt(); val start = c.pos
                    val os = c.u32().toInt(); val type = c.u32().toInt()
                    val obj = Rd(c.b, c.pos, c.pos + os)
                    c.pos += os
                    val idx = c.i32(); c.u32(); c.u32()
                    if (c.pos - start != ss) errors.add("$label: Objektbereich-Größe falsch")
                    if (idx !in text.indices || text[idx] != '￼') errors.add("$label: Objekt-Anker $idx zeigt nicht auf U+FFFC")
                    if (type == 3) validateImageObject(obj, bindIds, errors)
                }
            }
        }
        if (c.remaining() != 0) errors.add("$label: ${c.remaining()} unerwartete Bytes im Text-Block")
        return text
    }

    private fun validateImageObject(r: Rd, bindIds: Set<Int>, errors: MutableList<String>) {
        val kinds = ArrayList<Int>()
        while (r.remaining() > 0) {
            val start = r.pos
            val size = r.u32().toInt(); val kind = r.i16(); val flexOff = r.u32().toInt(); r.mask(); val fm = r.mask()
            kinds.add(kind)
            if (kind == 7 && fm.isNotEmpty() && fm[0].toInt() and 0x20 != 0) {
                val fr = Rd(r.b, start + flexOff, start + size)
                val effSize = fr.u32().toInt(); val effType = fr.u8(); fr.u8()
                val bind = fr.i32()
                if (effType != 2 || effSize != 62) errors.add("Bild: unerwarteter Füllungseffekt")
                if (bind !in bindIds) errors.add("Bild: Medien-ID $bind nicht im Manifest")
            }
            r.pos = start + size
        }
        if (kinds != listOf(0, 6, 7, 3)) errors.add("Bild: Frame-Kette $kinds statt [0, 6, 7, 3]")
    }

    // -------------------------------------------------------------------------------------------

    private class Rd(val b: ByteArray, var pos: Int, val end: Int = b.size) {
        private val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        fun remaining() = end - pos
        private fun need(n: Int) { if (pos + n > end) throw IndexOutOfBoundsException("Lesen über Datensatzende ($pos+$n > $end)") }
        fun u8(): Int { need(1); return b[pos++].toInt() and 0xff }
        fun u16(): Int { need(2); val v = bb.getShort(pos).toInt() and 0xffff; pos += 2; return v }
        fun i16(): Int { need(2); val v = bb.getShort(pos).toInt(); pos += 2; return v }
        fun u32(): Long { need(4); val v = bb.getInt(pos).toLong() and 0xffffffffL; pos += 4; return v }
        fun i32(): Int { need(4); val v = bb.getInt(pos); pos += 4; return v }
        fun i64(): Long { need(8); val v = bb.getLong(pos); pos += 8; return v }
        fun f32(): Float { need(4); val v = bb.getFloat(pos); pos += 4; return v }
        fun bytes(n: Int): ByteArray { need(n); val v = b.copyOfRange(pos, pos + n); pos += n; return v }
        fun mask(): ByteArray = bytes(u8())
        fun utf16u16(): String { val n = u16(); return String(bytes(n * 2), Charsets.UTF_16LE) }
        fun utf16u32(): String { val n = u32().toInt(); return String(bytes(n * 2), Charsets.UTF_16LE) }
    }

    private fun identity(id: String, t: Long) = sha256((id + t.toString()).toByteArray(Charsets.UTF_8))
    private fun sha256(b: ByteArray, off: Int = 0, len: Int = b.size) = MessageDigest.getInstance("SHA-256").apply { update(b, off, len) }.digest()
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
