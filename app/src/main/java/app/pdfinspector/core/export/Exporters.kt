package app.pdfinspector.core.export

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import app.pdfinspector.core.export.sdocx.SdocxBuilder
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.model.Report
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class ExportFormat(val ext: String, val mime: String) {
    TXT("txt", "text/plain"),
    PDF("pdf", "application/pdf"),
    SDOCX("sdocx", "application/octet-stream"),
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    JSON("json", "application/json"),
    XMP("xml", "application/xml"),
}

object TxtExport {
    fun write(r: RReport, out: OutputStream, l: L10n) {
        val w = out.bufferedWriter(Charsets.UTF_8)
        w.write(r.title); w.newLine()
        w.write("=".repeat(r.title.length.coerceAtMost(80))); w.newLine()
        r.meta.forEach { (k, v) -> w.write("$k: $v"); w.newLine() }
        for (s in r.sections) {
            w.newLine(); w.write("##### ${s.title} #####"); w.newLine()
            s.groups.forEach { group(w, it, 0, l) }
        }
        w.flush()
    }

    private fun group(w: java.io.Writer, g: RGroup, depth: Int, l: L10n) {
        val ind = "  ".repeat(depth)
        if (g.title.isNotEmpty()) { w.write("\n$ind== ${g.title} =="); if (g.level == Level.ERROR || g.level == Level.WARN) w.write("  [${l.level(g.level)}]"); w.write("\n") }
        g.note?.let { w.write("$ind  ($it)\n") }
        for (e in g.entries) {
            val mark = when (e.level) { Level.OK -> "✓ "; Level.WARN -> "⚠ "; Level.ERROR -> "✗ "; Level.HIGHLIGHT -> "★ "; else -> "" }
            val label = e.label.ifEmpty { e.key ?: "" }
            val key = e.key?.takeIf { it != label }?.let { " [$it]" } ?: ""
            val v = e.value.replace("\n", "\n$ind      ")
            w.write("$ind  $mark$label$key: $v\n")
            e.raw?.let { w.write("$ind      ${l.t("l_raw_value")}: ${it.replace("\n", "\n$ind      ")}\n") }
            e.notes.forEach { n -> w.write("$ind      → $n\n") }
        }
        g.groups.forEach { group(w, it, depth + 1, l) }
    }
}

object JsonExport {
    private val json = Json { prettyPrint = true; encodeDefaults = false }

    fun write(rep: Report, r: RReport, out: OutputStream) {
        val o = buildJsonObject {
            put("generator", rep.appVersion)
            put("format", "pdf-inspektor-report/1")
            put("file", buildJsonObject {
                put("name", rep.fs.displayName); put("uri", rep.fs.uri); rep.fs.path?.let { put("path", it) }; put("size", rep.fs.size)
                rep.sha256?.let { put("sha256", it) }
            })
            put("analyzedAt", app.pdfinspector.core.util.Dates.utcMillis(rep.analyzedAt))
            put("meta", JsonObject(r.meta.associate { it.first to JsonPrimitive(it.second) }))
            put("sections", JsonArray(r.sections.map { s -> buildJsonObject { put("id", s.id.name.lowercase()); put("title", s.title); put("groups", JsonArray(s.groups.map { group(it) })) } }))
            put("xmp", buildJsonArray { rep.xmp.forEach { p -> add(buildJsonObject { put("index", p.index); put("where", p.where.k + p.where.a.joinToString(",", "(", ")")); p.objRef?.let { put("object", it) }; put("bytes", p.bytes); put("xml", p.xml) }) } })
        }
        out.write(json.encodeToString(JsonObject.serializer(), o).toByteArray(Charsets.UTF_8))
    }

    private fun group(g: RGroup): JsonObject = buildJsonObject {
        put("title", g.title)
        g.note?.let { put("note", it) }
        if (g.level != Level.INFO) put("level", g.level.name.lowercase())
        put("entries", JsonArray(g.entries.map { e ->
            buildJsonObject {
                put("label", e.label); e.key?.let { put("key", it) }; put("value", e.value); e.raw?.let { put("raw", it) }
                if (e.notes.isNotEmpty()) put("notes", JsonArray(e.notes.map { JsonPrimitive(it) }))
                if (e.level != Level.INFO) put("level", e.level.name.lowercase())
            }
        }))
        if (g.groups.isNotEmpty()) put("groups", JsonArray(g.groups.map { group(it) }))
    }
}

