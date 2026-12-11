package app.pdfinspector.core.analysis

import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBoolean
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDNameTreeNode
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import app.pdfinspector.core.model.EditRef
import app.pdfinspector.core.model.EditTarget
import app.pdfinspector.core.model.Entry
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.model.GroupBuilder
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.model.Msg
import app.pdfinspector.core.model.ValueKind
import app.pdfinspector.core.util.Bytes
import app.pdfinspector.core.util.Fmt
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object PageFormats {
    /** name → (width mm, height mm) in portrait. */
    val LIST: List<Pair<String, Pair<Double, Double>>> = buildList {
        val a = listOf(841 to 1189, 594 to 841, 420 to 594, 297 to 420, 210 to 297, 148 to 210, 105 to 148, 74 to 105, 52 to 74, 37 to 52, 26 to 37)
        a.forEachIndexed { i, (w, h) -> add("A$i" to (w.toDouble() to h.toDouble())) }
        val b = listOf(1000 to 1414, 707 to 1000, 500 to 707, 353 to 500, 250 to 353, 176 to 250, 125 to 176, 88 to 125)
        b.forEachIndexed { i, (w, h) -> add("B$i" to (w.toDouble() to h.toDouble())) }
        add("C4" to (229.0 to 324.0)); add("C5" to (162.0 to 229.0)); add("C6" to (114.0 to 162.0)); add("DL" to (110.0 to 220.0))
        add("Letter" to (215.9 to 279.4)); add("Legal" to (215.9 to 355.6)); add("Tabloid/Ledger" to (279.4 to 431.8))
        add("Executive" to (184.15 to 266.7)); add("Statement" to (139.7 to 215.9)); add("Folio" to (215.9 to 330.2))
        add("ANSI C" to (431.8 to 558.8)); add("ANSI D" to (558.8 to 863.6)); add("JIS B4" to (257.0 to 364.0)); add("JIS B5" to (182.0 to 257.0))
        add("16:9 (Präsentation 10 in)" to (142.875 to 254.0)); add("4:3 (Präsentation 10 in)" to (190.5 to 254.0))
    }

    fun name(wPt: Float, hPt: Float): String? {
        val w = minOf(wPt, hPt) / 72.0 * 25.4; val h = maxOf(wPt, hPt) / 72.0 * 25.4
        return LIST.firstOrNull { (_, s) -> abs(s.first - w) <= 2.0 && abs(s.second - h) <= 2.0 }?.first
    }
}

object GeneralSection {
    private val OCR_PRODUCERS = listOf("tesseract", "ocrmypdf", "abbyy", "finereader", "readiris", "omnipage", "paper capture", "scansnap", "nuance",
        "kofax", "acrobat capture", "google cloud vision", "aws textract", "adobe scan", "genius scan", "microsoft lens", "office lens", "camscanner",
        "naps2", "pdfsandwich", "hocr", "ocr", "textract", "docscan", "samsung notes", "clearscan")

