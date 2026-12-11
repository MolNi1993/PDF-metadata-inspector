package app.pdfinspector.core.analysis

import com.adobe.internal.xmp.XMPMeta
import com.adobe.internal.xmp.XMPMetaFactory
import com.adobe.internal.xmp.options.ParseOptions
import com.adobe.internal.xmp.properties.XMPPropertyInfo
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import app.pdfinspector.core.model.EditRef
import app.pdfinspector.core.model.EditTarget
import app.pdfinspector.core.model.Entry
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.model.GroupBuilder
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.model.Msg
import app.pdfinspector.core.model.ValueKind
import app.pdfinspector.core.model.XmpPacket
import app.pdfinspector.core.c2pa.DigitalSourceTypes
import app.pdfinspector.core.util.Dates
import app.pdfinspector.core.util.Fmt
import java.util.IdentityHashMap

object XmpNs {
    /** URI → (canonical prefix, description label key) */
    val KNOWN = linkedMapOf(
        "http://purl.org/dc/elements/1.1/" to ("dc" to "ns_dc"),
        "http://ns.adobe.com/xap/1.0/" to ("xmp" to "ns_xmp"),
        "http://ns.adobe.com/xap/1.0/mm/" to ("xmpMM" to "ns_xmpmm"),
        "http://ns.adobe.com/xap/1.0/rights/" to ("xmpRights" to "ns_xmprights"),
        "http://ns.adobe.com/xmp/1.0/DynamicMedia/" to ("xmpDM" to "ns_xmpdm"),
        "http://ns.adobe.com/pdf/1.3/" to ("pdf" to "ns_pdf"),
        "http://ns.adobe.com/pdfx/1.3/" to ("pdfx" to "ns_pdfx"),
        "http://www.aiim.org/pdfa/ns/id/" to ("pdfaid" to "ns_pdfaid"),
        "http://www.aiim.org/pdfua/ns/id/" to ("pdfuaid" to "ns_pdfuaid"),
        "http://www.npes.org/pdfx/ns/id/" to ("pdfxid" to "ns_pdfxid"),
        "http://www.aiim.org/pdfe/ns/id/" to ("pdfe" to "ns_pdfe"),
        "http://www.npes.org/pdfvt/ns/id/" to ("pdfvtid" to "ns_pdfvtid"),
        "http://ns.adobe.com/photoshop/1.0/" to ("photoshop" to "ns_photoshop"),
        "http://ns.adobe.com/exif/1.0/" to ("exif" to "ns_exif"),
        "http://cipa.jp/exif/1.0/" to ("exifEX" to "ns_exifex"),
        "http://ns.adobe.com/tiff/1.0/" to ("tiff" to "ns_tiff"),
        "http://ns.adobe.com/exif/1.0/aux/" to ("aux" to "ns_aux"),
        "http://iptc.org/std/Iptc4xmpCore/1.0/xmlns/" to ("Iptc4xmpCore" to "ns_iptccore"),
        "http://iptc.org/std/Iptc4xmpExt/2008-02-29/" to ("Iptc4xmpExt" to "ns_iptcext"),
        "http://ns.adobe.com/xap/1.0/sType/ResourceEvent#" to ("stEvt" to "ns_stevt"),
        "http://ns.adobe.com/xap/1.0/sType/ResourceRef#" to ("stRef" to "ns_stref"),
        "http://purl.org/dc/terms/" to ("dcterms" to "ns_dcterms"),
        "http://ns.adobe.com/xap/1.0/t/pg/" to ("xmpTPg" to "ns_xmptpg"),
        "http://ns.adobe.com/xap/1.0/g/img/" to ("xmpGImg" to "ns_xmpgimg"),
        "http://ns.adobe.com/camera-raw-settings/1.0/" to ("crs" to "ns_crs"),
        "http://www.aiim.org/pdfa/ns/extension/" to ("pdfaExtension" to "ns_pdfaext"),
        "http://ns.useplus.org/ldf/xmp/1.0/" to ("plus" to "ns_plus"),
        "http://ns.adobe.com/illustrator/1.0/" to ("illustrator" to "ns_illustrator"),
        "http://ns.adobe.com/xap/1.0/bj/" to ("xmpBJ" to "ns_xmpbj"),
        "http://ns.adobe.com/xmp/Identifier/qual/1.0/" to ("xmpidq" to "ns_xmpidq"),
        "http://ns.adobe.com/xap/1.0/sType/ManifestItem#" to ("stMfs" to "ns_stmfs"),
        "http://ns.adobe.com/xap/1.0/sType/Version#" to ("stVer" to "ns_stver"),
    )
    const val MM = "http://ns.adobe.com/xap/1.0/mm/"
    const val EVT = "http://ns.adobe.com/xap/1.0/sType/ResourceEvent#"
    const val REF = "http://ns.adobe.com/xap/1.0/sType/ResourceRef#"

