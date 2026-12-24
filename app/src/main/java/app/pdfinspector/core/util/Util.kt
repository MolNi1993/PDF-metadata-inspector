package app.pdfinspector.core.util

import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A parsed point in time with its original zone information. */
data class ParsedDate(
    val instant: Instant,
    /** Offset given in the source, null if the source had none (then interpreted as UTC). */
    val offset: ZoneOffset?,
    val raw: String,
)

object Dates {
    private val UTC_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT)
    private val LOCAL_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx", Locale.ROOT)

    var zone: ZoneId = ZoneId.systemDefault()

    /** PDF date: D:YYYYMMDDHHmmSSOHH'mm' with every part after the year optional. */
    fun parsePdf(raw0: String?): ParsedDate? {
        if (raw0 == null) return null
        var s = raw0.trim()
        if (s.startsWith("D:")) s = s.substring(2)
        s = s.trim()
        val m = Regex("""^(\d{4})(\d{2})?(\d{2})?(\d{2})?(\d{2})?(\d{2})?\s*([Zz+\-])?\s*(\d{2})?'?\s*(\d{2})?'?.*$""").find(s)
            ?: return parseIso(raw0)
        val g = m.groupValues
        return try {
            val y = g[1].toInt()
            val mo = g[2].ifEmpty { "01" }.toInt().coerceIn(1, 12)
            val d = g[3].ifEmpty { "01" }.toInt().coerceIn(1, 31)
            val h = g[4].ifEmpty { "00" }.toInt().coerceIn(0, 23)
            val mi = g[5].ifEmpty { "00" }.toInt().coerceIn(0, 59)
            val se = g[6].ifEmpty { "00" }.toInt().coerceIn(0, 59)
            val sign = g[7]
            val off: ZoneOffset? = when (sign) {
                "Z", "z" -> ZoneOffset.UTC
                "+", "-" -> {
                    val oh = g[8].ifEmpty { "00" }.toInt(); val om = g[9].ifEmpty { "00" }.toInt()
                    val total = (oh * 3600 + om * 60) * (if (sign == "-") -1 else 1)
                    ZoneOffset.ofTotalSeconds(total.coerceIn(-18 * 3600, 18 * 3600))
                }
                else -> null
            }
            val ldt = LocalDateTime.of(y, mo, d.coerceAtMost(java.time.YearMonth.of(y, mo).lengthOfMonth()), h, mi, se)
            ParsedDate(ldt.toInstant(off ?: ZoneOffset.UTC), off, raw0)
        } catch (_: Exception) { null }
    }

    /** ISO 8601 / XMP date (also partial: YYYY, YYYY-MM, YYYY-MM-DD, with or without zone). */
    fun parseIso(raw0: String?): ParsedDate? {
        if (raw0 == null) return null
        val s = raw0.trim()
        val m = Regex("""^(\d{4})(?:-(\d{2})(?:-(\d{2})(?:[T ](\d{2}):(\d{2})(?::(\d{2})(?:[.,](\d+))?)?\s*(Z|[+\-]\d{2}:?\d{2})?)?)?)?$""").find(s)
            ?: return null
        val g = m.groupValues
        return try {
            val ldt = LocalDateTime.of(g[1].toInt(), g[2].ifEmpty { "01" }.toInt(), g[3].ifEmpty { "01" }.toInt(),
                g[4].ifEmpty { "00" }.toInt(), g[5].ifEmpty { "00" }.toInt(), g[6].ifEmpty { "00" }.toInt(),
                (g[7].take(9).padEnd(9, '0').ifEmpty { "0" }).toInt())
            val off = when {
                g[8].isEmpty() -> null
                g[8] == "Z" -> ZoneOffset.UTC
                else -> ZoneOffset.of(if (g[8].contains(':')) g[8] else g[8].substring(0, 3) + ":" + g[8].substring(3))
            }
            ParsedDate(ldt.toInstant(off ?: ZoneOffset.UTC), off, raw0)
        } catch (_: Exception) { null }
    }

    /** EXIF date "YYYY:MM:DD HH:MM:SS" with optional offset "+01:00". */
    fun parseExif(raw0: String?, offset: String?): ParsedDate? {
        if (raw0 == null) return null
        val m = Regex("""^(\d{4})[:\-](\d{2})[:\-](\d{2})[ T](\d{2}):(\d{2}):(\d{2})""").find(raw0.trim()) ?: return null
        val g = m.groupValues
        return try {
            val ldt = LocalDateTime.of(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].toInt())
            val off = offset?.trim()?.takeIf { Regex("""^[+\-]\d{2}:\d{2}$""").matches(it) }?.let { ZoneOffset.of(it) }
            ParsedDate(ldt.toInstant(off ?: ZoneOffset.UTC), off, raw0)
        } catch (_: Exception) { null }
    }

    fun utc(i: Instant): String = UTC_FMT.format(i.atZone(ZoneOffset.UTC))
    fun local(i: Instant): String = LOCAL_FMT.format(i.atZone(zone)) + " (" + zone.id + ")"
    fun utcMillis(ms: Long) = utc(Instant.ofEpochMilli(ms))
    fun localMillis(ms: Long) = local(Instant.ofEpochMilli(ms))

    /** Format an instant as PDF date string with the local zone offset. */
    fun toPdf(i: Instant, zone: ZoneId = this.zone): String {
        val z = i.atZone(zone)
        val off = z.offset.totalSeconds
        val sign = if (off < 0) "-" else "+"
        val a = kotlin.math.abs(off)
        return "D:" + DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.ROOT).format(z) +
            (if (off == 0) "Z" else "%s%02d'%02d'".format(Locale.ROOT, sign, a / 3600, (a % 3600) / 60))
    }

    fun toIso(i: Instant, zone: ZoneId = this.zone): String =
        OffsetDateTime.ofInstant(i, zone).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    /**
     * Parse user input for a date field: accepts PDF dates, ISO 8601 and
     * "YYYY-MM-DD[ HH:MM[:SS]]" (interpreted in the local zone).
     */
    fun parseUserInput(s: String): Instant? {
        val t = s.trim()
        if (t.isEmpty()) return null
        if (t.startsWith("D:")) return parsePdf(t)?.instant
        Regex("""^(\d{4})-(\d{2})-(\d{2})(?:[ T](\d{2}):(\d{2})(?::(\d{2}))?)?$""").find(t)?.let { m ->
            val g = m.groupValues
            return try {
                LocalDateTime.of(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].ifEmpty { "0" }.toInt(), g[5].ifEmpty { "0" }.toInt(), g[6].ifEmpty { "0" }.toInt())
                    .atZone(zone).toInstant()
            } catch (_: Exception) { null }
        }
        Regex("""^(\d{2})\.(\d{2})\.(\d{4})(?:\s+(\d{2}):(\d{2})(?::(\d{2}))?)?$""").find(t)?.let { m ->
            val g = m.groupValues
            return try {
                LocalDateTime.of(g[3].toInt(), g[2].toInt(), g[1].toInt(), g[4].ifEmpty { "0" }.toInt(), g[5].ifEmpty { "0" }.toInt(), g[6].ifEmpty { "0" }.toInt())
                    .atZone(zone).toInstant()
            } catch (_: Exception) { null }
        }
        return parseIso(t)?.instant ?: parsePdf(t)?.instant
    }
}

