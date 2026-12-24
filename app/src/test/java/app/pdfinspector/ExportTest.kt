package app.pdfinspector

import app.pdfinspector.core.export.DocxExport
import app.pdfinspector.core.export.JsonExport
import app.pdfinspector.core.export.ReportView
import app.pdfinspector.core.export.SdocxExport
import app.pdfinspector.core.export.TxtExport
import app.pdfinspector.core.export.XlsxExport
import app.pdfinspector.core.export.sdocx.SdocxValidator
import app.pdfinspector.core.model.Entry
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.util.Fmt
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExportTest {
    private val report by lazy { Fixtures.analyze(Fixtures.copy("sample_contract.pdf")) }

    private fun bytes(write: (OutputStream) -> Unit) = ByteArrayOutputStream().also(write).toByteArray()

    /** All XML parts must be well-formed. Returns the names of all parts. */
    private fun checkXml(zip: ByteArray): List<String> {
        val names = ArrayList<String>()
        ZipInputStream(ByteArrayInputStream(zip)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                names += e.name
                val data = z.readBytes()
                if (e.name.endsWith(".xml") || e.name.endsWith(".rels")) DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(data))
            }
        }
        return names
    }

    @Test fun `writes all formats in all languages`() {
        for (code in TestStrings.FOLDERS) {
            val l = TestStrings(code)
            val r = ReportView.resolve(report, l)
            val txt = String(bytes { TxtExport.write(r, it, l) }, Charsets.UTF_8)
            assertTrue("Alex Example" in txt && r.title in txt, code)
            assertTrue("word/document.xml" in checkXml(bytes { DocxExport.write(r, it, l) }), code)
            assertTrue("xl/workbook.xml" in checkXml(bytes { XlsxExport.write(r, it, l) }), code)
            checkXml(bytes { XlsxExport.writeCollection(listOf(r, r), it, l) })
            Json.parseToJsonElement(String(bytes { JsonExport.write(report, r, it) }, Charsets.UTF_8))
            val sdocx = File.createTempFile("report", ".sdocx").apply { deleteOnExit(); writeBytes(bytes { SdocxExport.write(r, it, l) }) }
            SdocxValidator.validate(sdocx).let { assertTrue(it.ok, "$code ${it.errors}") }
        }
    }

    @Test fun `control characters in metadata break no format`() {
        val odd = "a\u0000b\u0001c\uFFFEd\uD800e & <f> \"g\" ]]>\u000B\n\tz"
        val r = report.copy(sections = listOf(report.sections[0].copy(groups = listOf(Group(rawTitle = odd, entries = listOf(Entry(rawLabel = odd, key = odd, value = odd, raw = odd)))))))
        val l = TestStrings("values")
        val v = ReportView.resolve(r, l)
        checkXml(bytes { DocxExport.write(v, it, l) })
        checkXml(bytes { XlsxExport.write(v, it, l) })
        Json.parseToJsonElement(String(bytes { JsonExport.write(r, v, it) }, Charsets.UTF_8))
        val sdocx = File.createTempFile("odd", ".sdocx").apply { deleteOnExit(); writeBytes(bytes { SdocxExport.write(v, it, l) }) }
        SdocxValidator.validate(sdocx).let { assertTrue(it.ok, "${it.errors}") }
    }

    @Test fun `all languages have the same texts`() {
        fun places(s: String) = Regex("%\\d\\$[sd]").findAll(s).map { it.value }.toSortedSet()
        val en = TestStrings("values").map
        for (folder in TestStrings.FOLDERS) {
            val m = TestStrings(folder).map
            assertEquals(en.keys, m.keys, folder)
            en.forEach { (k, v) -> assertEquals(places(v), places(m.getValue(k)), "$folder $k") }
        }
    }

    @Test fun `numbers follow the language of the app`() {
        try {
            Fmt.useLanguage("de"); assertEquals("1.234.567,50", Fmt.dec(1234567.5, 2))
            Fmt.useLanguage("zh-CN"); assertEquals("1,234,567.50", Fmt.dec(1234567.5, 2))
            Fmt.useLanguage("fr"); assertEquals("1\u202F234", Fmt.group3(1234))
        } finally { Fmt.useLanguage("en") }
    }
}
