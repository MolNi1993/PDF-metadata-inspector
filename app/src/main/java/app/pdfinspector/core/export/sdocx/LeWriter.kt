package app.pdfinspector.core.export.sdocx

import java.io.ByteArrayOutputStream

/** Little-endian byte writer used for all SDOCX/WDoc records. */
class LeWriter(initial: Int = 256) {
    private val out = ByteArrayOutputStream(initial)

    val size: Int get() = out.size()

    fun u8(v: Int) = apply { out.write(v and 0xff) }
    fun u16(v: Int) = apply { out.write(v and 0xff); out.write((v ushr 8) and 0xff) }
    fun u32(v: Long) = apply { for (i in 0 until 4) out.write(((v ushr (8 * i)) and 0xff).toInt()) }
    fun u32(v: Int) = u32(v.toLong() and 0xffffffffL)
    fun i32(v: Int) = u32(v.toLong() and 0xffffffffL)
    fun i64(v: Long) = apply { for (i in 0 until 8) out.write(((v ushr (8 * i)) and 0xff).toInt()) }
    fun f32(v: Float) = i32(java.lang.Float.floatToRawIntBits(v))
    fun f64(v: Double) = i64(java.lang.Double.doubleToRawLongBits(v))
    fun bytes(b: ByteArray) = apply { out.write(b) }
    fun zeros(n: Int) = apply { repeat(n) { out.write(0) } }

    /** u16 UTF-16 code-unit count + UTF-16LE units. */
    fun utf16u16(s: String) = apply { u16(s.length); utf16le(s) }
    /** u32 UTF-16 code-unit count + UTF-16LE units. */
    fun utf16u32(s: String) = apply { u32(s.length); utf16le(s) }
    fun utf16le(s: String) = apply { for (c in s) { out.write(c.code and 0xff); out.write((c.code ushr 8) and 0xff) } }
    /** u16 byte count + ASCII/UTF-8 bytes (used for object UUIDs). */
    fun ascii16(s: String) = apply { val b = s.toByteArray(Charsets.UTF_8); u16(b.size); out.write(b) }

    fun toByteArray(): ByteArray = out.toByteArray()

    companion object {
        fun hex(s: String): ByteArray {
            val clean = s.replace(" ", "").replace("\n", "")
            return ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }
    }
}
