package app.pdfinspector.core.edit

import com.adobe.internal.xmp.XMPConst
import com.adobe.internal.xmp.XMPMeta
import com.adobe.internal.xmp.XMPMetaFactory
import com.adobe.internal.xmp.XMPUtils
import com.adobe.internal.xmp.options.PropertyOptions
import com.adobe.internal.xmp.options.SerializeOptions
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import app.pdfinspector.core.util.PdfBoxSetup
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import app.pdfinspector.core.analysis.XmpSection
import app.pdfinspector.core.c2pa.Jumbf
import app.pdfinspector.core.model.ValueKind
import app.pdfinspector.core.util.Bytes
import app.pdfinspector.core.util.Dates
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone
import java.util.UUID

@Serializable
sealed class EditOp {
    @Serializable @SerialName("info_set") data class InfoSet(val key: String, val value: String, val kind: ValueKind = ValueKind.TEXT) : EditOp()
    @Serializable @SerialName("info_delete") data class InfoDelete(val key: String) : EditOp()
    @Serializable @SerialName("info_delete_all") data object InfoDeleteAll : EditOp()
    @Serializable @SerialName("lang") data class SetLang(val lang: String?) : EditOp()
    @Serializable @SerialName("version") data class SetVersion(val version: String) : EditOp()
    @Serializable @SerialName("rotation") data class SetRotation(val pages: String, val degrees: Int) : EditOp()
    @Serializable @SerialName("doc_id") data class SetDocId(val mode: String, val hex: String? = null) : EditOp()
    @Serializable @SerialName("xmp_set") data class XmpSet(val objRef: String?, val ns: String, val prefix: String, val path: String, val value: String) : EditOp()
    @Serializable @SerialName("xmp_delete") data class XmpDelete(val objRef: String?, val ns: String, val path: String) : EditOp()
    @Serializable @SerialName("xmp_replace") data class XmpReplace(val objRef: String?, val xml: String) : EditOp()
    @Serializable @SerialName("xmp_delete_packet") data class XmpDeletePacket(val objRef: String?) : EditOp()
    @Serializable @SerialName("xmp_sync") data object XmpSyncFromInfo : EditOp()
    @Serializable @SerialName("xmp_delete_objects") data object XmpDeleteObjectLevel : EditOp()
    @Serializable @SerialName("clean") data class Clean(
        val info: Boolean = false, val xmp: Boolean = false, val c2pa: Boolean = false, val signatures: Boolean = false,
        val imageMeta: Boolean = false, val embeddedFiles: Boolean = false, val pieceInfo: Boolean = false, val newIds: Boolean = false,
    ) : EditOp()
}

/** Something the user should know after saving. */
sealed class Warning {
    /** The source was encrypted, the new file is not. */
    data object Decrypted : Warning()
    /** A document ID cannot be left out; saving creates a new one. */
    data object NewId : Warning()
    data class NotApplied(val op: EditOp, val reason: String) : Warning()
}

/** What happened while applying the operations. */
class EditResult {
    val done = ArrayList<String>()
    val warnings = ArrayList<Warning>()
    var imagesStripped = 0
    var bytesRemoved = 0L
}

object PdfEditor {
    private val rnd = SecureRandom()