    fun build(ctx: Ctx, head: ByteArray, headerIdx: Int): List<Group> {
        val doc = ctx.doc
        val groups = ArrayList<Group>()
        val g = GroupBuilder(Msg("g_general"))
        val fs = ctx.fs
        g.kv("l_file_name", fs.displayName)
        g.kv("l_file_size", Fmt.size(ctx.src.size))
        // header
        val headerLine = if (headerIdx >= 0) String(head, headerIdx, minOf(16, head.size - headerIdx), Charsets.ISO_8859_1).substringBefore('\r').substringBefore('\n').trim() else null
        g.kv("l_pdf_header", headerLine ?: "—", key = "%PDF-", level = if (headerLine == null) Level.ERROR else Level.INFO,
            extra = if (headerIdx > 0) listOf(Msg("m_header_offset", headerIdx)) else emptyList(), mono = true)
        val headerVer = headerLine?.removePrefix("%PDF-")?.take(3)
        val catVer = doc.documentCatalog.cosObject.getNameAsString(COSName.VERSION)
        val eff = listOfNotNull(headerVer, catVer).maxByOrNull { it.toFloatOrNull() ?: 0f } ?: doc.version.toString()
        g.kv("l_pdf_version", "PDF $eff", key = "Version",
            extra = listOfNotNull(catVer?.let { Msg("m_catalog_version", it) }),
            edit = EditRef(EditTarget.GENERAL, "version", kind = ValueKind.VERSION, current = eff, deletable = false))
        val lang = doc.documentCatalog.language
        g.add(Entry(label = Msg("l_lang"), key = "/Lang", value = lang, valueMsg = if (lang == null) Msg("v_not_present") else null,
            level = if (lang == null) Level.MUTED else Level.INFO, edit = EditRef(EditTarget.GENERAL, "lang", kind = ValueKind.LANG, current = lang, deletable = lang != null)))
        val mimeDetected = if (headerIdx >= 0) "application/pdf" else "?"
        g.kv("l_mime", mimeDetected, key = "MIME", extra = listOfNotNull(fs.mime?.takeIf { it != mimeDetected }?.let { Msg("m_mime_provider", it) }))
        val pages = doc.numberOfPages
        g.kv("l_page_count", pages.toString(), key = "/Count")
        ctx.edit = ctx.edit.copy(lang = lang, version = eff, pageCount = pages)

        // pages: formats, dimensions, orientation, rotation
        val pg = GroupBuilder(Msg("g_pages"))
        data class Fmt1(val name: String?, val w: Float, val h: Float, val rot: Int, val crop: Boolean)
        val formats = LinkedHashMap<Fmt1, MutableList<Int>>()
        doc.pages.forEachIndexed { i, p ->
            if (i % 50 == 0) ctx.check()
            val mb = p.mediaBox; val cb = p.cropBox
            val w = (cb ?: mb).width; val h = (cb ?: mb).height
            val rot = ((p.rotation % 360) + 360) % 360
            val f = Fmt1(PageFormats.name(w, h), (w * 100).roundToInt() / 100f, (h * 100).roundToInt() / 100f, rot, cb != null && (abs(cb.width - mb.width) > 0.5 || abs(cb.height - mb.height) > 0.5))
            formats.getOrPut(f) { ArrayList() }.add(i + 1)
        }
        val rotCount = formats.entries.groupBy { it.key.rot }.mapValues { e -> e.value.sumOf { it.value.size } }
        for ((f, list) in formats) {
            val effW = if (f.rot == 90 || f.rot == 270) f.h else f.w
            val effH = if (f.rot == 90 || f.rot == 270) f.w else f.h
            val orient = if (abs(effW - effH) < 1f) "v_square" else if (effW > effH) "v_landscape" else "v_portrait"
            val sub = GroupBuilder(Msg("g_page_format", ranges(list)))
            sub.kv("l_page_format", f.name ?: "—", extra = if (f.name == null) listOf(Msg("m_custom_format")) else emptyList())
            sub.kv("l_page_dims", "${Fmt.mm(f.w)} × ${Fmt.mm(f.h)} mm · ${Fmt.pt(f.w)} × ${Fmt.pt(f.h)} pt", key = "/MediaBox" + if (f.crop) " / CropBox" else "")
            sub.km("l_page_orientation", Msg(orient), extra = if (f.rot != 0) listOf(Msg("m_orientation_rotated")) else emptyList())
            sub.kv("l_page_rotation", "${f.rot}°", key = "/Rotate", edit = EditRef(EditTarget.GENERAL, "rotate", kind = ValueKind.ROTATION, current = f.rot.toString(), deletable = false))
            pg.group(sub.build())
        }
        pg.kv("l_rotation_summary", rotCount.entries.sortedBy { it.key }.joinToString(" · ") { "${it.key}°: ${it.value}" })
        val first = formats.keys.firstOrNull()
        ctx.sum(10, Entry(label = Msg("l_pdf_version"), value = "PDF $eff"))
        ctx.sum(11, Entry(label = Msg("l_page_count"), value = pages.toString() + (first?.let { " · " + (it.name ?: "${Fmt.mm(it.w)}×${Fmt.mm(it.h)} mm") + if (formats.size > 1) " …" else "" } ?: "")))
        lang?.let { ctx.sum(12, Entry(label = Msg("l_lang"), key = "/Lang", value = it)) }

        // conformance
        val cg = GroupBuilder(Msg("g_conformance"))
        val x = ctx.docXmpFacts.props
        val outputIntents = (doc.documentCatalog.cosObject.getDictionaryObject(COSName.OUTPUT_INTENTS) as? COSArray)
            ?.mapNotNull { (it as? COSDictionary)?.getNameAsString(COSName.S) ?: (it as? com.tom_roush.pdfbox.cos.COSObject)?.let { o -> (o.getObject() as? COSDictionary)?.getNameAsString(COSName.S) } } ?: emptyList()
        fun conf(labelKey: String, value: String?, oi: String? = null) {
            val v = listOfNotNull(value, oi?.takeIf { it in outputIntents }?.let { "OutputIntent /$it" }).joinToString(" · ")
            if (v.isEmpty()) cg.km(labelKey, Msg("v_not_claimed"), level = Level.MUTED) else cg.kv(labelKey, v, extra = listOf(Msg("m_claim_not_validated")), level = Level.HIGHLIGHT)
        }
        conf("l_pdfa", x["pdfaid:part"]?.let { "PDF/A-$it" + (x["pdfaid:conformance"]?.lowercase() ?: "") + (x["pdfaid:amd"]?.let { a -> " (amd $a)" } ?: "") + (x["pdfaid:rev"]?.let { r -> " rev $r" } ?: "") }, "GTS_PDFA1")
        conf("l_pdfua", x["pdfuaid:part"]?.let { "PDF/UA-$it" + (x["pdfuaid:rev"]?.let { r -> " rev $r" } ?: "") })
        conf("l_pdfx", listOfNotNull(x["pdfxid:GTS_PDFXVersion"], x["pdfx:GTS_PDFXVersion"], x["pdfx:GTS_PDFXConformance"]).distinct().joinToString(" · ").ifEmpty { null }, "GTS_PDFX")
        conf("l_pdfe", x["pdfe:ISO_PDFEVersion"], "ISO_PDFE1")
        conf("l_pdfvt", x["pdfvtid:GTS_PDFVTVersion"])
        val markInfo = doc.documentCatalog.cosObject.getDictionaryObject(COSName.MARK_INFO) as? COSDictionary
        val marked = markInfo?.getBoolean(COSName.getPDFName("Marked"), false) == true
        val structTree = doc.documentCatalog.structureTreeRoot != null
        cg.km("l_tagged", Msg(if (marked && structTree) "v_yes" else if (marked || structTree) "v_partial" else "v_no"),
            key = "/MarkInfo /Marked · /StructTreeRoot", extra = listOf(Msg("m_tagged_detail", marked.toString(), structTree.toString())))
        // linearization
        val lin = linearization(head, ctx.src.size)
        cg.km("l_linearized", lin.first, key = "/Linearized", level = lin.second)
        groups.add(g.build()); groups.add(pg.build()); groups.add(cg.build())

        // text layer & OCR
        groups.add(ctx.safe("Text") { textGroup(ctx) } ?: GroupBuilder(Msg("g_text")).build())

        // IDs, encryption, revisions, hashes
        val ig = GroupBuilder(Msg("g_ids"))
        val ids = doc.document.documentID
        if (ids != null && ids.size() >= 1) {
            val a = (ids.getObject(0) as? COSString)?.bytes; val b = (ids.getObject(1) as? COSString)?.bytes
            ig.kv("l_doc_id_perm", Fmt.hex(a), key = "/ID[0]", mono = true, edit = EditRef(EditTarget.GENERAL, "id", kind = ValueKind.DOCID, current = Fmt.hex(a)))
            ig.kv("l_doc_id_inst", Fmt.hex(b), key = "/ID[1]", mono = true)
            ig.km("l_doc_id_cmp", Msg(if (a != null && b != null && a.contentEquals(b)) "m_id_equal" else "m_id_differ"))
            ctx.edit = ctx.edit.copy(idPresent = true)
        } else ig.add(Entry(label = Msg("l_doc_id_perm"), key = "/ID", valueMsg = Msg("v_not_present"), level = Level.MUTED, edit = EditRef(EditTarget.GENERAL, "id", kind = ValueKind.DOCID, deletable = false)))
        val enc = doc.encryption
        if (doc.isEncrypted && enc != null) {
            val ap = doc.currentAccessPermission
            ig.kv("l_encryption", "${enc.filter} · V${enc.version} R${enc.revision} · ${enc.length} Bit", key = "/Encrypt", level = Level.HIGHLIGHT,
                extra = listOf(Msg("m_permissions", listOf("print" to ap.canPrint(), "modify" to ap.canModify(), "copy" to ap.canExtractContent(), "annot" to ap.canModifyAnnotations(), "forms" to ap.canFillInForm(), "assemble" to ap.canAssembleDocument()).joinToString(" ") { (n, b) -> (if (b) "+" else "−") + n })))
            ctx.edit = ctx.edit.copy(encrypted = true)
        } else ig.km("l_encryption", Msg("v_none"), key = "/Encrypt")
        groups.add(ig.build())
        groups.add(revisions(ctx))
        groups.add(embeddedFiles(ctx))
        groups.add(features(ctx))
        val h = ctx.hashes
        val hg = GroupBuilder(Msg("g_hashes"))
        if (h != null) {
            hg.kv("l_sha256", h.sha256, key = "SHA-256", mono = true); hg.kv("l_sha512", h.sha512, key = "SHA-512", mono = true)
            hg.kv("l_sha1", h.sha1, key = "SHA-1", mono = true); hg.kv("l_md5", h.md5, key = "MD5", mono = true)
            ctx.sum(90, Entry(label = Msg("l_sha256"), value = h.sha256, mono = true))
        }
        groups.add(hg.build())
        return groups
    }

