package app.pdfinspector.core.export.sdocx

import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Writes a genuine Samsung Notes document (.sdocx, WDoc format 4000) containing a
 * typed text note: title + flowing body text with inline images.
 *
 * The binary layout follows the publicly documented reverse engineering of the
 * format (twangodev/sdocx, docs/reverse-engineering/file-format.md) and was
 * cross-checked byte-for-byte against notes written by Samsung Notes itself:
 *
 *   archive (ZIP) ─ pageIdInfo.dat, <uuid>.page…, media/mediaInfo.dat, media files,
 *                   note.note, end_tag.bin  + end tag appended after the EOCD
 *
 * Integrity chain: SHA-256(note.note[..-32]) = note.note[-32..] = pageIdInfo[0..32];
 * page_hash = SHA256(layer_hash || SHA256(page_uuid + mtime)), layer_hash =
 * SHA256(SHA256(layer_uuid + mtime)) for empty layers.
 */
class SdocxBuilder {

    enum class Style(val fontSize: Float, val bold: Boolean) {
        NORMAL(15f, false), H1(21f, true), H2(19f, true), H3(17f, true), SMALL(13f, false)
    }

    sealed class Item {
        /** One paragraph (may contain '\n' – every line becomes its own paragraph). */
        data class Text(val text: String, val style: Style = Style.NORMAL) : Item()
        /** An image file (PNG or JPEG) with its pixel size. [key] de-duplicates media. */
        data class Image(val file: File, val widthPx: Int, val heightPx: Int, val key: String = file.absolutePath) : Item()
    }

    data class BuildInfo(
        val pages: Int,
        val paragraphs: Int,
        val characters: Int,
        val images: Int,
        val mediaFiles: Int,
        val bytesWritten: Long,
    )

    private val random = SecureRandom()
    private var clock = System.currentTimeMillis() * 1000L

    /** Monotonic microsecond timestamps, as used by Samsung Notes. */
    private fun micros(): Long { clock += 1 + random.nextInt(900); return clock }

    fun build(title: String, items: List<Item>, out: OutputStream): BuildInfo {
        val created = micros()
        val counting = CountingStream(out)

        // ---- body text, paragraphs and inline images ----------------------------------
        val text = StringBuilder()
        val paragraphs = ArrayList<Para>()
        val imageSpans = ArrayList<ImageSpan>()
        val media = LinkedHashMap<String, Media>()
        var firstPara = true
        for (item in items) {
            when (item) {
                is Item.Text -> {
                    val lines = item.text.replace("\r\n", "\n").replace('\r', '\n').replace('￼', ' ').split('\n')
                    for (line in lines) {
                        if (!firstPara) text.append('\n')
                        firstPara = false
                        val start = text.length
                        text.append(line)
                        paragraphs.add(Para(start, text.length, item.style, null))
                    }
                }
                is Item.Image -> {
                    if (!firstPara) text.append('\n')
                    firstPara = false
                    val m = media.getOrPut(item.key) {
                        Media(media.size, item.file, "${media.size}@hx_${created / 1000}_${media.size}.${ext(item.file)}")
                    }
                    m.refs++
                    val start = text.length
                    text.append('￼')
                    val (w, h) = displaySize(item.widthPx, item.heightPx)
                    val span = ImageSpan(start, m, w, h)
                    imageSpans.add(span)
                    paragraphs.add(Para(start, text.length, Style.NORMAL, span))
                }
            }
        }
        if (paragraphs.isEmpty()) { paragraphs.add(Para(0, 0, Style.NORMAL, null)) }
        // Samsung notes end with an empty trailing paragraph.
        text.append('\n'); paragraphs.add(Para(text.length, text.length, Style.NORMAL, null))
        val body = text.toString()

        // ---- pagination estimate (Samsung Notes re-flows on open) ----------------------
        val sections = paginate(body, paragraphs)
        val pageCount = sections.size
        val docHeight = pageCount * PAGE_H + (pageCount - 1) * PAGE_GAP

        // ---- note.note -------------------------------------------------------------------
        val noteBytes = buildNote(title, body, paragraphs, imageSpans, sections, created, docHeight)
        val noteHash = sha256(noteBytes, 0, noteBytes.size - 32)

        // ---- pages -----------------------------------------------------------------------
        val pageFiles = ArrayList<Pair<String, ByteArray>>()
        val pageHashes = ArrayList<Pair<String, ByteArray>>()
        repeat(pageCount) {
            val pageId = uuid(); val layerId = uuid()
            val pm = micros(); val lm = micros()
            val bytes = buildPage(pageId, pm, layerId, lm)
            pageFiles.add("$pageId.page" to bytes)
            pageHashes.add(pageId to pageHash(pageId, pm, layerId, lm))
        }
        val pageIdInfo = LeWriter().bytes(noteHash).u16(pageCount).also { w ->
            pageHashes.forEach { (id, h) -> w.utf16u16(id).bytes(h) }
        }.toByteArray()

        val mediaInfo = buildMediaInfo(media.values.toList())
        val modified = micros()
        val endTagInner = buildEndTag(created, modified, docHeight, displayInMillis = false)
        val endTagOuter = buildEndTag(created, modified, docHeight, displayInMillis = true)

        // ---- archive ---------------------------------------------------------------------
        val zip = SimpleZipWriter(counting)
        zip.addDeflated("pageIdInfo.dat", pageIdInfo)
        pageFiles.forEach { (name, b) -> zip.addDeflated(name, b) }
        zip.addDeflated("media/mediaInfo.dat", mediaInfo)
        media.values.forEach { m -> zip.addStoredFile("media/${m.fileName}", m.file) }
        zip.addDeflated("note.note", noteBytes)
        zip.addDeflated("end_tag.bin", endTagInner)
        zip.finish(endTagOuter)

        return BuildInfo(pageCount, paragraphs.size, body.length, imageSpans.size, media.size, counting.count)
    }