    /**
     * Applies [ops] to [input] and writes the result to [output].
     * @param incremental append an incremental update (keeps earlier signatures' byte ranges intact).
     */
    fun apply(input: File, output: File, ops: List<EditOp>, incremental: Boolean, log: (String) -> Unit = {}): EditResult {
        val res = EditResult()
        PDDocument.load(input, "", PdfBoxSetup.setting()).use { doc ->
            if (doc.isEncrypted) {
                doc.isAllSecurityToBeRemoved = true
                res.warnings.add(Warning.Decrypted)
            }
            val touched = LinkedHashSet<COSBase>()
            for (op in ops) {
                try { applyOne(doc, op, res, touched, log) } catch (e: Exception) {
                    log("Edit ${op.javaClass.simpleName}: ${e.stackTraceToString().take(1500)}"); res.warnings.add(Warning.NotApplied(op, e.message ?: e.toString()))
                }
            }
            if (incremental && !doc.isEncrypted) {
                touched.forEach { (it as? com.tom_roush.pdfbox.cos.COSUpdateInfo)?.isNeedToBeUpdated = true }
                doc.documentCatalog.cosObject.isNeedToBeUpdated = true
                (doc.document.trailer.getDictionaryObject(COSName.INFO) as? COSDictionary)?.isNeedToBeUpdated = true
                output.outputStream().buffered().use { doc.saveIncremental(it) }
                val highest = maxOf(doc.document.objects.maxOfOrNull { it.objectNumber } ?: 0L, doc.document.highestXRefObjectNumber)
                fixTrailerSize(output, input.length(), highest, log)
                res.done.add("saved_incremental")
            } else {
                // The complete file gets a classic cross-reference table: PDFBox forgets the entry of a
                // cross-reference stream for itself
                doc.document.setIsXRefStream(false)
                listOf("Type", "W", "Index", "Filter", "DecodeParms", "Length").forEach { doc.document.trailer.removeItem(COSName.getPDFName(it)) }
                doc.save(output)
                res.done.add("saved_full")
            }
        }
        return res
    }

    private fun deref(b: COSBase?): COSBase? = if (b is COSObject) b.getObject() else b

    /**
     * PDFBox writes /Size of an incremental update from the objects of that update only. It follows the position
     * given by startxref, so its length may change. The bytes before [start] belong to the original and stay untouched.
     */
    private fun fixTrailerSize(f: File, start: Long, highest: Long, log: (String) -> Unit) {
        java.io.RandomAccessFile(f, "rw").use { raf ->
            fun tail(from: Long) = ByteArray((raf.length() - from).toInt()).also { raf.seek(from); raf.readFully(it) }.toString(Charsets.ISO_8859_1)
            val xref = Regex("startxref\\s+(\\d+)").findAll(tail(maxOf(0L, raf.length() - 100))).lastOrNull()?.groupValues?.get(1)?.toLongOrNull() ?: return
            if (xref < start || xref >= raf.length()) return
            val t = tail(xref)
            val own = Regex("^(\\d+) \\d+ obj").find(t)?.groupValues?.get(1)?.toLongOrNull() ?: 0L // cross-reference stream
            val size = maxOf(highest, own) + 1
            val m = Regex("/Size\\s+(\\d+)").find(t) ?: return
            if ((m.groupValues[1].toLongOrNull() ?: return) >= size) return
            raf.seek(xref + m.range.first)
            raf.write(("/Size $size" + t.substring(m.range.last + 1)).toByteArray(Charsets.ISO_8859_1))
            raf.setLength(raf.filePointer)
            log("/Size ${m.groupValues[1]} → $size")
        }
    }