    fun prefix(uri: String): String = KNOWN[uri]?.first
        ?: (try { XMPMetaFactory.getSchemaRegistry().getNamespacePrefix(uri)?.removeSuffix(":") } catch (_: Exception) { null })
        ?: "ns"

    fun isC2pa(uri: String) = uri.contains("c2pa", true) || uri.contains("contentauth", true)

    val RELEVANT = setOf("DocumentID", "InstanceID", "OriginalDocumentID", "CreatorTool", "CreateDate", "ModifyDate", "MetadataDate",
        "History", "SoftwareAgent", "softwareAgent", "DerivedFrom", "Ingredients", "DigitalSourceType", "Rights", "rights", "UsageTerms",
        "WebStatement", "Identifier", "identifier", "Identifiers", "Copyright", "CopyrightNotice", "Marked", "provenance", "Manifest",
        "documentID", "instanceID", "originalDocumentID")
}

object XmpSection {

    fun decode(bytes: ByteArray): String = when {
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> String(bytes, Charsets.UTF_16BE)
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> String(bytes, Charsets.UTF_16LE)
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        else -> String(bytes, Charsets.UTF_8)
    }

    fun parse(xml: String): XMPMeta = XMPMetaFactory.parseFromString(xml,
        ParseOptions().setRequireXMPMeta(false).setAcceptLatin1(true).setFixControlChars(true).setStrictAliasing(false))

    data class Located(val stream: COSStream, val where: Msg, val objRef: String?)

    /** All metadata streams: catalog first, then object-level ones with their owner. */
    fun locate(ctx: Ctx): List<Located> {
        val doc = ctx.doc
        val r = ArrayList<Located>()
        val seen = IdentityHashMap<COSStream, Boolean>()
        val cat = doc.documentCatalog.cosObject
        (cat.getDictionaryObject(COSName.METADATA) as? COSStream)?.let { s ->
            val ref = cat.getItem(COSName.METADATA) as? COSObject
            r.add(Located(s, Msg("v_where_document"), ref?.let { "${it.objectNumber} ${it.generationNumber}" } ?: "catalog")); seen[s] = true
        }
        val pageIndex = IdentityHashMap<COSDictionary, Int>()
        doc.pages.forEachIndexed { i, p -> pageIndex[p.cosObject] = i + 1 }
        for (o in doc.document.objects) {
            ctx.check()
            val base = try { o.getObject() } catch (_: Exception) { null } as? COSDictionary ?: continue
            val item = base.getItem(COSName.METADATA)
            val ms = (if (item is COSObject) item.getObject() else item) as? COSStream ?: continue
            if (seen.containsKey(ms)) continue
            seen[ms] = true
            val ownerRef = "${o.objectNumber} ${o.generationNumber} R"
            val where = when {
                pageIndex.containsKey(base) -> Msg("v_where_page", pageIndex[base])
                base.getCOSName(COSName.SUBTYPE) == COSName.IMAGE -> Msg("v_where_image", ownerRef)
                base.getCOSName(COSName.SUBTYPE) == COSName.FORM -> Msg("v_where_form", ownerRef)
                base.getCOSName(COSName.TYPE) == COSName.FONT || base.getCOSName(COSName.TYPE) == COSName.FONT_DESC -> Msg("v_where_font", ownerRef)
                base.getCOSName(COSName.TYPE) == COSName.FILESPEC || base.getCOSName(COSName.TYPE) == COSName.getPDFName("EmbeddedFile") -> Msg("v_where_file", ownerRef)
                else -> Msg("v_where_object", base.getCOSName(COSName.TYPE)?.name ?: base.getCOSName(COSName.SUBTYPE)?.name ?: "?", ownerRef)
            }
            val msRef = item as? COSObject
            r.add(Located(ms, where, msRef?.let { "${it.objectNumber} ${it.generationNumber}" }))
        }
        // unreferenced metadata streams
        for (o in doc.document.getObjectsByType(COSName.METADATA)) {
            val s = try { o.getObject() } catch (_: Exception) { null } as? COSStream ?: continue
            if (seen.containsKey(s)) continue
            seen[s] = true
            r.add(Located(s, Msg("v_where_orphan", "${o.objectNumber} ${o.generationNumber} R"), "${o.objectNumber} ${o.generationNumber}"))
        }
        return r
    }

