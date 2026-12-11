package app.pdfinspector.app

import android.content.Context
import android.os.Build
import app.pdfinspector.R
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Debug log: one UTF-8 TXT file per app start.
 * - Active during the first 24 hours after installation,
 * - afterwards for the configured number of minutes after each start (default 1, -1 = permanent),
 * - or manually ("activate now") until the app is closed.
 * A job that starts while the log is active is logged until it ends. Crashes are always logged.
 * Entries are written in English so logs stay comparable across UI languages.
 * Logs contain file names, steps, timings, device model and errors – never PDF contents.
 */
object DebugLog {
    private lateinit var dir: File
    private var file: File? = null
    private var processStart = System.currentTimeMillis()
    private var firstInstall = 0L
    private var minutes = 1
    @Volatile var manual = false
    /** Number of running jobs that started while the log was active. */
    @Volatile private var jobHolds = 0
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
    private val fileFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT)
    private const val KEEP_DAYS = 30
    private const val KEEP_FILES = 100

    fun init(ctx: Context, settings: Settings) {
        dir = File(ctx.filesDir, "logs").apply { mkdirs() }
        processStart = System.currentTimeMillis()
        val pi = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0) } catch (_: Exception) { null }
        firstInstall = pi?.firstInstallTime ?: processStart
        minutes = settings.logMinutes
        file = File(dir, "PDF_inspector_debug_${fileFmt.format(Date(processStart))}.txt")
        header("${ctx.getString(R.string.app_name)} – debug log\n" +
            "Version: ${pi?.versionName} (${pi?.longVersionCode})\n" +
            "Device: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
            "Start: ${fmt.format(Date(processStart))} · first installation: ${fmt.format(Date(firstInstall))}\n" +
            "UI language: ${settings.language}\n" +
            "Logging: ${reasonCode()}\n" + "-".repeat(60))
        prune()
    }

    fun setMinutes(m: Int) { minutes = m }

    private fun inFirstDay() = System.currentTimeMillis() < firstInstall + 24L * 3600_000
    private fun inStartWindow() = minutes < 0 || System.currentTimeMillis() < processStart + minutes * 60_000L

    /** Why the log is active (or "inactive"), as a stable English code for the log file itself. */
    fun reasonCode(): String = when {
        manual -> "manual"
        inFirstDay() -> "first 24 hours after installation"
        minutes < 0 -> "permanent"
        inStartWindow() -> "$minutes min after start"
        jobHolds > 0 -> "until the running job ends"
        else -> "inactive"
    }

    /** Current state for the UI (localized). */
    fun reason(ctx: Context): String = ctx.getString(when {
        manual -> R.string.ui_debug_reason_manual
        inFirstDay() -> R.string.ui_debug_reason_first_day
        minutes < 0 -> R.string.ui_debug_reason_permanent
        inStartWindow() -> R.string.ui_debug_reason_start
        jobHolds > 0 -> R.string.ui_debug_reason_job
        else -> R.string.ui_debug_reason_inactive
    }, minutes)

    fun active(): Boolean = manual || inFirstDay() || inStartWindow() || jobHolds > 0

    /** Called when a job starts: keeps logging until [jobEnded] if the log is active now. Returns whether a hold was taken. */
    @Synchronized fun jobStarted(): Boolean {
        if (!this::dir.isInitialized || !active()) return false
        jobHolds++
        return true
    }

    @Synchronized fun jobEnded(held: Boolean) { if (held && jobHolds > 0) jobHolds-- }

    @Synchronized private fun header(s: String) { try { file?.appendText(s + "\n") } catch (_: Exception) {} }

    @Synchronized fun d(msg: String) {
        if (!this::dir.isInitialized || !active()) return
        try { file?.appendText("${fmt.format(Date())} [${Thread.currentThread().name}] $msg\n") } catch (_: Exception) {}
    }

    fun e(msg: String, t: Throwable?) { d("ERROR: $msg" + (t?.let { "\n" + stack(it) } ?: "")) }

    /** Crashes are always written, regardless of the active window. */
    @Synchronized fun crash(t: Throwable) {
        try { file?.appendText("${fmt.format(Date())} CRASH [${Thread.currentThread().name}]\n${stack(t)}\n") } catch (_: Exception) {}
    }

    fun stack(t: Throwable): String = StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString()

    fun files(): List<File> = if (!this::dir.isInitialized) emptyList() else dir.listFiles { f -> f.name.endsWith(".txt") }?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun current(): File? = file

    /** Deletes all logs except the one of the current session; returns the number of deleted files. */
    fun deleteAll(): Int { var n = 0; files().filter { it != file }.forEach { if (it.delete()) n++ }; return n }

    /** Keeps at most [KEEP_FILES] logs and none older than [KEEP_DAYS] days. */
    private fun prune() {
        val limit = System.currentTimeMillis() - KEEP_DAYS * 24L * 3600_000
        files().filter { it != file }.forEachIndexed { i, f -> if (i >= KEEP_FILES - 1 || f.lastModified() < limit) f.delete() }
    }
}
