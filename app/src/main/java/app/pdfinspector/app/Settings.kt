package app.pdfinspector.app

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import app.pdfinspector.core.export.ExportFormat
import app.pdfinspector.core.util.Fmt

@Serializable
data class InputFile(
    val uri: String,
    val name: String,
    val size: Long = -1,
    /** Tree URI of the folder the file was picked from (folder/markdown selection), if any. */
    val treeUri: String? = null,
    /** Document ID of the parent folder inside [treeUri]. */
    val parentDocId: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
)

/** Persistent settings (SharedPreferences). */
class Settings(ctx: Context) {
    private val p: SharedPreferences = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    var outputTree: String?
        get() = p.getString("outputTree", null)
        set(v) = p.edit().putString("outputTree", v).apply()

    var includeSubfolders: Boolean
        get() = p.getBoolean("subfolders", false)
        set(v) = p.edit().putBoolean("subfolders", v).apply()

    var formats: Set<ExportFormat>
        get() = p.getStringSet("formats", setOf(ExportFormat.TXT.name, ExportFormat.PDF.name))!!.mapNotNull { n -> ExportFormat.entries.firstOrNull { it.name == n } }.toSet()
        set(v) = p.edit().putStringSet("formats", v.map { it.name }.toSet()).apply()

    var collection: Boolean
        get() = p.getBoolean("collection", true)
        set(v) = p.edit().putBoolean("collection", v).apply()

    /** Minutes of logging after each start (after the first 24 h); -1 = permanent. */
    var logMinutes: Int
        get() = p.getInt("logMinutes", 1)
        set(v) = p.edit().putInt("logMinutes", v).apply()

    var language: String
        get() = p.getString("language", "en")!!
        set(v) { p.edit().putString("language", v).apply(); Fmt.useLanguage(v) }

    var languageInitialized: Boolean
        get() = p.getBoolean("langInit", false)
        set(v) = p.edit().putBoolean("langInit", v).apply()

    /** false until the user picked a language on the first-start screen (GitHub edition only). */
    var languageChosen: Boolean
        get() = p.getBoolean("langChosen", true)
        set(v) = p.edit().putBoolean("langChosen", v).apply()

    var notificationsAsked: Boolean
        get() = p.getBoolean("notifAsked", false)
        set(v) = p.edit().putBoolean("notifAsked", v).apply()

    var files: List<InputFile>
        get() = try { json.decodeFromString(p.getString("files", "[]")!!) } catch (_: Exception) { emptyList() }
        set(v) = p.edit().putString("files", json.encodeToString(kotlinx.serialization.builtins.ListSerializer(InputFile.serializer()), v)).apply()
}