    // =====================================================================================
    // note.note
    // =====================================================================================

    private fun buildNote(
        title: String, body: String, paragraphs: List<Para>, images: List<ImageSpan>,
        sections: List<IntArray>, created: Long, docHeight: Int,
    ): ByteArray {
        val titleObj = textObject(titleCommon(title.take(MAX_TITLE)), isBody = false)
        val bodyObj = textObject(bodyCommon(body, paragraphs, images, sections), isBody = true)

        val fixed = LeWriter(titleObj.size + bodyObj.size + 256)
            .u32(FORMAT)                    // format version
            .utf16u16("")                   // note id (empty in Samsung-written notes)
            .u32(4)                         // file revision
            .i64(created).i64(micros())     // created / modified
            .u32(PAGE_W).u32(docHeight)     // flow canvas
            .u32(0).u32(PAGE_GAP)           // horizontal / vertical page padding
            .u32(FORMAT)                    // minimum format version
            .u32(titleObj.size).bytes(titleObj)
            .u32(bodyObj.size).bytes(bodyObj)
            .u32(PAGE_W).u32(PAGE_H)        // default page dimensions
            .toByteArray()

        // header: u32 flexible offset, property mask (4 bytes), field mask (4 bytes)
        val headerLen = 4 + 1 + 4 + 1 + 4
        val flexOffset = headerLen + fixed.size
        val w = LeWriter(flexOffset + NOTE_FLEX.size + 32)
            .u32(flexOffset)
            .u8(4).bytes(NOTE_PROPERTY_MASK)
            .u8(4).bytes(NOTE_FIELD_MASK)
            .bytes(fixed)
            .bytes(NOTE_FLEX)
        val withoutHash = w.toByteArray()
        return withoutHash + sha256(withoutHash, 0, withoutHash.size)
    }

