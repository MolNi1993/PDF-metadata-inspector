package app.pdfinspector.core.analysis

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSBoolean
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSString
import app.pdfinspector.core.model.EditRef
import app.pdfinspector.core.model.EditTarget
import app.pdfinspector.core.model.Entry
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.model.GroupBuilder
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.model.Msg
import app.pdfinspector.core.model.ValueKind
import app.pdfinspector.core.util.Dates
import app.pdfinspector.core.util.Fmt

object InfoSection {
    val STANDARD = linkedMapOf(
        "Title" to "l_title", "Author" to "l_author", "Subject" to "l_subject", "Keywords" to "l_keywords",
        "Creator" to "l_creator", "Producer" to "l_producer", "CreationDate" to "l_creation_date",
        "ModDate" to "l_mod_date", "Trapped" to "l_trapped",
    )
    val DATE_KEYS = setOf("CreationDate", "ModDate")

    fun cosToString(b: COSBase?): String = when (val v = if (b is COSObject) b.getObject() else b) {
        null -> ""
        is COSString -> v.string
        is COSName -> v.name
        is COSNumber -> v.toString().removePrefix("COSInt{").removePrefix("COSFloat{").removeSuffix("}")
        is COSBoolean -> v.value.toString()
        is COSArray -> v.toList().joinToString(", ", "[", "]") { cosToString(it) }
        is COSDictionary -> "<<" + v.keySet().joinToString(" ") { "/" + it.name } + ">>"
        else -> v.toString()
    }

    /** Raw form for display: hex for strings that are not plain text. */
    private fun rawOf(b: COSBase?): String? {
        val v = if (b is COSObject) b.getObject() else b
        if (v is COSString) {
            val bytes = v.bytes
            val txt = v.string
            if (!Fmt.printable(txt)) return "<" + Fmt.hex(bytes, 512) + ">"
            if (bytes.size >= 2 && (bytes[0].toInt() and 0xff) == 0xFE && (bytes[1].toInt() and 0xff) == 0xFF) return "UTF-16BE: <" + Fmt.hex(bytes, 256) + ">"
            if (bytes.size >= 3 && (bytes[0].toInt() and 0xff) == 0xEF && (bytes[1].toInt() and 0xff) == 0xBB) return "UTF-8: <" + Fmt.hex(bytes, 256) + ">"
        }
        if (v is COSName) return "/" + v.name
        return null
    }

    fun dateEntry(labelKey: String?, rawLabel: String?, key: String, raw: String, edit: EditRef?, iso: Boolean = false): Entry {
        val p = if (iso) Dates.parseIso(raw) else Dates.parsePdf(raw)
        return if (p == null) Entry(label = labelKey?.let { Msg(it) }, rawLabel = rawLabel, key = key, value = raw, extra = listOf(Msg("m_date_unparsable")), level = Level.WARN, edit = edit)
        else Entry(
            label = labelKey?.let { Msg(it) }, rawLabel = rawLabel, key = key,
            value = Dates.utc(p.instant), raw = raw,
            extra = listOfNotNull(Msg("m_local_time", Dates.local(p.instant)), if (p.offset == null) Msg("m_no_zone") else Msg("m_orig_offset", p.offset.id)),
            edit = edit,
        )
    }