object Fmt {
    fun hex(b: ByteArray?, max: Int = Int.MAX_VALUE): String {
        if (b == null) return ""
        val n = minOf(b.size, max)
        val sb = StringBuilder(n * 2 + 8)
        for (i in 0 until n) { val v = b[i].toInt() and 0xff; sb.append("0123456789abcdef"[v ushr 4]).append("0123456789abcdef"[v and 15]) }
        if (n < b.size) sb.append("… (").append(b.size).append(" B)")
        return sb.toString()
    }

    fun hexColon(b: ByteArray): String = b.joinToString(":") { "%02X".format(it.toInt() and 0xff) }

    /** Separators of the user interface language; digits stay 0–9 everywhere. */
    private class Separators(val group: Char, val decimal: Char)
    @Volatile private var separators = Separators(',', '.')

    fun useLanguage(code: String) {
        separators = when (code) {
            "de", "es", "pt" -> Separators('.', ',')
            "fr" -> Separators('\u202F', ',')
            "ru" -> Separators('\u00A0', ',')
            else -> Separators(',', '.')
        }
    }

    fun group3(v: Long): String = group3(v, separators)

    private fun group3(v: Long, sep: Separators): String {
        val s = kotlin.math.abs(v).toString()
        val sb = StringBuilder()
        for (i in s.indices) { if (i > 0 && (s.length - i) % 3 == 0) sb.append(sep.group); sb.append(s[i]) }
        return (if (v < 0) "-" else "") + sb
    }

    fun dec(v: Double, digits: Int): String {
        val sep = separators
        val s = String.format(Locale.ROOT, "%.${digits}f", v)
        val whole = s.substringBefore('.'); val fraction = s.substringAfter('.', "")
        val sign = if (whole.startsWith("-")) "-" else ""
        return sign + group3(whole.removePrefix("-").toLong(), sep) + if (fraction.isEmpty()) "" else sep.decimal + fraction
    }

