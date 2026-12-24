package app.pdfinspector

import app.pdfinspector.core.edit.EditOp
import app.pdfinspector.core.edit.PdfEditor
import app.pdfinspector.core.edit.Warning
import app.pdfinspector.core.model.Report
import app.pdfinspector.core.model.SectionId
import app.pdfinspector.core.model.ValueKind
import java.io.File
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EditTest {
    private val everything = EditOp.Clean(info = true, xmp = true, c2pa = true, signatures = true, imageMeta = true, embeddedFiles = true, pieceInfo = true, newIds = true)

    private fun edit(source: File, incremental: Boolean, vararg ops: EditOp): Pair<File, List<Warning>> {
        val before = source.readBytes()
        val target = File(source.parentFile, "result.pdf")
        val r = PdfEditor.apply(source, target, ops.toList(), incremental)
        assertContentEquals(before, source.readBytes(), "The source must stay as it is")
        return target to r.warnings
    }

    private fun Report.info(key: String) = entries(SectionId.INFO).firstOrNull { it.key == "/$key" }

    @Test fun `changes fields of the document`() {
        val (f, warnings) = edit(
            Fixtures.copy("meta_full.pdf"), false,
            EditOp.InfoSet("Title", "Ünïcode – 标题"), EditOp.InfoSet("ModDate", "2026-01-02 03:04:05 +01:00", ValueKind.DATE),
            EditOp.InfoDelete("Author"), EditOp.SetLang("fr-FR"), EditOp.SetRotation("2-3", 90),
            EditOp.XmpSet("catalog", "http://purl.org/dc/elements/1.1/", "dc", "dc:source", "Example")
        )
        assertEquals(emptyList(), warnings)
        val r = Fixtures.analyze(f)
        assertEquals("Ünïcode – 标题", r.info("Title")?.value)
        assertEquals("2026-01-02 02:04:05 UTC", r.info("ModDate")?.value)
        assertEquals("v_not_present", r.info("Author")?.valueMsg?.k)
        assertEquals("fr-FR", r.value(SectionId.GENERAL, "l_lang"))
        assertTrue(r.xmp.any { "Example" in it.xml })
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(f).use { d -> assertEquals(listOf(0, 90, 90, 0), d.pages.map { it.rotation }) }
    }

    @Test fun `an appended change leaves the signature intact`() {
        val source = Fixtures.copy("signed_bb.pdf")
        val (f, _) = edit(source, true, EditOp.InfoSet("Title", "Later"))
        assertContentEquals(source.readBytes(), f.readBytes().copyOf(source.length().toInt()))
        val r = Fixtures.analyze(f)
        assertEquals("v_sig_valid", r.value(SectionId.SIGNATURES, "l_sig_crypto"))
        assertEquals("v_cover_partial", r.value(SectionId.SIGNATURES, "l_sig_changes_after"))
        assertEquals("Later", r.info("Title")?.value)
    }

    @Test fun `several appended changes keep every earlier revision`() {
        for (name in listOf("object_streams.pdf", "linearized.pdf", "meta_full.pdf", "signed_blta.pdf")) {
            var f = Fixtures.copy(name)
            // A comment that looks like an old trailer must not be mistaken for that of the change
            val end = f.readText(Charsets.ISO_8859_1).substringAfterLast("startxref")
            if (name == "object_streams.pdf") f.appendText("% trailer << /Size 3 >>\nstartxref$end")
            repeat(3) { i ->
                val before = f.readBytes()
                val target = File(f.parentFile, "$i.pdf")
                PdfEditor.apply(f, target, listOf(EditOp.InfoSet("Title", "Revision $i")), true)
                assertContentEquals(before, target.readBytes().copyOf(before.size), "$name $i")
                f = target
            }
            assertEquals("Revision 2", Fixtures.analyze(f).info("Title")?.value, name)
        }
    }

    @Test fun `cleaning removes all metadata`() {
        for (name in listOf("meta_full.pdf", "sample_photo.pdf", "c2pa_doc.pdf", "c2pa_image.pdf", "signed_blta.pdf")) {
            val r = Fixtures.analyze(edit(Fixtures.copy(name), false, everything).first)
            assertTrue(r.opened, name)
            assertEquals(emptyList(), r.xmp, name)
            assertEquals("v_no", r.value(SectionId.C2PA, "l_c2pa_present"), name)
            assertEquals("v_no", r.value(SectionId.SIGNATURES, "l_sig_present"), name)
            assertNull(r.entries(SectionId.IMAGES).firstOrNull { it.key == "Artist" }, name)
            assertEquals("v_not_present", r.info("Author")?.valueMsg?.k ?: "v_not_present", name)
        }
    }

    @Test fun `a cleaned file holds no trace of the removed values`() {
        val source = Fixtures.copy("sample_photo.pdf")
        fun File.holds(s: String) = String(readBytes(), Charsets.ISO_8859_1).contains(s)
        assertTrue(source.holds("Alex Example") || source.holds("Canon"))
        val f = edit(source, false, everything).first
        listOf("Alex Example", "Canon", "Photoshop", "jumb", "xmpmeta").forEach { assertFalse(f.holds(it), it) }
    }

    @Test fun `says when the encryption was removed`() {
        val (f, warnings) = edit(Fixtures.copy("enc_owner.pdf"), false, EditOp.InfoSet("Title", "Open"))
        assertEquals(listOf<Warning>(Warning.Decrypted), warnings)
        assertEquals("Open", Fixtures.analyze(f).info("Title")?.value)
    }

    @Test fun `understands page lists`() {
        assertEquals((1..5).toSet(), PdfEditor.pageSet("all", 5))
        assertEquals(setOf(1, 2, 3, 5), PdfEditor.pageSet("1-3, 5", 5))
        assertEquals(setOf(4, 5), PdfEditor.pageSet("4-", 5))
        assertEquals(emptySet(), PdfEditor.pageSet("9", 5))
    }
}