    fun ranges(list: List<Int>): String {
        if (list.isEmpty()) return ""
        val sb = StringBuilder(); var s = list[0]; var p = list[0]
        fun flush() { if (sb.isNotEmpty()) sb.append(", "); sb.append(if (s == p) "$s" else "$s–$p") }
        for (i in 1 until list.size) { if (list[i] == p + 1) p = list[i] else { flush(); s = list[i]; p = list[i] } }
        flush(); return sb.toString()
    }

    private fun linearization(head: ByteArray, size: Long): Pair<Msg, Level> {
        val t = String(head, Charsets.ISO_8859_1)
        val i = t.indexOf("/Linearized")
        if (i < 0) return Msg("v_no") to Level.INFO
        val l = Regex("/L\\s+(\\d+)").find(t, i)?.groupValues?.get(1)?.toLongOrNull()
        return if (l == size) Msg("v_linearized_ok") to Level.OK else Msg("v_linearized_stale", l ?: -1, size) to Level.WARN
    }

    private fun textGroup(ctx: Ctx): Group {
        val doc = ctx.doc
        val g = GroupBuilder(Msg("g_text"))
        val pages = doc.numberOfPages
        val stripper = PDFTextStripper()
        var withText = 0; var chars = 0L; var analyzed = 0
        val t0 = System.currentTimeMillis()
        var invisibleOps = 0; var pagesInvisible = 0; var pagesWithBigImage = 0
        val ocrFonts = LinkedHashSet<String>()
        for (i in 1..pages) {
            ctx.check()
            if (System.currentTimeMillis() - t0 > 90_000) break
            stripper.startPage = i; stripper.endPage = i
            val txt = try { stripper.getText(doc) } catch (_: Exception) { "" }
            val n = txt.count { !it.isWhitespace() }
            if (n > 0) withText++
            chars += n
            analyzed++
            val page = doc.getPage(i - 1)
            val inv = countInvisibleText(page)
            invisibleOps += inv; if (inv > 0) pagesInvisible++
            if (hasPageCoveringImage(page)) pagesWithBigImage++
            try { page.resources?.fontNames?.forEach { fn -> page.resources.getFont(fn)?.name?.let { nm -> if (nm.contains("GlyphLess", true) || nm.contains("OCR", false)) ocrFonts.add(nm) } } } catch (_: Exception) {}
            ctx.progress(0.45f + 0.15f * i / pages, "text")
        }
        g.km("l_text_layer", Msg(if (withText > 0) "v_text_present" else "v_text_absent", withText, analyzed), level = if (withText > 0) Level.INFO else Level.HIGHLIGHT)
        g.kv("l_text_chars", Fmt.group3(chars))
        if (analyzed < pages) g.km("l_note", Msg("m_text_partial", analyzed, pages), level = Level.WARN)
        // OCR indicators
        val hints = ArrayList<Msg>()
        if (invisibleOps > 0) hints.add(Msg("m_ocr_invisible", pagesInvisible))
        if (pagesWithBigImage > 0 && withText > 0) hints.add(Msg("m_ocr_image_text", pagesWithBigImage))
        if (ocrFonts.isNotEmpty()) hints.add(Msg("m_ocr_font", ocrFonts.joinToString()))
        val info = ctx.edit.info
        listOfNotNull(info["Producer"], info["Creator"], ctx.docXmpFacts.props["xmp:CreatorTool"], ctx.docXmpFacts.props["pdf:Producer"]).forEach { p ->
            OCR_PRODUCERS.firstOrNull { p.lowercase(Locale.ROOT).contains(it) }?.let { hints.add(Msg("m_ocr_software", p)) }
        }
        val likely = invisibleOps > 0 || ocrFonts.isNotEmpty() || (pagesWithBigImage > 0 && withText > 0 && hints.size > 1)
        g.km("l_ocr", Msg(if (likely) "v_ocr_likely" else if (hints.isNotEmpty()) "v_ocr_possible" else "v_ocr_none"),
            level = if (likely) Level.HIGHLIGHT else Level.INFO, extra = hints.distinct())
        if (pagesWithBigImage > 0 && withText == 0) g.km("l_note", Msg("m_scan_without_text", pagesWithBigImage), level = Level.HIGHLIGHT)
        ctx.sum(13, Entry(label = Msg("l_text_layer"), valueMsg = Msg(if (withText > 0) "v_text_present" else "v_text_absent", withText, analyzed),
            extra = if (likely) listOf(Msg("v_ocr_likely")) else emptyList()))
        return g.build()
    }

