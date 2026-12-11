package app.pdfinspector.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import app.pdfinspector.app.App
import app.pdfinspector.app.DebugLog
import app.pdfinspector.app.FileAccess
import app.pdfinspector.app.InputFile
import app.pdfinspector.app.JobManager
import app.pdfinspector.app.Settings
import app.pdfinspector.R
import java.io.File
import kotlin.system.exitProcess

/** Current screen, kept for the whole process so a language change (activity re-creation) does not jump back to the start. */
object Nav {
    var screen by mutableStateOf<Screen>(Screen.Main)
}

sealed class Screen {
    data object Main : Screen()
    data class Detail(val uri: String) : Screen()
    data class XmpSource(val uri: String, val index: Int) : Screen()
    data object Prefs : Screen()
    data object Logs : Screen()
    data class LogView(val path: String) : Screen()
    data object About : Screen()
}

class MainActivity : AppCompatActivity() {
    val settings: Settings get() = (application as App).settings
    var screen: Screen
        get() = Nav.screen
        set(v) { Nav.screen = v }
    /** false until a language was picked on the first start (GitHub edition). */
    var languageChosen by mutableStateOf(true)
    var mdBaseCallback: ((Uri?) -> Unit)? = null
    var mdFileCallback: ((String?) -> Unit)? = null
    var pendingLogToSave: File? = null
    /** Shows the "no output folder" dialog. */
    var askOutput by mutableStateOf(false)

    private fun persist(uri: Uri, write: Boolean) {
        try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or (if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)) }
        catch (e: Exception) { DebugLog.d("No persistable permission for $uri: ${e.message}") }
    }

    private fun addUris(uris: List<Uri>) {
        val list = uris.map { u -> persist(u, false); InputFile(u.toString(), FileAccess.displayName(this, u) ?: u.lastPathSegment ?: "?", FileAccess.size(this, u)) }
        report(JobManager.add(list), list.size)
    }

    private fun report(added: Int, total: Int) {
        JobManager.message(getString(R.string.ui_msg_added, added) + if (added < total) " " + getString(R.string.ui_msg_duplicates, total - added) else "")
    }

    val pickOne = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) addUris(listOf(u)) }
    val pickMany = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> if (l.isNotEmpty()) addUris(l) }
    val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { t ->
        if (t != null) {
            persist(t, true)
            Thread {
                val list = FileAccess.listTree(this, t, settings.includeSubfolders)
                runOnUiThread { report(JobManager.add(list), list.size) }
            }.start()
        }
    }
    val pickOutput = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { t ->
        if (t != null) { persist(t, true); settings.outputTree = t.toString(); outputVersion++ }
    }
    val pickMdBase = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { t -> if (t != null) persist(t, true); mdBaseCallback?.invoke(t) }
    val pickMdFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        mdFileCallback?.invoke(u?.let { try { contentResolver.openInputStream(it)?.bufferedReader()?.readText() } catch (_: Exception) { null } })
    }
    val saveLog = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { u ->
        val f = pendingLogToSave
        if (u != null && f != null) try { contentResolver.openOutputStream(u)?.use { o -> f.inputStream().use { it.copyTo(o) } }; JobManager.message(getString(R.string.ui_msg_log_saved)) } catch (e: Exception) { JobManager.message(e.toString()) }
    }
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    var outputVersion by mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLog.d("MainActivity.onCreate")
        languageChosen = settings.languageChosen
        if (Build.VERSION.SDK_INT >= 33 && !settings.notificationsAsked &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            settings.notificationsAsked = true
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        handleIncoming(intent)
        setContent { InspectorTheme { Root(this) } }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIncoming(intent) }

    /** "Teilen" / "Öffnen mit" from other apps. */
    private fun handleIncoming(i: Intent?) {
        i ?: return
        val uris = ArrayList<Uri>()
        when (i.action) {
            Intent.ACTION_VIEW -> i.data?.let(uris::add)
            Intent.ACTION_SEND -> (if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM))?.let(uris::add)
            Intent.ACTION_SEND_MULTIPLE -> (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") i.getParcelableArrayListExtra(Intent.EXTRA_STREAM))?.let(uris::addAll)
        }
        if (uris.isNotEmpty()) addUris(uris)
    }

    fun requestFullAccess() {
        try { startActivity(Intent(AndroidSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
        catch (_: Exception) { startActivity(Intent(AndroidSettings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
    }

    fun exitApp() {
        DebugLog.d("Exit pressed")
        JobManager.cancel()
        try { stopService(Intent(this, app.pdfinspector.app.InspectorService::class.java)) } catch (_: Exception) {}
        finishAndRemoveTask()
        android.os.Handler(mainLooper).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()); exitProcess(0) }, 300)
    }
}

@Composable
fun Root(a: MainActivity) {
    if (!a.languageChosen) { LanguagePickerScreen(a); return }
    val s = a.screen
    BackHandler(enabled = s != Screen.Main) {
        a.screen = when (s) { is Screen.XmpSource -> Screen.Detail(s.uri); is Screen.LogView -> Screen.Logs; else -> Screen.Main }
    }
    when (s) {
        Screen.Main -> MainScreen(a)
        is Screen.Detail -> DetailScreen(a, s.uri)
        is Screen.XmpSource -> XmpSourceScreen(a, s.uri, s.index)
        Screen.Prefs -> SettingsScreen(a)
        Screen.Logs -> LogsScreen(a)
        is Screen.LogView -> LogViewScreen(a, File(s.path))
        Screen.About -> AboutScreen(a)
    }
}