    fun build(ctx: Ctx): List<Group> {
        val trailer = ctx.doc.document.trailer
        val infoBase = trailer.getDictionaryObject(COSName.INFO)
        val info = infoBase as? COSDictionary
        val g = GroupBuilder(Msg("g_info_dict"))
        val editMap = LinkedHashMap<String, String>()
        if (info == null) {
            g.km("l_status", Msg("v_info_missing"), level = Level.MUTED)
        } else {
            val ref = trailer.getItem(COSName.INFO)
            if (ref is COSObject) g.kv("l_object_ref", "${ref.objectNumber} ${ref.generationNumber} R", key = "/Info", mono = true)
        }
        // standard keys always listed (missing ones can be created)
        for ((k, label) in STANDARD) {
            val item = info?.getDictionaryObject(COSName.getPDFName(k))
            val kind = when { k in DATE_KEYS -> ValueKind.DATE; k == "Trapped" -> ValueKind.TRAPPED; else -> ValueKind.TEXT }
            if (item == null) {
                g.add(Entry(label = Msg(label), key = "/$k", valueMsg = Msg("v_not_present"), level = Level.MUTED,
                    edit = EditRef(EditTarget.INFO, k, editable = true, deletable = false, kind = kind)))
                continue
            }
            val s = cosToString(item)
            editMap[k] = s
            val edit = EditRef(EditTarget.INFO, k, kind = kind, current = s)
            if (k in DATE_KEYS) g.add(dateEntry(label, null, "/$k", s, edit))
            else g.add(Entry(label = Msg(label), key = "/$k", value = s, raw = rawOf(item), edit = edit,
                extra = if (k == "Trapped") listOf(Msg(when (s) { "True" -> "m_trapped_true"; "False" -> "m_trapped_false"; else -> "m_trapped_unknown" })) else emptyList()))
        }
        val custom = GroupBuilder(Msg("g_info_custom"))
        info?.keySet()?.filter { it.name !in STANDARD.keys }?.forEach { n ->
            val item = info.getDictionaryObject(n)
            val s = cosToString(item)
            editMap[n.name] = s
            val edit = EditRef(EditTarget.INFO, n.name, kind = ValueKind.TEXT, current = s)
            val looksDate = s.startsWith("D:") && Dates.parsePdf(s) != null
            if (looksDate) custom.add(dateEntry(null, n.name, "/" + n.name, s, edit.copy(kind = ValueKind.DATE)))
            else custom.add(Entry(rawLabel = n.name, key = "/" + n.name, value = Fmt.oneLine(s), raw = rawOf(item), edit = edit, level = Level.HIGHLIGHT))
        }
        if (custom.isEmpty()) custom.km("l_status", Msg("v_none"), level = Level.MUTED)
        ctx.edit = ctx.edit.copy(info = editMap)

        // comparison with XMP (consistency is a classic provenance indicator)
        val cmp = GroupBuilder(Msg("g_info_vs_xmp"))
        val x = ctx.docXmpFacts.props
        fun cmpLine(k: String, xKey: String, isDate: Boolean = false) {
            val a = editMap[k]; val b = x[xKey] ?: return
            if (a == null) { cmp.rk("/$k ↔ $xKey", b, extra = listOf(Msg("m_only_xmp")), level = Level.WARN); return }
            val same = if (isDate) Dates.parsePdf(a)?.instant == Dates.parseIso(b)?.instant else a.trim() == b.trim()
            cmp.rk("/$k ↔ $xKey", if (same) a else "$a ≠ $b", extra = listOf(Msg(if (same) "m_consistent" else "m_inconsistent")), level = if (same) Level.OK else Level.WARN)
        }
        if (x.isNotEmpty()) {
            cmpLine("Title", "dc:title"); cmpLine("Author", "dc:creator"); cmpLine("Subject", "dc:description")
            cmpLine("Keywords", "pdf:Keywords"); cmpLine("Creator", "xmp:CreatorTool"); cmpLine("Producer", "pdf:Producer")
            cmpLine("CreationDate", "xmp:CreateDate", true); cmpLine("ModDate", "xmp:ModifyDate", true)
        }
        // summary facts
        editMap["Producer"]?.let { ctx.sum(20, Entry(label = Msg("l_producer"), key = "/Producer", value = it)) }
        editMap["Creator"]?.let { ctx.sum(21, Entry(label = Msg("l_creator"), key = "/Creator", value = it)) }
        editMap["Author"]?.let { ctx.sum(19, Entry(label = Msg("l_author"), key = "/Author", value = it)) }
        editMap["CreationDate"]?.let { ctx.sum(22, dateEntry("l_creation_date", null, "/CreationDate", it, null)) }
        editMap["ModDate"]?.let { ctx.sum(23, dateEntry("l_mod_date", null, "/ModDate", it, null)) }
        return listOfNotNull(g.build(), custom.build(), cmp.takeIf { !it.isEmpty() }?.build())
    }
}