    private fun countInvisibleText(page: PDPage): Int {
        var count = 0
        try {
            val parser = PDFStreamParser(page)
            parser.parse()
            val tokens = parser.tokens
            for (i in tokens.indices) {
                val t = tokens[i]
                if (t is Operator && t.name == "Tr" && i > 0) {
                    val prev = tokens[i - 1]
                    if (prev is COSNumber && prev.intValue() == 3) count++
                }
            }
        } catch (_: Exception) {}
        return count
    }

    private fun hasPageCoveringImage(page: PDPage): Boolean = try {
        val res = page.resources
        val box = page.cropBox
        res?.xObjectNames?.any { n ->
            val x = res.getXObject(n)
            x is PDImageXObject && x.width > 600 && x.height > 600 && (x.width.toFloat() / x.height - box.width / box.height).let { abs(it) < 0.25f }
        } == true
    } catch (_: Exception) { false }

    private fun revisions(ctx: Ctx): Group {
        val g = GroupBuilder(Msg("g_revisions"))
        val eofs = Rev.eofOffsets(ctx.src)
        g.kv("l_revision_count", eofs.size.toString(), key = "%%EOF",
            extra = listOf(Msg(if (eofs.size > 1) "m_incremental_updates" else "m_single_revision", maxOf(0, eofs.size - 1))))
        eofs.forEachIndexed { i, e -> g.rk("Rev. ${i + 1}", "0 … ${Fmt.group3(e)} B", mono = true) }
        val tail = ctx.src.size - (eofs.lastOrNull() ?: ctx.src.size)
        if (tail > 2) g.km("l_trailing_bytes", Msg("m_trailing", Fmt.group3(tail)), level = Level.WARN)
        if (eofs.size > 1) ctx.sum(15, Entry(label = Msg("l_revision_count"), value = eofs.size.toString(), extra = listOf(Msg("m_incremental_updates", eofs.size - 1)), level = Level.HIGHLIGHT))
        return g.build()
    }