    private fun applyOne(doc: PDDocument, op: EditOp, res: EditResult, touched: MutableSet<COSBase>, log: (String) -> Unit) {
        val trailer = doc.document.trailer
        when (op) {
            is EditOp.InfoSet -> {
                val info = doc.documentInformation.cosObject
                val name = COSName.getPDFName(op.key)
                when (op.kind) {
                    ValueKind.DATE -> {
                        val inst = Dates.parseUserInput(op.value) ?: throw IllegalArgumentException("date: ${op.value}")
                        info.setString(name, Dates.toPdf(inst))
                    }
                    ValueKind.TRAPPED -> info.setName(name, when (op.value.lowercase()) { "true", "ja", "yes" -> "True"; "false", "nein", "no" -> "False"; else -> "Unknown" })
                    else -> info.setString(name, op.value)
                }
                doc.documentInformation = doc.documentInformation
                touched.add(info); res.done.add("info_set:${op.key}")
            }
            is EditOp.InfoDelete -> {
                (trailer.getDictionaryObject(COSName.INFO) as? COSDictionary)?.let { it.removeItem(COSName.getPDFName(op.key)); touched.add(it) }
                res.done.add("info_delete:${op.key}")
            }
            EditOp.InfoDeleteAll -> {
                (trailer.getDictionaryObject(COSName.INFO) as? COSDictionary)?.let { d -> d.keySet().toList().forEach { d.removeItem(it) }; touched.add(d) }
                trailer.removeItem(COSName.INFO)
                res.done.add("info_delete_all")
            }
            is EditOp.SetLang -> {
                val cat = doc.documentCatalog
                if (op.lang.isNullOrBlank()) cat.cosObject.removeItem(COSName.LANG) else cat.language = op.lang.trim()
                touched.add(cat.cosObject); res.done.add("lang")
            }
            is EditOp.SetVersion -> {
                val v = op.version.trim().removePrefix("PDF").trim()
                val f = v.toFloatOrNull() ?: throw IllegalArgumentException("version $v")
                doc.document.version = f
                if (f >= 1.4f) doc.documentCatalog.cosObject.setName(COSName.VERSION, v) else doc.documentCatalog.cosObject.removeItem(COSName.VERSION)
                touched.add(doc.documentCatalog.cosObject); res.done.add("version:$v")
            }
            is EditOp.SetRotation -> {
                val sel = pageSet(op.pages, doc.numberOfPages)
                doc.pages.forEachIndexed { i, p -> if (i + 1 in sel) { p.rotation = ((op.degrees % 360) + 360) % 360; touched.add(p.cosObject) } }
                res.done.add("rotation:${op.degrees}")
            }
            is EditOp.SetDocId -> setId(doc, op.mode, op.hex, res)
            is EditOp.XmpSet -> editXmp(doc, op.objRef, touched) { m ->
                if (XMPMetaFactory.getSchemaRegistry().getNamespacePrefix(op.ns) == null) XMPMetaFactory.getSchemaRegistry().registerNamespace(op.ns, op.prefix.ifBlank { "ns" })
                val path = op.path
                when {
                    path.isBlank() -> {}
                    else -> m.setProperty(op.ns, path, op.value)
                }
                res.done.add("xmp_set:${op.path}")
            }
            is EditOp.XmpDelete -> editXmp(doc, op.objRef, touched) { m ->
                if (op.path.isBlank()) XMPUtils.removeProperties(m, op.ns, null, true, true) else m.deleteProperty(op.ns, op.path)
                res.done.add("xmp_delete:${op.ns}${op.path}")
            }
            is EditOp.XmpReplace -> {
                XmpSection.parse(op.xml) // validates
                val s = metadataStream(doc, op.objRef, create = true) ?: throw IllegalStateException("no stream")
                writeStream(s, op.xml.toByteArray(Charsets.UTF_8)); touched.add(s); res.done.add("xmp_replace")
            }
            is EditOp.XmpDeletePacket -> {
                deletePacket(doc, op.objRef); touched.add(doc.documentCatalog.cosObject); res.done.add("xmp_delete_packet")
            }
            EditOp.XmpSyncFromInfo -> { syncFromInfo(doc, touched); res.done.add("xmp_sync") }
            EditOp.XmpDeleteObjectLevel -> { res.done.add("xmp_delete_objects:" + deleteObjectXmp(doc)) }
            is EditOp.Clean -> clean(doc, op, res, touched, log)
        }
    }

    fun pageSet(spec: String, n: Int): Set<Int> {
        val t = spec.trim().lowercase()
        if (t.isEmpty() || t == "all" || t == "alle" || t == "*") return (1..n).toSet()
        val r = HashSet<Int>()
        t.split(',', ';', ' ').filter { it.isNotBlank() }.forEach { part ->
            val m = Regex("^(\\d*)\\s*[-–]\\s*(\\d*)$").find(part)
            if (m != null) {
                val a = m.groupValues[1].toIntOrNull() ?: 1; val b = m.groupValues[2].toIntOrNull() ?: n
                for (i in a..minOf(b, n)) r.add(i)
            } else part.toIntOrNull()?.let { if (it in 1..n) r.add(it) }
        }
        return r
    }