    fun mm(pt: Float): String = dec(pt / 72.0 * 25.4, 1)
    fun pt(v: Float): String = dec(v.toDouble(), 2)

    /** "1,234,567 B · 1,205.63 KB · 1.18 MB" (KB/MB = 1024-based). */
    fun size(bytes: Long): String =
        "${group3(bytes)} B · ${dec(bytes / 1024.0, 2)} KB · ${dec(bytes / 1048576.0, 2)} MB"

    fun printable(s: String): Boolean = s.all { it == '\n' || it == '\r' || it == '\t' || (it >= ' ' && it != '�' && !it.isISOControl()) }

    fun oneLine(s: String, max: Int = 4000): String {
        val t = s.replace("\r\n", "\n")
        return if (t.length > max) t.substring(0, max) + " … (+${t.length - max})" else t
    }
}

class MultiHash {
    private val md5 = MessageDigest.getInstance("MD5")
    private val sha1 = MessageDigest.getInstance("SHA-1")
    private val sha256 = MessageDigest.getInstance("SHA-256")
    private val sha512 = MessageDigest.getInstance("SHA-512")

    fun update(b: ByteArray, off: Int, len: Int) {
        md5.update(b, off, len); sha1.update(b, off, len); sha256.update(b, off, len); sha512.update(b, off, len)
    }

    data class Result(val md5: String, val sha1: String, val sha256: String, val sha512: String)

    fun result() = Result(Fmt.hex(md5.digest()), Fmt.hex(sha1.digest()), Fmt.hex(sha256.digest()), Fmt.hex(sha512.digest()))

    companion object {
        fun of(ins: InputStream, total: Long, progress: (Long) -> Unit = {}): Result {
            val h = MultiHash()
            val buf = ByteArray(1 shl 17)
            var done = 0L
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                h.update(buf, 0, n)
                done += n
                progress(done)
            }
            return h.result()
        }
    }
}

object Bytes {
    fun indexOf(hay: ByteArray, needle: ByteArray, from: Int = 0, to: Int = hay.size): Int {
        if (needle.isEmpty()) return from
        val last = to - needle.size
        var i = maxOf(0, from)
        outer@ while (i <= last) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) { i++; continue@outer }
            return i
        }
        return -1
    }

    fun lastIndexOf(hay: ByteArray, needle: ByteArray, from: Int = hay.size - needle.size): Int {
        var i = minOf(from, hay.size - needle.size)
        outer@ while (i >= 0) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) { i--; continue@outer }
            return i
        }
        return -1
    }

    fun allIndexes(hay: ByteArray, needle: ByteArray): List<Int> {
        val r = ArrayList<Int>()
        var i = indexOf(hay, needle)
        while (i >= 0) { r.add(i); i = indexOf(hay, needle, i + 1) }
        return r
    }

    fun u16be(b: ByteArray, o: Int) = ((b[o].toInt() and 0xff) shl 8) or (b[o + 1].toInt() and 0xff)
    fun u32be(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xff) shl 24) or ((b[o + 1].toLong() and 0xff) shl 16) or ((b[o + 2].toLong() and 0xff) shl 8) or (b[o + 3].toLong() and 0xff)
    fun u64be(b: ByteArray, o: Int): Long { var v = 0L; for (i in 0 until 8) v = (v shl 8) or (b[o + i].toLong() and 0xff); return v }
}

/** Random-access byte source (file or memory). */
interface ByteSource {
    val size: Long
    fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int

    fun readFully(pos: Long, len: Int): ByteArray {
        val b = ByteArray(len); var o = 0
        while (o < len) { val n = read(pos + o, b, o, len - o); if (n <= 0) break; o += n }
        return if (o == len) b else b.copyOf(o)
    }

    /** Feed [start, end) into [sink] in chunks. */
    fun feed(start: Long, end: Long, sink: (ByteArray, Int, Int) -> Unit) {
        val buf = ByteArray(1 shl 16); var p = start
        while (p < end) { val n = read(p, buf, 0, minOf(buf.size.toLong(), end - p).toInt()); if (n <= 0) break; sink(buf, 0, n); p += n }
    }

    class Mem(val bytes: ByteArray) : ByteSource {
        override val size get() = bytes.size.toLong()
        override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
            if (pos >= bytes.size) return -1
            val n = minOf(len.toLong(), bytes.size - pos).toInt(); System.arraycopy(bytes, pos.toInt(), buf, off, n); return n
        }
    }

    class FileSrc(file: java.io.File) : ByteSource, java.io.Closeable {
        private val raf = java.io.RandomAccessFile(file, "r")
        override val size: Long = raf.length()
        @Synchronized override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int { raf.seek(pos); return raf.read(buf, off, len) }
        override fun close() = raf.close()
    }
}