object XmlEsc {
    fun esc(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (c in s) {
            when {
                c == '&' -> sb.append("&amp;"); c == '<' -> sb.append("&lt;"); c == '>' -> sb.append("&gt;"); c == '"' -> sb.append("&quot;")
                c == '\t' || c == '\n' || c == '\r' -> sb.append(c)
                c < ' ' || c == '￾' || c == '￿' -> sb.append('�')
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }
}

/** Minimal XLSX writer (inline strings, one header style). */
class XlsxWriter {
    private val sheets = ArrayList<Pair<String, List<List<String>>>>()
    private val widths = ArrayList<List<Int>>()

    fun sheet(name: String, rows: List<List<String>>, colWidths: List<Int>) {
        var n = name.replace(Regex("[\\[\\]:*?/\\\\]"), " ").take(31).ifBlank { "Sheet" }
        var i = 2
        while (sheets.any { it.first.equals(n, true) }) { n = name.take(27) + " ($i)"; i++ }
        sheets.add(n to rows); widths.add(colWidths)
    }

    private fun col(i: Int): String { var n = i + 1; val sb = StringBuilder(); while (n > 0) { val r = (n - 1) % 26; sb.insert(0, ('A' + r)); n = (n - 1) / 26 }; return sb.toString() }

    fun write(out: OutputStream, title: String, creator: String = "PDF inspector") {
        val z = ZipOutputStream(out)
        fun put(name: String, s: String) { z.putNextEntry(ZipEntry(name)); z.write(s.toByteArray(Charsets.UTF_8)); z.closeEntry() }
        put("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/><Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>""" +
            sheets.indices.joinToString("") { """<Override PartName="/xl/worksheets/sheet${it + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""" } + "</Types>")
        put("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/></Relationships>""")
        put("docProps/core.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:dcterms="http://purl.org/dc/terms/" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><dc:title>${XmlEsc.esc(title)}</dc:title><dc:creator>${XmlEsc.esc(creator)}</dc:creator></cp:coreProperties>""")
        put("xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>""" +
            sheets.indices.joinToString("") { """<sheet name="${XmlEsc.esc(sheets[it].first)}" sheetId="${it + 1}" r:id="rId${it + 1}"/>""" } + "</sheets></workbook>")
        put("xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            sheets.indices.joinToString("") { """<Relationship Id="rId${it + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${it + 1}.xml"/>""" } +
            """<Relationship Id="rId${sheets.size + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""")
        put("xl/styles.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFDDE7F3"/><bgColor indexed="64"/></patternFill></fill></fills><borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="3"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0" applyAlignment="1"><alignment vertical="top" wrapText="1"/></xf><xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/><xf numFmtId="49" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1" applyAlignment="1"><alignment vertical="top" wrapText="1"/></xf></cellXfs><cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>""")
        sheets.forEachIndexed { si, (_, rows) ->
            val sb = StringBuilder("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews><cols>""")
            widths[si].forEachIndexed { ci, w -> sb.append("""<col min="${ci + 1}" max="${ci + 1}" width="$w" customWidth="1"/>""") }
            sb.append("</cols><sheetData>")
            rows.forEachIndexed { ri, row ->
                sb.append("<row r=\"${ri + 1}\">")
                row.forEachIndexed { ci, v ->
                    val style = if (ri == 0) 1 else 2
                    val t = if (v.length > 32000) v.substring(0, 32000) + "…" else v
                    sb.append("<c r=\"${col(ci)}${ri + 1}\" s=\"$style\" t=\"inlineStr\"><is><t xml:space=\"preserve\">").append(XmlEsc.esc(t)).append("</t></is></c>")
                }
                sb.append("</row>")
            }
            sb.append("</sheetData>")
            if (rows.size > 1) sb.append("<autoFilter ref=\"A1:${col((rows.maxOfOrNull { it.size } ?: 1) - 1)}${rows.size}\"/>")
            sb.append("</worksheet>")
            put("xl/worksheets/sheet${si + 1}.xml", sb.toString())
        }
        z.finish(); z.flush()
    }
}

object XlsxExport {
    fun header(l: L10n) = listOf(l.t("col_group"), l.t("col_field"), l.t("col_key"), l.t("col_value"), l.t("col_raw"), l.t("col_notes"), l.t("col_status"))
    private val W = listOf(34, 30, 26, 60, 40, 40, 12)

    fun rowsOf(s: RSection, l: L10n): List<List<String>> {
        val rows = ArrayList<List<String>>()
        rows.add(header(l))
        val flat = ArrayList<Pair<String, REntry>>()
        s.groups.forEach { ReportView.rows(it, "", flat) }
        flat.forEach { (p, e) -> rows.add(listOf(p, e.label, e.key ?: "", e.value, e.raw ?: "", e.notes.joinToString(" · "), l.level(e.level))) }
        return rows
    }

    fun write(r: RReport, out: OutputStream, l: L10n) {
        val x = XlsxWriter()
        val meta = ArrayList<List<String>>()
        meta.add(listOf(l.t("col_field"), l.t("col_value")))
        r.meta.forEach { meta.add(listOf(it.first, it.second)) }
        x.sheet(l.t("sheet_report"), meta, listOf(30, 80))
        r.sections.forEach { s -> x.sheet(s.title, rowsOf(s, l), W) }
        x.write(out, r.title + " – " + r.fileName, l.appName())
    }

    /** One row per file for comparing many PDFs. */
    fun writeCollection(reports: List<RReport>, out: OutputStream, l: L10n) {
        val x = XlsxWriter()
        val fields = LinkedHashSet<String>()
        val maps = reports.map { r ->
            val m = LinkedHashMap<String, String>()
            r.sections.firstOrNull()?.groups?.forEach { g -> g.entries.forEach { e -> fields.add(e.label); m[e.label] = e.value + (e.notes.takeIf { it.isNotEmpty() }?.joinToString(" · ", " (", ")") ?: "") } }
            m
        }
        val rows = ArrayList<List<String>>()
        rows.add(listOf(l.t("l_file_name")) + fields)
        reports.forEachIndexed { i, r -> rows.add(listOf(r.fileName) + fields.map { maps[i][it] ?: "" }) }
        x.sheet(l.t("s_summary"), rows, listOf(40) + fields.map { 30 })
        val all = ArrayList<List<String>>()
        all.add(listOf(l.t("l_file_name"), l.t("col_section")) + header(l))
        reports.forEach { r -> r.sections.forEach { s -> rowsOf(s, l).drop(1).forEach { row -> all.add(listOf(r.fileName, s.title) + row) } } }
        x.sheet(l.t("sheet_all"), all, listOf(30, 18) + W)
        x.write(out, l.appName() + " – " + l.t("report_collection"), l.appName())
    }
}

/** Minimal DOCX writer: headings + three-column tables. */
object DocxExport {
    fun write(r: RReport, out: OutputStream, l: L10n) {
        val body = StringBuilder()
        fun p(text: String, style: String? = null, bold: Boolean = false, mono: Boolean = false, color: String? = null) {
            body.append("<w:p>")
            if (style != null) body.append("<w:pPr><w:pStyle w:val=\"$style\"/></w:pPr>")
            text.split('\n').forEachIndexed { i, line ->
                if (i > 0) body.append("<w:r><w:br/></w:r>")
                body.append("<w:r><w:rPr>")
                if (bold) body.append("<w:b/>")
                if (mono) body.append("<w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\" w:cs=\"Consolas\"/><w:sz w:val=\"17\"/>")
                if (color != null) body.append("<w:color w:val=\"$color\"/>")
                body.append("</w:rPr><w:t xml:space=\"preserve\">").append(XmlEsc.esc(line)).append("</w:t></w:r>")
            }
            body.append("</w:p>")
        }
        fun cell(text: String, w: Int, bold: Boolean = false, mono: Boolean = false, shade: String? = null) {
            body.append("<w:tc><w:tcPr><w:tcW w:w=\"$w\" w:type=\"dxa\"/>")
            if (shade != null) body.append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"$shade\"/>")
            body.append("</w:tcPr>"); p(text, bold = bold, mono = mono); body.append("</w:tc>")
        }
        fun colorOf(lv: Level) = when (lv) { Level.OK -> "E3F2E1"; Level.WARN -> "FFF3D6"; Level.ERROR -> "FBE0E0"; Level.HIGHLIGHT -> "E3ECFA"; else -> null }
        fun group(g: RGroup, depth: Int) {
            if (g.title.isNotEmpty()) p(g.title, if (depth == 0) "Heading2" else "Heading3")
            g.note?.let { p(it, color = "666666") }
            if (g.entries.isNotEmpty()) {
                body.append("<w:tbl><w:tblPr><w:tblStyle w:val=\"TableGrid\"/><w:tblW w:w=\"9600\" w:type=\"dxa\"/><w:tblLayout w:type=\"fixed\"/></w:tblPr><w:tblGrid><w:gridCol w:w=\"3000\"/><w:gridCol w:w=\"6600\"/></w:tblGrid>")
                for (e in g.entries) {
                    body.append("<w:tr>")
                    cell(e.label + (e.key?.takeIf { it != e.label }?.let { "\n$it" } ?: ""), 3000, bold = true, shade = colorOf(e.level))
                    cell(e.value + (e.raw?.let { "\n" + l.t("l_raw_value") + ": " + it } ?: "") + e.notes.joinToString("") { "\n→ $it" }, 6600, mono = e.value.length > 40 && !e.value.contains(' '))
                    body.append("</w:tr>")
                }
                body.append("</w:tbl>"); p("")
            }
            g.groups.forEach { group(it, depth + 1) }
        }
        p(r.title, "Title")
        r.meta.forEach { (k, v) -> p("$k: $v") }
        for (s in r.sections) { p(s.title, "Heading1"); s.groups.forEach { group(it, 0) } }

        val z = ZipOutputStream(out)
        fun put(name: String, s: String) { z.putNextEntry(ZipEntry(name)); z.write(s.toByteArray(Charsets.UTF_8)); z.closeEntry() }
        put("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/><Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/></Types>""")
        put("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/></Relationships>""")
        put("docProps/core.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>${XmlEsc.esc(r.title + " – " + r.fileName)}</dc:title><dc:creator>${XmlEsc.esc(l.appName())}</dc:creator></cp:coreProperties>""")
        put("word/_rels/document.xml.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""")
        put("word/styles.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:cs="Arial"/><w:sz w:val="20"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="60"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style><w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:after="200"/></w:pPr><w:rPr><w:b/><w:sz w:val="40"/><w:color w:val="1F3864"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="360" w:after="120"/><w:outlineLvl w:val="0"/></w:pPr><w:rPr><w:b/><w:sz w:val="32"/><w:color w:val="1F3864"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:basedOn w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="240" w:after="80"/><w:outlineLvl w:val="1"/></w:pPr><w:rPr><w:b/><w:sz w:val="26"/><w:color w:val="2E5395"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading3"><w:name w:val="heading 3"/><w:basedOn w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="160" w:after="60"/><w:outlineLvl w:val="2"/></w:pPr><w:rPr><w:b/><w:sz w:val="22"/></w:rPr></w:style><w:style w:type="table" w:styleId="TableGrid"><w:name w:val="Table Grid"/><w:tblPr><w:tblBorders><w:top w:val="single" w:sz="4" w:color="BFBFBF"/><w:left w:val="single" w:sz="4" w:color="BFBFBF"/><w:bottom w:val="single" w:sz="4" w:color="BFBFBF"/><w:right w:val="single" w:sz="4" w:color="BFBFBF"/><w:insideH w:val="single" w:sz="4" w:color="BFBFBF"/><w:insideV w:val="single" w:sz="4" w:color="BFBFBF"/></w:tblBorders><w:tblCellMar><w:left w:w="80" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar></w:tblPr></w:style></w:styles>""")
        put("word/document.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$body<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134" w:header="567" w:footer="567" w:gutter="0"/></w:sectPr></w:body></w:document>""")
        z.finish(); z.flush()
    }
}

/** Samsung Notes (.sdocx) report – structured text note. */
object SdocxExport {
    fun write(r: RReport, out: OutputStream, l: L10n): SdocxBuilder.BuildInfo {
        val items = ArrayList<SdocxBuilder.Item>()
        fun t(s: String, st: SdocxBuilder.Style = SdocxBuilder.Style.NORMAL) = items.add(SdocxBuilder.Item.Text(s, st))
        t(r.title, SdocxBuilder.Style.H1)
        r.meta.forEach { (k, v) -> t("$k: $v", SdocxBuilder.Style.SMALL) }
        fun group(g: RGroup, depth: Int) {
            if (g.title.isNotEmpty()) { t(""); t(g.title, if (depth == 0) SdocxBuilder.Style.H3 else SdocxBuilder.Style.NORMAL) }
            g.note?.let { t(it, SdocxBuilder.Style.SMALL) }
            for (e in g.entries) {
                val mark = when (e.level) { Level.OK -> "✓ "; Level.WARN -> "⚠ "; Level.ERROR -> "✗ "; Level.HIGHLIGHT -> "★ "; else -> "• " }
                t(mark + e.label + (e.key?.takeIf { it != e.label }?.let { " [$it]" } ?: "") + ": " + e.value)
                e.raw?.let { t("   " + l.t("l_raw_value") + ": " + it, SdocxBuilder.Style.SMALL) }
                e.notes.forEach { n -> t("   → $n", SdocxBuilder.Style.SMALL) }
            }
            g.groups.forEach { group(it, depth + 1) }
        }
        for (s in r.sections) { t(""); t(s.title, SdocxBuilder.Style.H2); s.groups.forEach { group(it, 0) } }
        return SdocxBuilder().build(r.title + " – " + r.fileName, items, out)
    }
}
