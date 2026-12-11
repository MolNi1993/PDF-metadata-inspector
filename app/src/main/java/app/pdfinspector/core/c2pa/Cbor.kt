package app.pdfinspector.core.c2pa

import java.io.ByteArrayOutputStream
import java.math.BigInteger

/** CBOR tag wrapper (RFC 8949). */
data class CborTag(val tag: Long, val value: Any?)

/** CBOR simple value other than true/false/null (e.g. undefined = 23). */
data class CborSimple(val value: Int)

class CborException(msg: String) : Exception(msg)

/**
 * Minimal, defensive CBOR decoder. Maps become LinkedHashMap (keys keep their CBOR
 * type: String, Long, …), byte strings ByteArray, integers Long (or BigInteger),
 * floats Double. Nesting and sizes are bounded to survive hostile input.
 */
class CborReader(private val b: ByteArray, private var pos: Int = 0, private val end: Int = b.size) {
    private var depth = 0

    fun position() = pos
    fun atEnd() = pos >= end

    fun read(): Any? {
        if (pos >= end) throw CborException("unexpected end")
        if (++depth > 64) throw CborException("nesting too deep")
        try {
            val ib = b[pos++].toInt() and 0xff
            val major = ib ushr 5
            val ai = ib and 0x1f
            return when (major) {
                0 -> arg(ai).let { if (it is BigInteger) it else it }
                1 -> when (val v = arg(ai)) {
                    is Long -> if (v >= 0) -1 - v else BigInteger.valueOf(-1).subtract(BigInteger(java.lang.Long.toUnsignedString(v)))
                    is BigInteger -> BigInteger.valueOf(-1).subtract(v)
                    else -> throw CborException("bad negative")
                }
                2 -> if (ai == 31) indefBytes(2) else bytes(len(ai))
                3 -> if (ai == 31) String(indefBytes(3), Charsets.UTF_8) else String(bytes(len(ai)), Charsets.UTF_8)
                4 -> {
                    val list = ArrayList<Any?>()
                    if (ai == 31) { while (peekBreak().not()) list.add(read()); pos++ }
                    else { val n = len(ai); if (n > 1_000_000) throw CborException("array too large"); repeat(n) { list.add(read()) } }
                    list
                }
                5 -> {
                    val map = LinkedHashMap<Any?, Any?>()
                    if (ai == 31) { while (peekBreak().not()) { val k = read(); map[keyOf(k)] = read() }; pos++ }
                    else { val n = len(ai); if (n > 1_000_000) throw CborException("map too large"); repeat(n) { val k = read(); map[keyOf(k)] = read() } }
                    map
                }
                6 -> { val t = arg(ai); CborTag((t as? Long) ?: -1L, read()) }
                7 -> when (ai) {
                    20 -> false; 21 -> true; 22 -> null; 23 -> CborSimple(23)
                    24 -> CborSimple(b[pos++].toInt() and 0xff)
                    25 -> half(u(2).toInt())
                    26 -> java.lang.Float.intBitsToFloat(u(4).toInt()).toDouble()
                    27 -> java.lang.Double.longBitsToDouble(u(8))
                    else -> if (ai < 20) CborSimple(ai) else throw CborException("bad simple $ai")
                }
                else -> throw CborException("bad major")
            }
        } finally { depth-- }
    }

    private fun keyOf(k: Any?): Any? = if (k is ByteArray) Base.hex(k) else k

    private fun peekBreak(): Boolean { if (pos >= end) throw CborException("unexpected end"); return (b[pos].toInt() and 0xff) == 0xff }

    private fun indefBytes(major: Int): ByteArray {
        val out = ByteArrayOutputStream()
        while (!peekBreak()) {
            val ib = b[pos++].toInt() and 0xff
            if (ib ushr 5 != major) throw CborException("bad chunk")
            out.write(bytes(len(ib and 0x1f)))
        }
        pos++
        return out.toByteArray()
    }

    private fun u(n: Int): Long {
        if (pos + n > end) throw CborException("unexpected end")
        var v = 0L
        repeat(n) { v = (v shl 8) or (b[pos++].toLong() and 0xff) }
        return v
    }

    private fun arg(ai: Int): Any = when {
        ai < 24 -> ai.toLong()
        ai == 24 -> u(1); ai == 25 -> u(2); ai == 26 -> u(4)
        ai == 27 -> { val v = u(8); if (v < 0) BigInteger(java.lang.Long.toUnsignedString(v)) else v }
        else -> throw CborException("bad additional info $ai")
    }

    private fun len(ai: Int): Int {
        val v = arg(ai)
        val l = (v as? Long) ?: throw CborException("length too large")
        if (l < 0 || l > Int.MAX_VALUE) throw CborException("length too large")
        return l.toInt()
    }