    private fun setId(doc: PDDocument, mode: String, hex: String?, res: EditResult) {
        val trailer = doc.document.trailer
        when (mode) {
            "delete" -> { trailer.removeItem(COSName.ID); res.done.add("id_delete"); res.warnings.add(Warning.NewId) }
            "hex" -> {
                val b = hex?.replace(Regex("[^0-9a-fA-F]"), "")?.takeIf { it.length % 2 == 0 && it.isNotEmpty() }?.let { Jumbf.hex(it) } ?: throw IllegalArgumentException("hex")
                trailer.setItem(COSName.ID, COSArray().apply { add(COSString(b)); add(COSString(b)) }); res.done.add("id_set")
            }
            else -> {
                val a = ByteArray(16).also { rnd.nextBytes(it) }; val c = ByteArray(16).also { rnd.nextBytes(it) }
                trailer.setItem(COSName.ID, COSArray().apply { add(COSString(a)); add(COSString(c)) }); res.done.add("id_new")
            }
        }
    }

    // ------------------------------------------------------------------------------- XMP

    private fun findObject(doc: PDDocument, ref: String?): COSBase? {
        if (ref == null || ref == "catalog") return null
        val p = ref.trim().removeSuffix("R").trim().split(Regex("\\s+"))
        val num = p.getOrNull(0)?.toLongOrNull() ?: return null
        val gen = p.getOrNull(1)?.toIntOrNull() ?: 0
        return doc.document.getObjectFromPool(COSObjectKey(num, gen))?.getObject()
    }

    /** The metadata stream addressed by [objRef] (null/"catalog" = document level). */
    private fun metadataStream(doc: PDDocument, objRef: String?, create: Boolean): COSStream? {
        val cat = doc.documentCatalog.cosObject
        val catRef = cat.getItem(COSName.METADATA) as? COSObject
        val isDoc = objRef == null || objRef == "catalog" || (catRef != null && objRef.startsWith("${catRef.objectNumber} ${catRef.generationNumber}"))
        if (isDoc) {
            (cat.getDictionaryObject(COSName.METADATA) as? COSStream)?.let { return it }
            if (!create) return null
            val s = doc.document.createCOSStream()
            s.setItem(COSName.TYPE, COSName.METADATA); s.setItem(COSName.SUBTYPE, COSName.getPDFName("XML"))
            cat.setItem(COSName.METADATA, s)
            return s
        }
        return findObject(doc, objRef) as? COSStream
    }

    private fun writeStream(s: COSStream, bytes: ByteArray) {
        s.removeItem(COSName.FILTER); s.removeItem(COSName.DECODE_PARMS)
        s.createOutputStream().use { it.write(bytes) }
        s.setItem(COSName.TYPE, COSName.METADATA); s.setItem(COSName.SUBTYPE, COSName.getPDFName("XML"))
    }

    private fun serialize(m: XMPMeta): ByteArray =
        XMPMetaFactory.serializeToBuffer(m, SerializeOptions().setPadding(2048).setUseCanonicalFormat(false).setEncodeUTF16BE(false))

    private fun editXmp(doc: PDDocument, objRef: String?, touched: MutableSet<COSBase>, block: (XMPMeta) -> Unit) {
        val s = metadataStream(doc, objRef, create = true) ?: throw IllegalStateException("XMP stream $objRef not found")
        val bytes = try { PDStream(s).toByteArray() } catch (_: Exception) { ByteArray(0) }
        val meta = if (bytes.isEmpty()) XMPMetaFactory.create() else XmpSection.parse(XmpSection.decode(bytes))
        block(meta)
        writeStream(s, serialize(meta))
        touched.add(s); touched.add(doc.documentCatalog.cosObject)
    }

    private fun deletePacket(doc: PDDocument, objRef: String?) {
        val cat = doc.documentCatalog.cosObject
        val target = metadataStream(doc, objRef, create = false) ?: return
        if (cat.getDictionaryObject(COSName.METADATA) === target) { cat.removeItem(COSName.METADATA); return }
        for (o in doc.document.objects) {
            val d = try { o.getObject() } catch (_: Exception) { null } as? COSDictionary ?: continue
            if (deref(d.getItem(COSName.METADATA)) === target) d.removeItem(COSName.METADATA)
        }
    }

