package app.pdfinspector

import app.pdfinspector.core.analysis.PdfAnalyzer
import app.pdfinspector.core.crypto.Pki
import app.pdfinspector.core.crypto.TrustSource
import app.pdfinspector.core.export.L10n
import app.pdfinspector.core.model.Entry
import app.pdfinspector.core.model.FsFacts
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.model.Report
import app.pdfinspector.core.model.SectionId
import java.io.File
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory

/** Test documents from src/test/resources/fixtures (made with tools/fixtures/). */
object Fixtures {
    fun bytes(name: String) = checkNotNull(Fixtures::class.java.getResourceAsStream("/fixtures/$name")) { name }.use { it.readBytes() }

    fun folder(): File = Files.createTempDirectory("pdf inspector test ").toFile()
    fun copy(name: String, target: File = File(folder(), name)): File = target.apply { writeBytes(bytes(name)) }

    /** The test certification authority counts as a root certificate of the device. */
    private val trust = TrustSource { kind -> if (kind == "system") Pki.pemCerts(String(bytes("root.crt"))) else emptyList() }

    fun analyze(f: File): Report =
        PdfAnalyzer.analyze(f, FsFacts(f.name, f.toURI().toString(), path = f.path, size = f.length()), trust, "Test")
}

fun Report.entries(section: SectionId): List<Entry> {
    fun walk(g: Group): List<Entry> = g.entries + g.groups.flatMap(::walk)
    return sections.firstOrNull { it.id == section }?.groups.orEmpty().flatMap(::walk)
}

/** Value or text key of the first entry with this label in a section. */
fun Report.value(section: SectionId, label: String): String? =
    entries(section).firstOrNull { it.label?.k == label || it.rawLabel == label }?.let { it.value ?: it.valueMsg?.k }

/** Reads a strings.xml directly, for tests without Android. */
class TestStrings(folder: String) : L10n {
    val map: Map<String, String> = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings.xml"))
        .getElementsByTagName("string").let { nodes ->
            (0 until nodes.length).associate { i ->
                nodes.item(i).attributes.getNamedItem("name").nodeValue to
                    nodes.item(i).textContent.replace("\\n", "\n").replace(Regex("\\\\(.)"), "$1")
            }
        }

    override fun t(key: String, args: List<String>): String =
        map.getValue(key).let { if (args.isEmpty()) it else String.format(it, *args.toTypedArray()) }

    companion object {
        val FOLDERS = listOf("", "-de", "-zh-rCN", "-hi", "-es", "-fr", "-ar", "-bn", "-pt", "-ru", "-ur").map { "values$it" }
    }
}