    data class EmbeddedInfo(val name: String, val spec: PDComplexFileSpecification?, val file: PDEmbeddedFile?, val where: Msg, val relationship: String?)

    fun collectEmbedded(ctx: Ctx): List<EmbeddedInfo> {
        val doc = ctx.doc
        val out = ArrayList<EmbeddedInfo>()
        val seen = java.util.IdentityHashMap<Any, Boolean>()
        fun add(spec: PDComplexFileSpecification?, where: Msg) {
            if (spec == null || seen.containsKey(spec.cosObject)) return
            seen[spec.cosObject] = true
            val f = spec.embeddedFileUnicode ?: spec.embeddedFile
            out.add(EmbeddedInfo(spec.fileUnicode ?: spec.file ?: "?", spec, f, where, spec.cosObject.getNameAsString(COSName.getPDFName("AFRelationship"))))
        }
        try {
            val names = doc.documentCatalog.names?.embeddedFiles
            fun walk(node: PDNameTreeNode<PDComplexFileSpecification>, depth: Int) {
                if (depth > 20) return
                node.names?.forEach { (_, v) -> add(v, Msg("v_where_names")) }
                node.kids?.forEach { walk(it, depth + 1) }
            }
            if (names != null) walk(names, 0)
        } catch (_: Exception) {}
        (doc.documentCatalog.cosObject.getDictionaryObject(COSName.getPDFName("AF")) as? COSArray)?.forEach { o ->
            val d = (if (o is com.tom_roush.pdfbox.cos.COSObject) o.getObject() else o) as? COSDictionary ?: return@forEach
            add(PDComplexFileSpecification(d), Msg("v_where_af_catalog"))
        }
        doc.pages.forEachIndexed { i, p ->
            (p.cosObject.getDictionaryObject(COSName.getPDFName("AF")) as? COSArray)?.forEach { o ->
                val d = (if (o is com.tom_roush.pdfbox.cos.COSObject) o.getObject() else o) as? COSDictionary ?: return@forEach
                add(PDComplexFileSpecification(d), Msg("v_where_af_page", i + 1))
            }
            try {
                p.annotations.filter { it.subtype == "FileAttachment" }.forEach { a ->
                    (a.cosObject.getDictionaryObject(COSName.getPDFName("FS")) as? COSDictionary)?.let { add(PDComplexFileSpecification(it), Msg("v_where_fileattachment", i + 1)) }
                }
            } catch (_: Exception) {}
        }
        return out
    }