    private fun bytes(n: Int): ByteArray {
        if (n < 0 || pos + n > end) throw CborException("unexpected end")
        val r = b.copyOfRange(pos, pos + n); pos += n; return r
    }

    private fun half(h: Int): Double {
        val exp = (h shr 10) and 0x1f; val mant = h and 0x3ff
        val v = when (exp) { 0 -> mant * Math.pow(2.0, -24.0); 31 -> if (mant == 0) Double.POSITIVE_INFINITY else Double.NaN; else -> (mant + 1024) * Math.pow(2.0, exp - 25.0) }
        return if (h and 0x8000 != 0) -v else v
    }

    companion object {
        fun decode(b: ByteArray, off: Int = 0, end: Int = b.size): Any? = CborReader(b, off, end).read()
    }
}

/** Tiny canonical CBOR encoder (enough for COSE Sig_structure). */
class CborWriter {
    private val out = ByteArrayOutputStream()
    private fun head(major: Int, v: Long) {
        val m = major shl 5
        when {
            v < 24 -> out.write(m or v.toInt())
            v < 0x100 -> { out.write(m or 24); out.write(v.toInt()) }
            v < 0x10000 -> { out.write(m or 25); out.write((v shr 8).toInt()); out.write(v.toInt() and 0xff) }
            v < 0x100000000L -> { out.write(m or 26); for (s in 24 downTo 0 step 8) out.write(((v shr s) and 0xff).toInt()) }
            else -> { out.write(m or 27); for (s in 56 downTo 0 step 8) out.write(((v shr s) and 0xff).toInt()) }
        }
    }
    fun array(n: Int) = apply { head(4, n.toLong()) }
    fun text(s: String) = apply { val bb = s.toByteArray(Charsets.UTF_8); head(3, bb.size.toLong()); out.write(bb) }
    fun bytes(bb: ByteArray) = apply { head(2, bb.size.toLong()); out.write(bb) }
    fun toByteArray(): ByteArray = out.toByteArray()
}

object Base {
    fun hex(b: ByteArray, max: Int = Int.MAX_VALUE) = app.pdfinspector.core.util.Fmt.hex(b, max)
}

/** Helpers to navigate decoded CBOR. */
object Cb {
    fun map(v: Any?): Map<Any?, Any?>? = when (v) { is Map<*, *> -> @Suppress("UNCHECKED_CAST") (v as Map<Any?, Any?>); is CborTag -> map(v.value); else -> null }
    fun list(v: Any?): List<Any?>? = when (v) { is List<*> -> v; is CborTag -> list(v.value); else -> null }
    fun str(v: Any?): String? = when (v) { is String -> v; is CborTag -> str(v.value); null -> null; is ByteArray -> null; else -> v.toString() }
    fun bytes(v: Any?): ByteArray? = when (v) { is ByteArray -> v; is CborTag -> bytes(v.value); else -> null }
    fun long(v: Any?): Long? = when (v) { is Long -> v; is Int -> v.toLong(); is BigInteger -> v.toLong(); is Double -> v.toLong(); else -> null }
    fun get(m: Map<Any?, Any?>?, vararg keys: Any?): Any? { if (m == null) return null; for (k in keys) if (m.containsKey(k)) return m[k]; return null }

    /** Human readable rendering (JSON-like) with size limits. */
    fun render(v: Any?, indent: String = "", maxBytes: Int = 64): String = when (v) {
        null -> "null"
        is String -> "\"" + v + "\""
        is ByteArray -> if (v.size > maxBytes) "h'" + Base.hex(v, maxBytes) + "'" else "h'" + Base.hex(v) + "'"
        is Map<*, *> -> if (v.isEmpty()) "{}" else v.entries.joinToString(",\n", "{\n", "\n$indent}") { (k, x) -> "$indent  ${if (k is String) "\"$k\"" else k}: ${render(x, "$indent  ", maxBytes)}" }
        is List<*> -> if (v.isEmpty()) "[]" else v.joinToString(",\n", "[\n", "\n$indent]") { "$indent  " + render(it, "$indent  ", maxBytes) }
        is CborTag -> "${v.tag}(" + render(v.value, indent, maxBytes) + ")"
        else -> v.toString()
    }

    /** Walk all (path, leaf) pairs. */
    fun walk(v: Any?, path: String, out: (String, Any?) -> Unit) {
        when (v) {
            is Map<*, *> -> for ((k, x) in v) walk(x, if (path.isEmpty()) k.toString() else "$path.$k", out)
            is List<*> -> v.forEachIndexed { i, x -> walk(x, "$path[$i]", out) }
            is CborTag -> walk(v.value, path, out)
            else -> out(path, v)
        }
    }
}