    private fun titleCommon(title: String): ByteArray {
        val c = LeWriter()
            .utf16u32(title)
            .u32(0)                                   // no style spans
            .u32(1).bytes(paragraphRecord(6, 0, byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0)))
            .f32(11.25f).f32(0f).f32(11.25f).f32(0f)  // margins
            .u8(0)                                    // gravity
            .u16(0)                                   // no page text sections
            .u32(0).u32(0)                            // object-span flags / reserved
            .toByteArray()
        return c
    }

    private fun bodyCommon(body: String, paragraphs: List<Para>, images: List<ImageSpan>, sections: List<IntArray>): ByteArray {
        val w = LeWriter(body.length * 2 + paragraphs.size * 64 + 4096)
        w.utf16u32(body)

        // style spans: text colour, font-size runs, bold headings
        val spans = ArrayList<ByteArray>()
        spans.add(spanRecord(1, 0, body.length, LeWriter().u32(TEXT_COLOR).u32(0).toByteArray()))
        var runStart = 0
        var runSize = paragraphs.first().style.fontSize
        for (p in paragraphs) {
            val size = p.style.fontSize
            if (size != runSize) {
                if (p.start > runStart) spans.add(spanRecord(3, runStart, p.start, fontPayload(runSize)))
                runStart = p.start; runSize = size
            }
        }
        spans.add(spanRecord(3, runStart, body.length, fontPayload(runSize)))
        paragraphs.filter { it.style.bold && it.end > it.start }.forEach { p ->
            spans.add(spanRecord(5, p.start, p.end, LeWriter().u32(1).u32(0).toByteArray()))
        }
        w.u32(spans.size); spans.forEach { w.bytes(it) }

        // paragraph records: alignment (3) + type 6 per paragraph
        val paraRecords = ArrayList<ByteArray>(paragraphs.size * 2)
        paragraphs.forEachIndexed { i, p ->
            paraRecords.add(paragraphRecord(3, i, ByteArray(8)))
            val flag = if (p.end > p.start) 1 else 0
            paraRecords.add(paragraphRecord(6, i, LeWriter().u32(flag).u32(0).toByteArray()))
        }
        w.u32(paraRecords.size); paraRecords.forEach { w.bytes(it) }

        w.f32(16f).f32(10f).f32(16f).f32(10f) // margins
        w.u8(0)                               // gravity
        w.u16(sections.size)
        sections.forEach { s -> w.i32(s[0]).i32(s[1]) }

        if (images.isEmpty()) {
            w.u32(0).u32(0)
        } else {
            w.u32(1).u32(0).u32(images.size)
            val pageOf = pageIndexFinder(sections)
            images.forEach { img ->
                val obj = imageObject(img, pageOf(img.textIndex))
                w.u32(20 + obj.size).u32(obj.size).u32(3).bytes(obj).i32(img.textIndex).u32(0).u32(0)
            }
        }
        return w.toByteArray()
    }

    private fun pageIndexFinder(sections: List<IntArray>): (Int) -> Int = { idx ->
        sections.indexOfFirst { idx >= it[0] && idx < it[0] + it[1] }.coerceAtLeast(0)
    }

    private fun spanRecord(type: Int, start: Int, end: Int, payload: ByteArray): ByteArray =
        LeWriter().u16(16 + payload.size).u32(type).u32(start).u32(end).u32(1).bytes(payload).toByteArray()

    private fun paragraphRecord(type: Int, index: Int, payload: ByteArray): ByteArray =
        LeWriter().u16(12 + payload.size).u32(type).u32(index).u32(index + 1).bytes(payload).toByteArray()

    private fun fontPayload(size: Float) = LeWriter().f32(size).u32(0).toByteArray()

    /** Rich-text object: base frame 0 + shape-base frame 6 + shape-text frame 7 + text-box frame 2. */
    private fun textObject(common: ByteArray, isBody: Boolean): ByteArray {
        val base = baseFrame(uuid(), micros(), 0.0, 0.0, 0.0, 0.0, fieldMask = 0x4000, flex = LeWriter().u32(PAGE_W).u32(0).toByteArray())
        val shape = frame(6, byteArrayOf(0), byteArrayOf(0x0c), LeWriter().u32(0).u32(4).zeros(5).toByteArray(), SHAPE_FLEX)
        val flex = LeWriter().u32(common.size).bytes(common)
        if (isBody) flex.u8(2)
        val shapeText = frame(
            7, byteArrayOf(4), le32(if (isBody) 0x2001 else 0x0001),
            LeWriter().u32(4).zeros(32).f32(0f).u32(0).u8(0).toByteArray(), flex.toByteArray()
        )
        val textBox = frame(2, byteArrayOf(0), byteArrayOf(0, 0), ByteArray(0), ByteArray(0))
        return shape.let { base + it + shapeText + textBox }
    }

    /** Inline image object: frames 0 + 6 + 7 (+ image fill effect) + 3. */
    private fun imageObject(img: ImageSpan, page: Int): ByteArray {
        val l = TEXT_MARGIN_X.toDouble()
        val t = img.top.toDouble()
        val r = l + img.width
        val b = t + img.height
        val baseFlex = LeWriter().i64(micros()).u32(PAGE_W).u32(0).u32(3).u8(0).toByteArray()
        val base = baseFrame(uuid(), micros(), l, t, r, b, fieldMask = 0x10E000, flex = baseFlex)

        val cx = (l + r) / 2; val cy = (t + b) / 2
        val shapeFixed = LeWriter().u32(4)
            .f64(cx).f64(t).f64(r).f64(cy).f64(cx).f64(b).f64(l).f64(cy)
            .u32(4).zeros(5).toByteArray()
        val shape = frame(6, byteArrayOf(0), byteArrayOf(0x0c), shapeFixed, SHAPE_FLEX)

        val path = LeWriter().u32(5)
            .u8(1).f64(l).f64(t).u8(2).f64(r).f64(t).u8(2).f64(r).f64(b).u8(2).f64(l).f64(b).u8(6)
            .toByteArray()
        val shapeTextFixed = LeWriter().u32(4).f64(l).f64(t).f64(r).f64(b).f32(0f)
            .u32(path.size).bytes(path).u8(0).toByteArray()
        val fill = IMAGE_FILL_PAYLOAD.copyOf()
        fill[1] = (img.media.bindId and 0xff).toByte(); fill[2] = ((img.media.bindId ushr 8) and 0xff).toByte()
        fill[3] = ((img.media.bindId ushr 16) and 0xff).toByte(); fill[4] = ((img.media.bindId ushr 24) and 0xff).toByte()
        val shapeTextFlex = LeWriter().u32(fill.size).u8(2).bytes(fill).toByteArray()
        val shapeText = frame(7, byteArrayOf(0), le32(0x20), shapeTextFixed, shapeTextFlex)
        val image = frame(3, byteArrayOf(0), le32(0), ByteArray(0), ByteArray(0))
        return base + shape + shapeText + image
    }

    private fun baseFrame(id: String, mtime: Long, l: Double, t: Double, r: Double, b: Double, fieldMask: Int, flex: ByteArray): ByteArray {
        val fixed = LeWriter(96).u32(FORMAT).ascii16(id).i64(mtime).f64(l).f64(t).f64(r).f64(b).i32(0).u8(0).toByteArray()
        return frame(0, byteArrayOf(0xbf.toByte(), 0x01), le32(fieldMask), fixed, flex)
    }

    /** Generic typed frame: size, type, relative flexible offset, masks, fixed + flexible data. */
    private fun frame(kind: Int, pm: ByteArray, fm: ByteArray, fixed: ByteArray, flex: ByteArray): ByteArray {
        val header = 4 + 2 + 4 + 1 + pm.size + 1 + fm.size
        val size = header + fixed.size + flex.size
        val flexOff = if (fixed.isEmpty() && flex.isEmpty()) 0 else header + fixed.size
        return LeWriter(size).u32(size).u16(kind).u32(flexOff).u8(pm.size).bytes(pm).u8(fm.size).bytes(fm)
            .bytes(fixed).bytes(flex).toByteArray()
    }

    // =====================================================================================
    // pages, media, end tag
    // =====================================================================================

    private fun buildPage(pageId: String, pageTime: Long, layerId: String, layerTime: Long): ByteArray {
        val w = LeWriter(400)
        w.u32(0x8c).u32(0x80)
            .u8(4).zeros(4)
            .u8(4).bytes(byteArrayOf(0x70, 0, 0, 0))
            .u32(0).u32(PAGE_W).u32(PAGE_H).u32(0).u32(0)
            .utf16u16(pageId).i64(pageTime).u32(FORMAT).u32(FORMAT)
        check(w.size == 0x80) { "page header layout" }
        w.u32(2).u32(PAGE_BG).u32(PAGE_W) // background mode, colour, width
        check(w.size == 0x8c)
        w.u16(1).u16(0) // one layer, current = 0
        val layerStart = w.size
        w.u32(98).u32(layerStart + 16).u8(1).u8(0x02).u8(1).u8(0x18).u32(0)
        w.utf16u16(layerId).i64(layerTime)
        check(w.size - layerStart == 98)
        w.u32(0) // no objects
        val layerHash = sha256(identity(layerId, layerTime))
        w.bytes(layerHash)
        w.bytes(sha256(layerHash + identity(pageId, pageTime)))
        w.bytes(PAGE_SIGNATURE)
        return w.toByteArray()
    }

    private fun pageHash(pageId: String, pageTime: Long, layerId: String, layerTime: Long): ByteArray {
        val layerHash = sha256(identity(layerId, layerTime))
        return sha256(layerHash + identity(pageId, pageTime))
    }

    private fun buildMediaInfo(media: List<Media>): ByteArray {
        val w = LeWriter().u32(MEDIA_FORMAT).u16(media.size)
        media.forEach { m ->
            val rec = LeWriter().i32(m.bindId).utf16u16(m.fileName)
                .bytes(sha256Hex(m.file).toByteArray(Charsets.US_ASCII))
                .u16(m.refs).i64(micros()).u8(1).toByteArray()
            w.u32(rec.size).bytes(rec)
        }
        w.bytes("EOFX".toByteArray(Charsets.US_ASCII))
        return w.toByteArray()
    }

    private fun buildEndTag(created: Long, modified: Long, docHeight: Int, displayInMillis: Boolean): ByteArray {
        val disp = if (displayInMillis) created / 1000 else created
        val dispMod = if (displayInMillis) modified / 1000 else created
        val body = LeWriter(160)
            .u32(FORMAT).utf16u16("").i64(modified).u32(0).utf16u16("")
            .u32(PAGE_W).f32(docHeight.toFloat())
            .utf16u16("").i32(-1).i32(-1).utf16u16("")
            .u32(FORMAT).i64(created).i32(0).u16(0).u16(0).utf16u16("")
            .u32(0).u32(0)
            .i64(disp).i64(dispMod).i64(0)
            .utf16u16("").i32(2).i32(2).i64(-1).i32(0).i32(0)
            .u32(0)
            .bytes(END_SIGNATURE)
            .toByteArray()
        return LeWriter(body.size + 2).u16(body.size).bytes(body).toByteArray()
    }

    // =====================================================================================
    // layout estimate
    // =====================================================================================

    private fun displaySize(wPx: Int, hPx: Int): Pair<Double, Double> {
        var w = max(1, wPx).toDouble(); var h = max(1, hPx).toDouble()
        val maxW = (PAGE_W - 2 * TEXT_MARGIN_X).toDouble()
        val maxH = (PAGE_H - 2 * TEXT_MARGIN_Y).toDouble() - 2 * lineHeight(15f)
        if (w > maxW) { h *= maxW / w; w = maxW }
        if (h > maxH) { w *= maxH / h; h = maxH }
        return w to h
    }

    private fun lineHeight(size: Float) = size * UNIT * 1.35

    /** Returns page text sections [start, length]; last one is the empty trailing page. */
    private fun paginate(body: String, paragraphs: List<Para>): List<IntArray> {
        val usableH = (PAGE_H - 2 * TEXT_MARGIN_Y).toDouble()
        val usableW = (PAGE_W - 2 * TEXT_MARGIN_X).toDouble()
        val starts = ArrayList<Int>().apply { add(0) }
        var y = 0.0
        for (p in paragraphs) {
            val img = p.image
            if (img != null) {
                val h = img.height + 0.35 * 15f * UNIT
                if (y + h > usableH && y > 0) { starts.add(p.start); y = 0.0 }
                img.top = TEXT_MARGIN_Y + y
                y += h
                continue
            }
            val lh = lineHeight(p.style.fontSize)
            val charW = p.style.fontSize * UNIT * 0.52
            val perLine = max(1, (usableW / charW).toInt())
            val len = p.end - p.start
            var lines = max(1, ceil(len / perLine.toDouble()).toInt())
            var offset = p.start
            while (lines > 0) {
                val free = ((usableH - y) / lh).toInt()
                if (free <= 0) { starts.add(offset); y = 0.0; continue }
                val take = min(free, lines)
                y += take * lh
                lines -= take
                offset = min(p.end, offset + take * perLine)
                if (lines > 0) { starts.add(offset); y = 0.0 }
            }
        }
        val distinct = starts.distinct().filter { it < body.length }.ifEmpty { listOf(0) }
        val sections = ArrayList<IntArray>()
        for (i in distinct.indices) {
            val s = distinct[i]
            val e = if (i + 1 < distinct.size) distinct[i + 1] else body.length
            sections.add(intArrayOf(s, e - s))
        }
        sections.add(intArrayOf(body.length, 0)) // empty trailing page, as Samsung writes it
        return sections
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private class Para(val start: Int, val end: Int, val style: Style, val image: ImageSpan?)
    private class ImageSpan(val textIndex: Int, val media: Media, val width: Double, val height: Double) { var top = TEXT_MARGIN_Y.toDouble() }
    private class Media(val bindId: Int, val file: File, val fileName: String) { var refs = 0 }

    private class CountingStream(val out: OutputStream) : OutputStream() {
        var count = 0L
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
        override fun flush() = out.flush()
    }

    private fun ext(f: File): String {
        val head = ByteArray(4)
        runCatching { f.inputStream().use { it.read(head) } }
        return if (head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte()) "jpg" else "png"
    }

    /** Time-based (version-1 layout) UUID string, like the IDs Samsung Notes generates. */
    fun uuid(): String {
        val t = System.currentTimeMillis() * 10_000L + 0x01B21DD213814000L + random.nextInt(10_000)
        val timeLow = t and 0xffffffffL
        val timeMid = (t ushr 32) and 0xffff
        val timeHi = ((t ushr 48) and 0x0fff) or 0x1000
        val clockSeq = (random.nextInt(0x4000) or 0x8000)
        val node = ByteArray(6).also { random.nextBytes(it) }
        node[0] = (node[0].toInt() or 0x01).toByte()
        return "%08x-%04x-%04x-%04x-%s".format(timeLow, timeMid, timeHi, clockSeq, node.joinToString("") { "%02x".format(it) })
    }

    companion object {
        const val FORMAT = 4000
        const val MEDIA_FORMAT = 5500
        const val PAGE_W = 1080
        const val PAGE_H = 1527
        const val PAGE_GAP = 24
        const val UNIT = 3f                 // document units per text point
        const val TEXT_MARGIN_X = 48        // 16 * UNIT
        const val TEXT_MARGIN_Y = 30        // 10 * UNIT
        const val MAX_TITLE = 250
        const val TEXT_COLOR = 0xFF252525.toInt()
        const val PAGE_BG = 0xFFFCFCFC.toInt()

        val PAGE_SIGNATURE = "Page for SAMSUNG S-Pen SDK".toByteArray(Charsets.US_ASCII)
        val END_SIGNATURE = "Document for S-Pen SDK".toByteArray(Charsets.US_ASCII)

        private val NOTE_PROPERTY_MASK = byteArrayOf(0x08, 0, 0, 0)
        private val NOTE_FIELD_MASK = byteArrayOf(0x80.toByte(), 0x8a.toByte(), 0x0c, 0)

        /** Document flexible fields (last-edited page, pen preset, text direction, theme) as Samsung writes them. */
        private val NOTE_FLEX = LeWriter.hex(
            "00000000ffffffff000000000000000000000000aa000000330063006f006d002e00730061006d00730075006e0067002e0061006e00640072006f00690064002e00730064006b002e00700065006e002e00700065006e002e007000720065006c006f00610064002e0046006f0075006e007400610069006e00500065006e00fa7eaa40000000ff01000000000000000000140000000100000000000000000000000000000000000000000000000001200000000000000000000000803f0200000002000000"
        )

        /** Shared shape-base settings (no outline, magnetic points) used by text boxes and images. */
        private val SHAPE_FLEX = LeWriter.hex("13000000010002000000ff0000000000000000000000000c000000000000000000000000000000")

        /** FillImageEffect payload (62 bytes); bytes 1..4 hold the media bind ID. */
        private val IMAGE_FILL_PAYLOAD = LeWriter.hex(
            "00000000000000000000000000000000000000000000000000000000000000c8420000c84200000000000000000000000000000000000000000038040000"
        )

        fun identity(id: String, time: Long): ByteArray = sha256((id + time.toString()).toByteArray(Charsets.UTF_8))

        fun sha256(b: ByteArray, off: Int = 0, len: Int = b.size): ByteArray =
            MessageDigest.getInstance("SHA-256").apply { update(b, off, len) }.digest()

        fun sha256Hex(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { ins -> val buf = ByteArray(1 shl 16); while (true) { val n = ins.read(buf); if (n <= 0) break; md.update(buf, 0, n) } }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        private fun le32(v: Int) = byteArrayOf((v and 0xff).toByte(), ((v ushr 8) and 0xff).toByte(), ((v ushr 16) and 0xff).toByte(), ((v ushr 24) and 0xff).toByte())
    }
}