    private fun deleteObjectXmp(doc: PDDocument): Int {
        val cat = doc.documentCatalog.cosObject
        var n = 0
        for (o in doc.document.objects) {
            val d = try { o.getObject() } catch (_: Exception) { null } as? COSDictionary ?: continue
            if (d === cat) continue
            if (d.containsKey(COSName.METADATA)) { d.removeItem(COSName.METADATA); n++ }
        }
        doc.pages.forEach { p -> if (p.cosObject.containsKey(COSName.METADATA)) { p.cosObject.removeItem(COSName.METADATA); n++ } }
        return n
    }

    private fun cal(pdfDate: String?): Calendar? = Dates.parsePdf(pdfDate)?.let { p ->
        GregorianCalendar(TimeZone.getTimeZone(p.offset ?: java.time.ZoneOffset.UTC)).apply { timeInMillis = p.instant.toEpochMilli() }
    }

    /** Create or update the document XMP so that it matches the Info dictionary. */
    fun syncFromInfo(doc: PDDocument, touched: MutableSet<COSBase>) {
        val info = doc.document.trailer.getDictionaryObject(COSName.INFO) as? COSDictionary
        fun str(k: String) = info?.getString(COSName.getPDFName(k))
        editXmp(doc, null, touched) { m ->
            val dc = XMPConst.NS_DC; val xmp = XMPConst.NS_XMP; val pdf = XMPConst.NS_PDF; val mm = XMPConst.NS_XMP_MM
            fun setOrDel(ns: String, p: String, v: String?) { if (v == null) m.deleteProperty(ns, p) else m.setProperty(ns, p, v) }
            str("Title")?.let { m.setLocalizedText(dc, "title", "", "x-default", it) } ?: m.deleteProperty(dc, "title")
            m.deleteProperty(dc, "creator"); str("Author")?.let { m.appendArrayItem(dc, "creator", PropertyOptions().setArrayOrdered(true), it, null) }
            str("Subject")?.let { m.setLocalizedText(dc, "description", "", "x-default", it) } ?: m.deleteProperty(dc, "description")
            setOrDel(pdf, "Keywords", str("Keywords")); setOrDel(pdf, "Producer", str("Producer"))
            setOrDel(xmp, "CreatorTool", str("Creator"))
            setOrDel(xmp, "CreateDate", str("CreationDate")?.let { Dates.parsePdf(it) }?.let { Dates.toIso(it.instant, it.offset ?: java.time.ZoneOffset.UTC) })
            setOrDel(xmp, "ModifyDate", str("ModDate")?.let { Dates.parsePdf(it) }?.let { Dates.toIso(it.instant, it.offset ?: java.time.ZoneOffset.UTC) })
            m.setProperty(xmp, "MetadataDate", Dates.toIso(Instant.now()))
            str("Trapped")?.let { m.setProperty(pdf, "Trapped", it) }
            if (!m.doesPropertyExist(mm, "DocumentID")) m.setProperty(mm, "DocumentID", "uuid:" + UUID.randomUUID())
            m.setProperty(mm, "InstanceID", "uuid:" + UUID.randomUUID())
        }
    }

    // ------------------------------------------------------------------------------- cleaning

