package app.pdfinspector

import app.pdfinspector.core.export.KeyL10n
import app.pdfinspector.core.export.L10n
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Reads Android strings.xml files directly (first file wins) for JVM tests. */
class TestStrings(files: List<File>) : L10n {
    private val map = HashMap<String, String>()
    val missing = LinkedHashSet<String>()

    init {
        files.reversed().filter { it.exists() }.forEach { f ->
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
            val nodes = doc.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val n = nodes.item(i)
                val name = n.attributes.getNamedItem("name").nodeValue
                map[name] = n.textContent.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n").replace("\\@", "@").replace("\\?", "?")
            }
        }
    }

    override fun t(key: String, args: List<String>): String {
        val s = map[key] ?: run { missing.add(key); return KeyL10n.t(key, args) }
        return try { if (args.isEmpty()) s.replace("%%", "%") else String.format(s, *args.toTypedArray()) } catch (_: Exception) { s }
    }
}
