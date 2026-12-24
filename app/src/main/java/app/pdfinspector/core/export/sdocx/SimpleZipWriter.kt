package app.pdfinspector.core.export.sdocx

import java.io.File
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Minimal, deterministic ZIP writer (no data descriptors, sizes and CRC in the
 * local headers) so that the resulting container matches what Samsung Notes
 * itself writes: deflated metadata, stored media, and arbitrary trailing bytes
 * after the end-of-central-directory record (the appended SDOCX end tag).
 */
class SimpleZipWriter(private val out: OutputStream) {

    private class Entry(val name: ByteArray, val method: Int, val crc: Long, val csize: Long, val usize: Long, val offset: Long, val dosTime: Int, val dosDate: Int)

    private val entries = ArrayList<Entry>()
    private var pos = 0L
    private val now = java.util.Calendar.getInstance()
    private val dosTime = (now.get(java.util.Calendar.HOUR_OF_DAY) shl 11) or (now.get(java.util.Calendar.MINUTE) shl 5) or (now.get(java.util.Calendar.SECOND) / 2)
    private val dosDate = ((now.get(java.util.Calendar.YEAR) - 1980) shl 9) or ((now.get(java.util.Calendar.MONTH) + 1) shl 5) or now.get(java.util.Calendar.DAY_OF_MONTH)

    fun addDeflated(name: String, data: ByteArray) {
        val crc = CRC32().apply { update(data) }.value
        val def = Deflater(Deflater.BEST_SPEED, true)
        def.setInput(data); def.finish()
        val buf = java.io.ByteArrayOutputStream(maxOf(64, data.size / 2))
        val tmp = ByteArray(64 * 1024)
        while (!def.finished()) { val n = def.deflate(tmp); buf.write(tmp, 0, n) }
        def.end()
        val comp = buf.toByteArray()
        writeLocal(name, 8, crc, comp.size.toLong(), data.size.toLong())
        write(comp)
    }

    fun addStored(name: String, data: ByteArray) {
        val crc = CRC32().apply { update(data) }.value
        writeLocal(name, 0, crc, data.size.toLong(), data.size.toLong())
        write(data)
    }

    /** Streams a (possibly large) file uncompressed without loading it fully into memory. */
    fun addStoredFile(name: String, file: File) {
        val crc = CRC32()
        file.inputStream().use { ins -> val b = ByteArray(1 shl 16); while (true) { val n = ins.read(b); if (n <= 0) break; crc.update(b, 0, n) } }
        val len = file.length()
        writeLocal(name, 0, crc.value, len, len)
        file.inputStream().use { ins -> val b = ByteArray(1 shl 16); while (true) { val n = ins.read(b); if (n <= 0) break; out.write(b, 0, n); pos += n } }
    }

    private fun writeLocal(name: String, method: Int, crc: Long, csize: Long, usize: Long) {
        require(csize < 0xFFFFFFFFL && usize < 0xFFFFFFFFL) { "entry too large for ZIP32" }
        val nb = name.toByteArray(Charsets.UTF_8)
        entries.add(Entry(nb, method, crc, csize, usize, pos, dosTime, dosDate))
        val h = LeWriter(30 + nb.size)
            .u32(0x04034b50).u16(20).u16(flagFor(method)).u16(method).u16(dosTime).u16(dosDate)
            .u32(crc).u32(csize).u32(usize).u16(nb.size).u16(0).bytes(nb)
        write(h.toByteArray())
    }

    /** Same flags as Samsung Notes: UTF-8 names (+ "super fast" deflate option bits). */
    private fun flagFor(method: Int) = if (method == 8) 0x0806 else 0x0800

    private fun write(b: ByteArray) { out.write(b); pos += b.size }

    /** Writes the central directory + EOCD, then [trailer] (may be empty). */
    fun finish(trailer: ByteArray) {
        val cdStart = pos
        for (e in entries) {
            val c = LeWriter(46 + e.name.size)
                .u32(0x02014b50).u16(0).u16(20).u16(flagFor(e.method)).u16(e.method).u16(e.dosTime).u16(e.dosDate)
                .u32(e.crc).u32(e.csize).u32(e.usize).u16(e.name.size).u16(0).u16(0).u16(0).u16(0).u32(0).u32(e.offset)
                .bytes(e.name)
            write(c.toByteArray())
        }
        val cdSize = pos - cdStart
        val eocd = LeWriter(22).u32(0x06054b50).u16(0).u16(0).u16(entries.size).u16(entries.size)
            .u32(cdSize).u32(cdStart).u16(0)
        write(eocd.toByteArray())
        write(trailer)
        out.flush()
    }
}
