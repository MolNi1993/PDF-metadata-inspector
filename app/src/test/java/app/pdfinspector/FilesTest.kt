package app.pdfinspector

import app.pdfinspector.app.FileAccess
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FilesTest {
    @Test fun `reads Markdown lists`() {
        val list = """
            # Heading
            - Report.pdf
            * [x] Folder/Attachment.pdf
            - [ ] Skipped.pdf
            1. "Quoted name.pdf"
            - [Title](Scan%202026.pdf)
            - [Final](Report (final).pdf)
            > Quote.pdf
            just text
        """.trimIndent()
        assertEquals(listOf("Report.pdf", "Folder/Attachment.pdf", "Quoted name.pdf", "Scan%202026.pdf", "Report (final).pdf"), FileAccess.parseMarkdown(list))
        assertEquals(listOf("Scan%202026.pdf", "Scan 2026.pdf"), FileAccess.spellings("Scan%202026.pdf"))
        assertEquals(listOf("a+b.pdf"), FileAccess.spellings("a+b.pdf"))
    }

    @Test fun `shortens names that are too long`() {
        listOf("a".repeat(250), "标".repeat(80), "😀".repeat(60)).forEach { stem ->
            val name = FileAccess.outputName("$stem.pdf", "report", "docx")
            assertTrue(name.endsWith("_report.docx"))
            assertTrue(name.toByteArray().size <= 240)
            assertTrue('\uFFFD' !in String(name.toByteArray()))
        }
        assertEquals("a.b_report.txt", FileAccess.outputName("a.b.pdf", "report", "txt"))
    }
}
