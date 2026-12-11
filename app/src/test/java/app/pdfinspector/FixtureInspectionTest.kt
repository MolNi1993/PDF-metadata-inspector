package app.pdfinspector

import app.pdfinspector.core.analysis.PdfAnalyzer
import app.pdfinspector.core.crypto.Pki
import app.pdfinspector.core.crypto.TrustSource
import app.pdfinspector.core.edit.EditOp
import app.pdfinspector.core.edit.PdfEditor
import app.pdfinspector.core.export.DocxExport
import app.pdfinspector.core.export.JsonExport
import app.pdfinspector.core.export.KeyL10n
import app.pdfinspector.core.export.L10n
import app.pdfinspector.core.export.ReportView
import app.pdfinspector.core.export.SdocxExport
import app.pdfinspector.core.export.TxtExport
import app.pdfinspector.core.export.XlsxExport
import app.pdfinspector.core.export.sdocx.SdocxValidator
import app.pdfinspector.core.model.FsFacts
import app.pdfinspector.core.model.Report
import app.pdfinspector.core.model.ValueKind
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate

/** Runs the analyser over the fixture PDFs in -Dfixtures.dir and writes all export formats to -Dout.dir. */
class FixtureInspectionTest {
    private val fixtures = File(System.getProperty("fixtures.dir") ?: "/tmp/fixtures")
    private val out = File(System.getProperty("out.dir") ?: "/tmp/inspect-out").apply { mkdirs() }

    private lateinit var l10n: L10n

    private val trust = TrustSource { kind ->
        when (kind) {
            "c2pa" -> Pki.pemCerts(File("src/main/assets/trust/C2PA-TRUST-LIST.pem").readText())
            "c2pa-tsa" -> Pki.pemCerts(File("src/main/assets/trust/C2PA-TSA-TRUST-LIST.pem").readText())
            else -> {
                val ks = KeyStore.getInstance("JKS"); File(System.getProperty("java.home"), "lib/security/cacerts").inputStream().use { ks.load(it, "changeit".toCharArray()) }
                ks.aliases().toList().mapNotNull { ks.getCertificate(it) as? X509Certificate } +
                    (File(fixtures, "pki/root.crt").takeIf { it.exists() && System.getProperty("trust.testroot") == "1" }?.let { Pki.pemCerts(it.readText()) } ?: emptyList())
            }
        }
    }

    @Before fun setUp() {
        val lang = System.getProperty("ui.lang") ?: ""
        val dir = "values-" + lang.ifEmpty { "de" }
        l10n = TestStrings(listOf(File("src/main/res/$dir/strings.xml"), File("src/main/res/values/strings.xml")))
    }

    private fun analyze(f: File): Report = PdfAnalyzer.analyze(f, FsFacts(f.name, f.toURI().toString(), f.absolutePath, "file", "application/pdf", f.length(), f.lastModified()),
        trust, "test", log = { println("LOG ${f.name}: $it") })

    private fun exportAll(r: Report, base: String) {
        val rr = ReportView.resolve(r, l10n)
        File(out, "$base.txt").outputStream().use { TxtExport.write(rr, it, l10n) }
        File(out, "$base.json").outputStream().use { JsonExport.write(r, rr, it) }
        File(out, "$base.xlsx").outputStream().use { XlsxExport.write(rr, it, l10n) }
        File(out, "$base.docx").outputStream().use { DocxExport.write(rr, it, l10n) }
        val sd = File(out, "$base.sdocx")
        sd.outputStream().buffered().use { SdocxExport.write(rr, it, l10n) }
        val v = SdocxValidator.validate(sd)
        println("SDOCX $base: ok=${v.ok} ${v.errors.take(5)}")
        assertTrue("SDOCX invalid: ${v.errors}", v.ok)
    }

    @Test fun inspectAll() {
        val files = fixtures.listFiles { f -> f.name.endsWith(".pdf") && !f.name.startsWith("_") }?.sortedBy { it.name } ?: emptyList()
        println("Fixtures: ${files.map { it.name }}")
        val reports = ArrayList<Report>()
        for (f in files) {
            val t0 = System.currentTimeMillis()
            val r = analyze(f)
            reports.add(r)
            println("== ${f.name}: opened=${r.opened} sections=${r.sections.map { it.id }} in ${System.currentTimeMillis() - t0} ms")
            exportAll(r, f.nameWithoutExtension)
        }
        File(out, "_Sammelbericht.xlsx").outputStream().use { XlsxExport.writeCollection(reports.map { ReportView.resolve(it, l10n) }, it, l10n) }
    }

    @Test fun editRoundTrip() {
        val src = File(fixtures, "meta_full.pdf")
        if (!src.exists()) return
        val edited = File(out, "edit_full.pdf")
        val res = PdfEditor.apply(src, edited, listOf(
            EditOp.InfoSet("Title", "Neuer Titel ✓"),
            EditOp.InfoSet("CreationDate", "2025-01-02 03:04:05", ValueKind.DATE),
            EditOp.InfoSet("NeuesFeld", "Wert"),
            EditOp.InfoDelete("Company"),
            EditOp.SetLang("fr-FR"),
            EditOp.SetVersion("2.0"),
            EditOp.SetRotation("1-2", 180),
            EditOp.XmpSet("catalog", "http://purl.org/dc/elements/1.1/", "dc", "dc:title[1]", "Geänderter XMP-Titel"),
            EditOp.XmpSet("catalog", "http://ns.example.test/neu/", "neu", "neu:Feld", "angelegt"),
            EditOp.XmpDelete("catalog", "http://ns.acme.example/secret/1.0/", ""),
            EditOp.XmpSyncFromInfo,
            EditOp.SetDocId("new"),
        ), incremental = false) { println("EDIT: $it") }
        println("edit result: ${res.done} warnings=${res.warnings}")
        exportAll(analyze(edited), "edit_full")

        val cleaned = File(out, "clean_all.pdf")
        val res2 = PdfEditor.apply(File(fixtures, "meta_full.pdf"), cleaned, listOf(EditOp.Clean(info = true, xmp = true, c2pa = true, signatures = true, imageMeta = true, embeddedFiles = true, pieceInfo = true, newIds = true)), false)
        println("clean result: ${res2.done} stripped=${res2.imagesStripped} bytes=${res2.bytesRemoved}")
        exportAll(analyze(cleaned), "clean_all")

        File(fixtures, "c2pa_image.pdf").takeIf { it.exists() }?.let { c ->
            val o = File(out, "clean_c2pa.pdf")
            println("clean c2pa: " + PdfEditor.apply(c, o, listOf(EditOp.Clean(c2pa = true)), false).done)
            exportAll(analyze(o), "clean_c2pa")
        }
        File(fixtures, "c2pa_doc.pdf").takeIf { it.exists() }?.let { c ->
            val o = File(out, "clean_c2pa_doc.pdf")
            println("clean c2pa doc: " + PdfEditor.apply(c, o, listOf(EditOp.Clean(c2pa = true)), false).done)
            exportAll(analyze(o), "clean_c2pa_doc")
        }
        File(fixtures, "signed_bt.pdf").takeIf { it.exists() }?.let { s ->
            val o = File(out, "incremental_signed.pdf")
            println("incremental: " + PdfEditor.apply(s, o, listOf(EditOp.InfoSet("Title", "Inkrementell geändert"), EditOp.XmpSyncFromInfo), true).done)
            exportAll(analyze(o), "incremental_signed")
        }
    }
}