    private fun clean(doc: PDDocument, c: EditOp.Clean, res: EditResult, touched: MutableSet<COSBase>, log: (String) -> Unit) {
        val cat = doc.documentCatalog.cosObject
        if (c.info) { applyOne(doc, EditOp.InfoDeleteAll, res, touched, log) }
        if (c.xmp) {
            cat.removeItem(COSName.METADATA)
            res.done.add("xmp_doc_removed"); res.done.add("xmp_objects_removed:" + deleteObjectXmp(doc))
        }
        if (c.signatures) {
            val acro = doc.documentCatalog.acroForm
            var n = 0
            if (acro != null) {
                val sigFields = acro.fieldTree.filterIsInstance<PDSignatureField>()
                val widgets = sigFields.flatMap { it.widgets }.map { it.cosObject }.toHashSet()
                doc.pages.forEach { p ->
                    val annots = p.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: return@forEach
                    val keep = COSArray()
                    annots.forEach { a -> if (deref(a) !in widgets) keep.add(a) }
                    if (keep.size() != annots.size()) { p.cosObject.setItem(COSName.ANNOTS, keep); touched.add(p.cosObject) }
                }
                fun prune(arr: COSArray?): COSArray? {
                    arr ?: return null
                    val out = COSArray()
                    arr.forEach { f ->
                        val d = deref(f) as? COSDictionary ?: return@forEach
                        if (d.getNameAsString(COSName.FT) == "Sig" || (d.getDictionaryObject(COSName.V) as? COSDictionary)?.getNameAsString(COSName.TYPE) == "Sig") { n++; return@forEach }
                        prune(d.getDictionaryObject(COSName.KIDS) as? COSArray)?.let { k -> d.setItem(COSName.KIDS, k) }
                        out.add(f)
                    }
                    return out
                }
                prune(acro.cosObject.getDictionaryObject(COSName.FIELDS) as? COSArray)?.let { acro.cosObject.setItem(COSName.FIELDS, it) }
                acro.cosObject.removeItem(COSName.getPDFName("SigFlags"))
                touched.add(acro.cosObject)
            }
            cat.removeItem(COSName.PERMS); cat.removeItem(COSName.getPDFName("DSS"))
            res.done.add("signatures_removed:$n")
        }
        if (c.c2pa || c.embeddedFiles) cleanEmbedded(doc, c.embeddedFiles, res)
        if (c.c2pa || c.imageMeta) {
            for (o in doc.document.objects) {
                val s = try { o.getObject() } catch (_: Exception) { null } as? COSStream ?: continue
                if (s.getCOSName(COSName.SUBTYPE) != COSName.IMAGE) continue
                if (c.imageMeta && s.containsKey(COSName.METADATA)) s.removeItem(COSName.METADATA)
                val filters = PDStream(s).filters?.map { it.name } ?: continue
                if (filters.lastOrNull() !in listOf("DCTDecode", "DCT")) continue
                if (filters.size != 1) continue // leave chained filters untouched (rare)
                val raw = try { s.createRawInputStream().use { it.readBytes() } } catch (_: Exception) { continue }
                val stripped = JpegStrip.strip(raw, exif = c.imageMeta, xmp = c.imageMeta, iptc = c.imageMeta, comments = c.imageMeta, jumbf = c.c2pa)
                if (stripped.size < raw.size) {
                    s.createRawOutputStream().use { it.write(stripped) }
                    res.imagesStripped++; res.bytesRemoved += raw.size - stripped.size
                }
            }
            res.done.add("images_stripped:${res.imagesStripped}")
        }
        if (c.c2pa) {
            // XMP reference to remote manifests
            if (cat.getDictionaryObject(COSName.METADATA) is COSStream) try {
                editXmp(doc, null, touched) { m -> m.deleteProperty("http://purl.org/dc/terms/", "provenance") }
            } catch (_: Exception) {}
        }
        if (c.pieceInfo) {
            cat.removeItem(COSName.getPDFName("PieceInfo"))
            doc.pages.forEach { it.cosObject.removeItem(COSName.getPDFName("PieceInfo")) }
            res.done.add("pieceinfo_removed")
        }
        if (c.newIds) setId(doc, "new", null, res)
        touched.add(cat)
    }

    private fun isC2paFileSpec(d: COSDictionary): Boolean {
        if (d.getNameAsString(COSName.getPDFName("AFRelationship")) == "C2PA_Manifest") return true
        val ef = d.getDictionaryObject(COSName.EF) as? COSDictionary ?: return false
        val s = (ef.getDictionaryObject(COSName.getPDFName("UF")) ?: ef.getDictionaryObject(COSName.F)) as? COSStream ?: return false
        val sub = s.getNameAsString(COSName.SUBTYPE)
        if (sub == "application/c2pa" || sub == "application/x-c2pa-manifest-store") return true
        return try { s.createInputStream().use { ins -> val b = ByteArray(64); var n = 0; while (n < 64) { val r = ins.read(b, n, 64 - n); if (r <= 0) break; n += r }; Jumbf.looksLikeJumbf(b) && Bytes.indexOf(b, "jumd".toByteArray(), 0, n) >= 0 } } catch (_: Exception) { false }
    }

