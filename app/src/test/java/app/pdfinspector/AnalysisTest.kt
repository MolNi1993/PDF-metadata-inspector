package app.pdfinspector

import app.pdfinspector.core.analysis.SignatureSection
import app.pdfinspector.core.model.SectionId
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AnalysisTest {
    private fun report(name: String) = Fixtures.analyze(Fixtures.copy(name))

    @Test fun `recognises the levels of signatures`() {
        mapOf(
            "signed_bb.pdf" to "v_std_pades_b", "signed_bt.pdf" to "v_std_pades_t", "signed_blt.pdf" to "v_std_pades_lt",
            "signed_blta.pdf" to "v_std_pades_lta", "signed_pkcs7.pdf" to "v_std_pkcs7",
        ).forEach { (file, level) ->
            val r = report(file)
            assertEquals("v_sig_valid", r.value(SectionId.SIGNATURES, "l_sig_crypto"), file)
            assertEquals(level, r.value(SectionId.SIGNATURES, "l_sig_standard"), file)
            assertEquals("v_trusted_list", r.value(SectionId.SIGNATURES, "l_trust"), file)
        }
    }

    @Test fun `notices changes after signing`() {
        assertEquals("v_cover_full", report("signed_bb.pdf").value(SectionId.SIGNATURES, "l_sig_changes_after"))
        assertEquals("v_cover_partial", report("signed_modified.pdf").value(SectionId.SIGNATURES, "l_sig_changes_after"))
        assertEquals(2, report("signed_two.pdf").entries(SectionId.SIGNATURES).count { it.label?.k == "l_sig_crypto" && it.valueMsg?.k == "v_sig_valid" })
    }

    @Test fun `notices damaged signed content`() {
        val f = Fixtures.copy("signed_bb.pdf")
        val b = f.readBytes()
        val i = String(b, Charsets.ISO_8859_1).indexOf("/MediaBox")
        assertTrue(i > 0)
        b[i + 1] = 'm'.code.toByte()
        f.writeBytes(b)
        assertFalse(Fixtures.analyze(f).value(SectionId.SIGNATURES, "l_sig_crypto") == "v_sig_valid")
    }

    @Test fun `finds the end of signature data without a stated length`() {
        // 30 80 … 00 00: an object of indefinite length (BER), as some programs write it, followed by padding
        val ber = byteArrayOf(0x30, 0x80.toByte(), 0x02, 0x01, 0x05, 0x30, 0x80.toByte(), 0x05, 0x00, 0x00, 0x00, 0x00, 0x00)
        assertEquals(ber.size, SignatureSection.derLength(ber + ByteArray(50)))
        val der = byteArrayOf(0x30, 0x03, 0x02, 0x01, 0x05)
        assertEquals(der.size, SignatureSection.derLength(der + ByteArray(50)))
    }

    @Test fun `reads Content Credentials`() {
        val doc = report("c2pa_doc.pdf")
        assertEquals("v_sig_valid", doc.value(SectionId.C2PA, "l_c2pa_sig_status"))
        assertEquals("v_c2pa_hash_match", doc.value(SectionId.C2PA, "l_c2pa_binding"))
        assertEquals("v_yes", report("c2pa_image.pdf").value(SectionId.C2PA, "l_c2pa_present"))
        assertEquals("v_no", report("meta_full.pdf").value(SectionId.C2PA, "l_c2pa_present"))
    }

    @Test fun `opens files with an owner password and explains an open password`() {
        assertTrue(report("enc_owner.pdf").opened)
        val locked = report("enc_user.pdf")
        assertFalse(locked.opened)
        assertEquals("m_password", locked.openError?.k)
    }

    @Test fun `every document gives a report without errors`() {
        listOf("linearized.pdf", "noinfo.pdf", "ocr.pdf", "meta_full.pdf", "sample_photo.pdf", "sample_report.pdf").forEach { name ->
            val r = report(name)
            assertTrue(r.opened, name)
            assertFalse(r.sections.any { it.id == SectionId.PROBLEMS }, name)
            assertTrue(r.sections.size >= 7, name)
        }
        assertEquals("v_ocr_likely", report("ocr.pdf").value(SectionId.GENERAL, "l_ocr"))
    }
}