    fun build(ctx: Ctx): List<Group> {
        val groups = ArrayList<Group>()
        val located = locate(ctx)
        if (located.isEmpty()) {
            groups.add(GroupBuilder(Msg("g_xmp_overview")).apply { km("l_status", Msg("v_xmp_none"), level = Level.MUTED) }.build())
            ctx.edit = ctx.edit.copy(hasDocXmp = false, objectXmpCount = 0)
            ctx.sum(40, Entry(label = Msg("l_xmp"), valueMsg = Msg("v_none")))
            return groups
        }
        val ov = GroupBuilder(Msg("g_xmp_overview"))
        ov.kv("l_xmp_packets", located.size.toString())
        groups.add(ov.build())
        var docPacket = false
        located.forEachIndexed { idx, loc ->
            ctx.check()
            val bytes = try { PDStream(loc.stream).toByteArray() } catch (e: Exception) { ByteArray(0) }
            val xml = decode(bytes)
            val isDoc = loc.where.k == "v_where_document"
            if (isDoc) docPacket = true
            var err: String? = null
            val meta = try { parse(xml) } catch (e: Exception) { err = e.message ?: e.toString(); null }
            ctx.xmp.add(XmpPacket(idx, loc.where, loc.objRef, xml, bytes.size, err))
            groups.add(packetGroup(ctx, idx, loc, meta, xml, bytes.size, err, isDoc))
        }
        ctx.edit = ctx.edit.copy(hasDocXmp = docPacket, objectXmpCount = located.size - (if (docPacket) 1 else 0))
        ctx.sum(40, Entry(label = Msg("l_xmp"), valueMsg = Msg(if (docPacket) "v_xmp_doc_and_objects" else "v_xmp_objects_only", located.size)))
        return groups
    }

    private fun nsOf(path: String): String? = try {
        XMPMetaFactory.getSchemaRegistry().getNamespaceURI(path.substringBefore('/').substringBefore('[').substringBefore(':'))
    } catch (_: Exception) { null }

    private fun isDateName(path: String) = Regex("(?i)(date|when|time)").containsMatchIn(path.substringAfterLast('/').substringAfter(':'))