    /** Remove C2PA file specs (or all embedded files) from /AF, /EmbeddedFiles and FileAttachment annotations. */
    private fun cleanEmbedded(doc: PDDocument, all: Boolean, res: EditResult) {
        val cat = doc.documentCatalog.cosObject
        var removed = 0
        fun filterAf(d: COSDictionary) {
            val af = d.getDictionaryObject(COSName.getPDFName("AF")) as? COSArray ?: return
            val keep = COSArray()
            af.forEach { x -> val fs = deref(x) as? COSDictionary; if (fs != null && (all || isC2paFileSpec(fs))) removed++ else keep.add(x) }
            if (keep.size() == 0) d.removeItem(COSName.getPDFName("AF")) else d.setItem(COSName.getPDFName("AF"), keep)
        }
        filterAf(cat)
        doc.pages.forEach { filterAf(it.cosObject) }
        val names = cat.getDictionaryObject(COSName.NAMES) as? COSDictionary
        val ef = names?.getDictionaryObject(COSName.EMBEDDED_FILES) as? COSDictionary
        if (ef != null) {
            if (all) { names.removeItem(COSName.EMBEDDED_FILES); removed++ }
            else {
                fun walk(node: COSDictionary, depth: Int) {
                    if (depth > 20) return
                    (node.getDictionaryObject(COSName.NAMES) as? COSArray)?.let { arr ->
                        val keep = COSArray()
                        var i = 0
                        while (i + 1 < arr.size()) {
                            val fs = deref(arr.get(i + 1)) as? COSDictionary
                            if (fs != null && isC2paFileSpec(fs)) removed++ else { keep.add(arr.get(i)); keep.add(arr.get(i + 1)) }
                            i += 2
                        }
                        node.setItem(COSName.NAMES, keep)
                    }
                    (node.getDictionaryObject(COSName.KIDS) as? COSArray)?.forEach { k -> (deref(k) as? COSDictionary)?.let { walk(it, depth + 1) } }
                }
                walk(ef, 0)
            }
        }
        doc.pages.forEach { p ->
            val annots = p.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: return@forEach
            val keep = COSArray()
            annots.forEach { a ->
                val d = deref(a) as? COSDictionary
                val fs = d?.getDictionaryObject(COSName.getPDFName("FS")) as? COSDictionary
                if (d != null && d.getNameAsString(COSName.SUBTYPE) == "FileAttachment" && fs != null && (all || isC2paFileSpec(fs))) removed++ else keep.add(a)
            }
            if (keep.size() != annots.size()) p.cosObject.setItem(COSName.ANNOTS, keep)
        }
        res.done.add((if (all) "embedded_removed:" else "c2pa_removed:") + removed)
    }
}

/** Lossless JPEG metadata removal: drops marker segments without touching the entropy-coded data. */
object JpegStrip {
    fun strip(b: ByteArray, exif: Boolean, xmp: Boolean, iptc: Boolean, comments: Boolean, jumbf: Boolean): ByteArray {
        if (b.size < 4 || (b[0].toInt() and 0xff) != 0xFF || (b[1].toInt() and 0xff) != 0xD8) return b
        val out = ByteArrayOutputStream(b.size)
        out.write(b, 0, 2)
        var p = 2
        while (p + 4 <= b.size) {
            if ((b[p].toInt() and 0xff) != 0xFF) break
            val m = b[p + 1].toInt() and 0xff
            if (m == 0xFF) { p++; continue }
            if (m == 0xDA) break // start of scan: copy the rest verbatim
            if (m == 0x01 || m in 0xD0..0xD7) { out.write(b, p, 2); p += 2; continue }
            val l = Bytes.u16be(b, p + 2)
            if (l < 2 || p + 2 + l > b.size) break
            val id = String(b, p + 4, minOf(30, l - 2), Charsets.ISO_8859_1)
            val drop = when (m) {
                0xE1 -> (exif && id.startsWith("Exif")) || (xmp && (id.startsWith("http://ns.adobe.com/xap") || id.startsWith("http://ns.adobe.com/xmp")))
                0xED -> iptc
                0xEB -> jumbf && id.startsWith("JP")
                0xFE -> comments
                else -> false
            }
            if (!drop) out.write(b, p, 2 + l)
            p += 2 + l
        }
        out.write(b, p, b.size - p)
        return out.toByteArray()
    }
}