    private fun embeddedFiles(ctx: Ctx): Group {
        val list = collectEmbedded(ctx)
        val g = GroupBuilder(Msg("g_embedded", list.size))
        if (list.isEmpty()) g.km("l_status", Msg("v_none"), level = Level.MUTED)
        ctx.edit = ctx.edit.copy(embeddedFileCount = list.size)
        list.forEach { e ->
            val sub = GroupBuilder(rawTitle = e.name)
            sub.km("l_ef_where", e.where)
            e.relationship?.let { sub.kv("l_ef_relationship", it, key = "/AFRelationship", level = if (it == "C2PA_Manifest") Level.HIGHLIGHT else Level.INFO) }
            e.file?.let { f ->
                f.subtype?.let { sub.kv("l_ef_mime", it, key = "/Subtype") }
                sub.kv("l_ef_size", Fmt.group3((if (f.size > 0) f.size else f.length).toLong()) + " B", key = "/Size")
                f.creationDate?.let { sub.kv("l_creation_date", app.pdfinspector.core.util.Dates.utc(it.toInstant()), key = "/CreationDate") }
                f.modDate?.let { sub.kv("l_mod_date", app.pdfinspector.core.util.Dates.utc(it.toInstant()), key = "/ModDate") }
                f.checkSum?.let { sub.kv("l_ef_checksum", Fmt.hex(it.toByteArray(Charsets.ISO_8859_1)), key = "/CheckSum", mono = true) }
            }
            e.spec?.fileDescription?.let { sub.kv("l_description", it, key = "/Desc") }
            g.group(sub.build())
        }
        return g.build()
    }