    private fun packetGroup(ctx: Ctx, idx: Int, loc: Located, meta: XMPMeta?, xml: String, size: Int, err: String?, isDoc: Boolean): Group {
        val g = GroupBuilder(Msg("g_xmp_packet", idx + 1))
        g.km("l_xmp_where", loc.where, key = loc.objRef?.let { "$it R" })
        g.kv("l_xmp_size", Fmt.group3(size.toLong()) + " B")
        Regex("<\\?xpacket\\s+begin=[\"'][^\"']*[\"']\\s+id=[\"']([^\"']+)[\"']").find(xml)?.let { g.kv("l_xmp_packet_id", it.groupValues[1], key = "xpacket id", mono = true) }
        Regex("x:xmptk=[\"']([^\"']+)[\"']").find(xml)?.let { g.kv("l_xmp_toolkit", it.groupValues[1], key = "x:xmptk") }
        Regex("<\\?xpacket\\s+end=[\"']([rw])[\"']").find(xml)?.let { g.kv("l_xmp_writable", it.groupValues[1], key = "xpacket end") }
        if (err != null) { g.kv("l_xmp_parse_error", err, level = Level.ERROR); g.level = Level.ERROR; return g.build() }
        meta ?: return g.build()

        // collect leaves per namespace
        data class Leaf(val ns: String, val path: String, val value: String, val lang: String?)
        val leaves = ArrayList<Leaf>()
        val it = meta.iterator()
        var count = 0
        while (it.hasNext() && count < 20000) {
            val p = it.next() as XMPPropertyInfo
            val path: String = p.path ?: continue
            val v: String = p.value ?: continue
            val opt = p.options
            if (opt != null && (opt.isCompositeProperty || opt.isSchemaNode || opt.isQualifier)) continue
            if (path.substringAfterLast('/').startsWith("xml:lang") || path.contains("/?")) continue
            if (path.contains("/?xml:lang")) continue
            val ns: String = p.namespace ?: nsOf(path) ?: continue
            val lang = if (opt?.hasLanguage == true) try { meta.getQualifier(ns, path, "http://www.w3.org/XML/1998/namespace", "lang")?.value } catch (_: Exception) { null } else null
            leaves.add(Leaf(ns, path, v, lang)); count++
        }
        // facts for other sections (document packet only)
        if (isDoc) {
            val props = LinkedHashMap<String, String>()
            for (l in leaves) {
                val pfx = XmpNs.KNOWN[l.ns]?.first ?: continue
                val local = l.path.substringAfter(':').substringBefore('[').substringBefore('/')
                val k = "$pfx:$local"
                if (!props.containsKey(k) && !l.path.substringAfter(':').contains('/')) props[k] = l.value
            }
            ctx.docXmpFacts = XmpFacts(props, props["dcterms:provenance"])
        }

        // relevant fields
        val rel = GroupBuilder(Msg("g_xmp_relevant"))
        rel.level = Level.HIGHLIGHT
        for (l in leaves) {
            val local = l.path.substringAfterLast('/').substringAfter(':').substringBefore('[')
            if (local in XmpNs.RELEVANT) rel.add(leafEntry(idx, l.ns, l.path, l.value, l.lang, editable = !l.path.contains("/")))
            if (local == "DigitalSourceType") {
                if (DigitalSourceTypes.isAi(l.value)) ctx.c2pa.aiHints.add("XMP Iptc4xmpExt:DigitalSourceType = ${DigitalSourceTypes.short(l.value)}")
                ctx.c2pa.sourceTypes.add(l.value)
            }
        }
        if (!rel.isEmpty()) g.group(rel.build())

        // edit history (stEvt)
        try { history(meta)?.let { g.group(it) } } catch (_: Exception) {}
        try { refs(meta)?.let { g.group(it) } } catch (_: Exception) {}

        // C2PA references
        val c2 = GroupBuilder(Msg("g_xmp_c2pa"))
        for (l in leaves) if (XmpNs.isC2pa(l.ns) || l.path.endsWith("provenance") || l.value.contains("c2pa", true) || l.value.contains("jumbf", true))
            c2.add(leafEntry(idx, l.ns, l.path, l.value, l.lang, editable = !l.path.contains("/")).copy(level = Level.HIGHLIGHT))
        if (!c2.isEmpty()) g.group(c2.build())

        // all namespaces, dynamically
        val byNs = leaves.groupBy { it.ns }
        val nsg = GroupBuilder(Msg("g_xmp_namespaces", byNs.size))
        for ((ns, list) in byNs) {
            val known = XmpNs.KNOWN[ns]
            val sub = GroupBuilder(rawTitle = "${XmpNs.prefix(ns)}:  $ns")
            sub.km("l_xmp_ns_meaning", known?.let { Msg(it.second) } ?: if (XmpNs.isC2pa(ns)) Msg("ns_c2pa") else Msg("ns_unknown"),
                level = if (known == null) Level.HIGHLIGHT else Level.INFO, edit = EditRef(EditTarget.XMP, "$idx\u0001$ns\u0001", editable = false, deletable = true, kind = ValueKind.XMP_PROPERTY))
            list.forEach { l -> sub.add(leafEntry(idx, l.ns, l.path, l.value, l.lang, editable = !l.path.contains("/"))) }
            nsg.group(sub.build())
        }
        g.group(nsg.build())
        return g.build()
    }

    private fun leafEntry(idx: Int, ns: String, path: String, value: String, lang: String?, editable: Boolean): Entry {
        val edit = EditRef(EditTarget.XMP, "$idx\u0001$ns\u0001$path", editable = editable, deletable = true, kind = ValueKind.XMP_PROPERTY, current = value)
        val extra = ArrayList<Msg>()
        lang?.let { extra.add(Msg("m_xml_lang", it)) }
        if (isDateName(path)) {
            Dates.parseIso(value)?.let { p ->
                return Entry(rawLabel = path, key = path, value = Dates.utc(p.instant), raw = value,
                    extra = extra + listOfNotNull(Msg("m_local_time", Dates.local(p.instant)), if (p.offset == null) Msg("m_no_zone") else null), edit = edit)
            }
        }
        if (path.substringAfterLast(':').startsWith("DigitalSourceType")) extra.add(DigitalSourceTypes.meaning(value))
        return Entry(rawLabel = path, key = path, value = Fmt.oneLine(value), extra = extra, edit = edit, mono = value.length > 60 && !value.contains(' '))
    }

    private fun history(meta: XMPMeta): Group? {
        val n = try { meta.countArrayItems(XmpNs.MM, "History") } catch (_: Exception) { 0 }
        if (n <= 0) return null
        val g = GroupBuilder(Msg("g_xmp_history", n))
        for (i in 1..n) {
            val base = "History[$i]"
            fun f(name: String) = try { meta.getStructField(XmpNs.MM, base, XmpNs.EVT, name)?.value } catch (_: Exception) { null }
            val sub = GroupBuilder(Msg("g_xmp_event", i, f("action") ?: "?"))
            f("action")?.let { sub.rk("stEvt:action", it, key = "stEvt:action") }
            f("when")?.let { w -> val p = Dates.parseIso(w); sub.rk("stEvt:when", p?.let { Dates.utc(it.instant) } ?: w, key = "stEvt:when", raw = w, extra = listOfNotNull(p?.let { Msg("m_local_time", Dates.local(it.instant)) })) }
            f("softwareAgent")?.let { sub.rk("stEvt:softwareAgent", it, key = "stEvt:softwareAgent", level = Level.HIGHLIGHT) }
            f("instanceID")?.let { sub.rk("stEvt:instanceID", it, key = "stEvt:instanceID", mono = true) }
            f("changed")?.let { sub.rk("stEvt:changed", it, key = "stEvt:changed") }
            f("parameters")?.let { sub.rk("stEvt:parameters", it, key = "stEvt:parameters") }
            g.group(sub.build())
        }
        return g.build()
    }

    private fun refs(meta: XMPMeta): Group? {
        val g = GroupBuilder(Msg("g_xmp_refs"))
        val fields = listOf("documentID", "instanceID", "originalDocumentID", "renditionClass", "filePath", "fromPart", "toPart", "lastModifyDate", "manager", "versionID")
        if (meta.doesPropertyExist(XmpNs.MM, "DerivedFrom")) {
            val sub = GroupBuilder(rawTitle = "xmpMM:DerivedFrom")
            for (f in fields) try { meta.getStructField(XmpNs.MM, "DerivedFrom", XmpNs.REF, f)?.value?.let { sub.rk("stRef:$f", it, key = "stRef:$f", mono = true) } } catch (_: Exception) {}
            g.group(sub.build())
        }
        val n = try { meta.countArrayItems(XmpNs.MM, "Ingredients") } catch (_: Exception) { 0 }
        for (i in 1..n) {
            val sub = GroupBuilder(rawTitle = "xmpMM:Ingredients[$i]")
            for (f in fields) try { meta.getStructField(XmpNs.MM, "Ingredients[$i]", XmpNs.REF, f)?.value?.let { sub.rk("stRef:$f", it, key = "stRef:$f", mono = true) } } catch (_: Exception) {}
            g.group(sub.build())
        }
        return if (g.isEmpty()) null else g.build()
    }
}