    private fun features(ctx: Ctx): Group {
        val doc = ctx.doc
        val cat = doc.documentCatalog
        val g = GroupBuilder(Msg("g_features"))
        val acro = cat.acroForm
        g.km("l_forms", Msg(if (acro == null) "v_no" else "v_form_fields", acro?.fields?.size ?: 0), key = "/AcroForm")
        if (acro?.xfa != null) g.km("l_xfa", Msg("v_yes"), key = "/XFA", level = Level.HIGHLIGHT)
        val js = cat.names?.javaScript != null || cat.cosObject.getDictionaryObject(COSName.getPDFName("OpenAction"))?.toString()?.contains("JavaScript") == true
        g.km("l_javascript", Msg(if (js) "v_yes" else "v_no"), key = "/JavaScript", level = if (js) Level.HIGHLIGHT else Level.INFO)
        var annots = 0
        doc.pages.forEach { p -> annots += try { p.annotations.size } catch (_: Exception) { 0 } }
        g.kv("l_annotations", annots.toString(), key = "/Annots")
        g.km("l_outline", Msg(if (cat.documentOutline != null) "v_yes" else "v_no"), key = "/Outlines")
        cat.cosObject.getDictionaryObject(COSName.getPDFName("Extensions"))?.let { g.kv("l_extensions", InfoSection.cosToString(it), key = "/Extensions", mono = true) }
        cat.cosObject.getDictionaryObject(COSName.getPDFName("PieceInfo"))?.let { g.kv("l_pieceinfo", InfoSection.cosToString(it), key = "/PieceInfo", mono = true, level = Level.HIGHLIGHT) }
        doc.pages.firstOrNull()?.cosObject?.getDictionaryObject(COSName.getPDFName("PieceInfo"))?.let { g.kv("l_pieceinfo_page", InfoSection.cosToString(it), key = "/PieceInfo", mono = true, level = Level.HIGHLIGHT) }
        return g.build()
    }

}

/** Revision boundaries (raw "%%EOF" markers). */
object Rev {
    fun eofOffsets(src: app.pdfinspector.core.util.ByteSource): List<Long> {
        val r = ArrayList<Long>()
        val pat = "%%EOF".toByteArray()
        val chunk = 1 shl 20
        var pos = 0L
        val buf = ByteArray(chunk + 8)
        while (pos < src.size) {
            val n = src.read(pos, buf, 0, minOf(buf.size.toLong(), src.size - pos).toInt())
            if (n <= 0) break
            var i = Bytes.indexOf(buf, pat, 0, n)
            while (i >= 0) {
                if (i < chunk || pos + n >= src.size) {
                    var end = pos + i + pat.size
                    // include EOL after %%EOF
                    val after = src.readFully(end, 2)
                    if (after.isNotEmpty() && after[0] == '\r'.code.toByte()) { end++; if (after.size > 1 && after[1] == '\n'.code.toByte()) end++ }
                    else if (after.isNotEmpty() && after[0] == '\n'.code.toByte()) end++
                    if (r.isEmpty() || r.last() != end) r.add(end)
                }
                i = Bytes.indexOf(buf, pat, i + 1, n)
            }
            if (pos + n >= src.size) break
            pos += chunk
        }
        return r.distinct().sorted()
    }
}
