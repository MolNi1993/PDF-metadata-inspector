package app.pdfinspector.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import app.pdfinspector.BuildConfig
import app.pdfinspector.R
import app.pdfinspector.core.analysis.Cancelled
import app.pdfinspector.core.analysis.PdfAnalyzer
import app.pdfinspector.core.edit.EditOp
import app.pdfinspector.core.edit.PdfEditor
import app.pdfinspector.core.export.DocxExport
import app.pdfinspector.core.export.ExportFormat
import app.pdfinspector.core.export.JsonExport
import app.pdfinspector.core.export.L10n
import app.pdfinspector.core.export.RReport
import app.pdfinspector.core.export.ReportView
import app.pdfinspector.core.export.SdocxExport
import app.pdfinspector.core.export.TxtExport
import app.pdfinspector.core.export.XlsxExport
import app.pdfinspector.core.export.sdocx.SdocxValidator
import app.pdfinspector.core.model.Msg
import app.pdfinspector.core.model.Report
import java.io.File
import java.security.MessageDigest

enum class FileState { PENDING, RUNNING, DONE, ERROR }

data class FileStatus(val state: FileState, val message: String? = null)

data class Progress(
    val running: Boolean = false,
    val kind: String = "",
    val fraction: Float = 0f,
    val startedAt: Long = 0,
    val etaMs: Long? = null,
    val file: String? = null,
    val stage: String? = null,
    val index: Int = 0,
    val count: Int = 0,
)

sealed class Job {
    data class Analyze(val uris: List<String>, val formats: Set<ExportFormat>, val collection: Boolean) : Job()
    data class Clean(val uris: List<String>, val op: EditOp.Clean) : Job()
    data class Edit(val uri: String, val ops: List<EditOp>, val incremental: Boolean) : Job()
    data class Extract(val uri: String) : Job()
    data class Export(val uris: List<String>, val formats: Set<ExportFormat>) : Job()
}

object JobManager {
    lateinit var app: Context
    lateinit var settings: Settings
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    private val _files = MutableStateFlow<List<InputFile>>(emptyList())
    val files = _files.asStateFlow()
    private val _reports = MutableStateFlow<Map<String, Report>>(emptyMap())
    val reports = _reports.asStateFlow()
    private val _status = MutableStateFlow<Map<String, FileStatus>>(emptyMap())
    val status = _status.asStateFlow()
    private val _progress = MutableStateFlow(Progress())
    val progress = _progress.asStateFlow()
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val events = _events.asSharedFlow()
    /** Pending (unsaved) edit operations per file URI. */
    val pendingEdits = MutableStateFlow<Map<String, List<EditOp>>>(emptyMap())

    @Volatile private var cancel = false
    /** Set when Android ends the foreground service at its time limit (about 6 h). */
    @Volatile private var timeLimit = false
    @Volatile var pending: Job? = null
        private set

    fun init(ctx: Context, s: Settings) {
        app = ctx.applicationContext; settings = s
        _files.value = s.files
        val map = HashMap<String, Report>()
        for (f in _files.value) loadReport(f.uri)?.let { map[f.uri] = it }
        _reports.value = map
        _status.value = _files.value.associate { it.uri to FileStatus(if (map.containsKey(it.uri)) FileState.DONE else FileState.PENDING) }
    }

    fun l10n(): L10n = AndroidL10n(Localized.context(app, settings.language))
    private fun t(key: String, vararg a: Any?) = l10n().t(Msg(key, *a))
    fun message(s: String) { _events.tryEmit(s) }

    // ------------------------------------------------------------------ file list (adding never replaces)

    fun add(list: List<InputFile>): Int {
        val cur = _files.value.toMutableList()
        val known = cur.map { it.uri }.toHashSet()
        var added = 0
        for (f in list) if (known.add(f.uri)) { cur.add(f); added++ }
        _files.value = cur; settings.files = cur
        _status.value = _status.value + list.filter { !_status.value.containsKey(it.uri) }.associate { it.uri to FileStatus(FileState.PENDING) }
        DebugLog.d("Files added: $added (total ${cur.size})")
        return added
    }

    fun remove(uri: String) {
        _files.value = _files.value.filter { it.uri != uri }; settings.files = _files.value
        _reports.value = _reports.value - uri; _status.value = _status.value - uri
        pendingEdits.value = pendingEdits.value - uri
        reportFile(uri).delete()
    }

    fun reset() {
        cancel = true
        _files.value = emptyList(); settings.files = emptyList()
        _reports.value = emptyMap(); _status.value = emptyMap(); pendingEdits.value = emptyMap()
        File(app.filesDir, "reports").deleteRecursively()
        File(app.cacheDir, "work").deleteRecursively()
        DebugLog.d("Reset: file list, results and pending edits cleared")
    }

    // ------------------------------------------------------------------ reports on disk

    private fun reportFile(uri: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(uri.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(app.filesDir, "reports").apply { mkdirs() }, "$h.json")
    }

    private fun loadReport(uri: String): Report? = try {
        reportFile(uri).takeIf { it.exists() }?.readText()?.let { json.decodeFromString(Report.serializer(), it) }?.takeIf { it.formatVersion == PdfAnalyzer.FORMAT }
    } catch (e: Exception) { DebugLog.e("loadReport", e); null }

    private fun saveReport(uri: String, r: Report) {
        try { reportFile(uri).writeText(json.encodeToString(Report.serializer(), r)) } catch (e: Exception) { DebugLog.e("saveReport", e) }
    }

    // ------------------------------------------------------------------ jobs

    fun isRunning() = _progress.value.running || pending != null

    fun start(job: Job): Boolean {
        if (isRunning()) return false
        pending = job
        cancel = false
        timeLimit = false
        _progress.value = Progress(running = true, kind = job.javaClass.simpleName, startedAt = System.currentTimeMillis())
        try {
            app.startService(Intent(app, InspectorService::class.java))
        } catch (e: Exception) {
            DebugLog.e("startService", e)
            pending = null; _progress.value = Progress()
            message(t("ui_msg_service_failed", e.message ?: e.toString()))
            return false
        }
        return true
    }

    fun cancel() { cancel = true; DebugLog.d("Cancel requested") }

    /** Android stopped the foreground service at its time limit: end the job and say why. */
    fun stopForTimeLimit() { timeLimit = true; cancel = true; DebugLog.d("Foreground service time limit reached – stopping the job") }
    fun cancelled() = cancel

    private fun setStatus(uri: String, s: FileStatus) { _status.value = _status.value + (uri to s) }

    /** Called by the service on a background thread. */
    fun runPending() {
        val job = pending ?: return
        pending = null
        val t0 = System.currentTimeMillis()
        val logHeld = DebugLog.jobStarted()
        DebugLog.d("Job started: $job")
        try {
            when (job) {
                is Job.Analyze -> analyze(job)
                is Job.Clean -> clean(job)
                is Job.Edit -> edit(job)
                is Job.Extract -> extract(job)
                is Job.Export -> export(job)
            }
            if (cancel) message(cancelText()) else message(t("ui_msg_done", (System.currentTimeMillis() - t0) / 1000))
        } catch (c: Cancelled) {
            message(cancelText())
        } catch (e: Throwable) {
            DebugLog.e("Job failed", e)
            message(t("ui_msg_failed", e.message ?: e.toString()))
        } finally {
            DebugLog.d("Job finished after ${System.currentTimeMillis() - t0} ms" + if (cancel) (if (timeLimit) " (time limit)" else " (cancelled)") else "")
            DebugLog.jobEnded(logHeld)
            _progress.value = Progress()
            File(app.cacheDir, "work").listFiles()?.forEach { it.delete() }
        }
    }

    private fun cancelText() = if (timeLimit) t("ui_msg_time_limit") else t("ui_msg_cancelled")

    /** Program name and version written into every report. */
    private fun programName() = app.getString(R.string.app_name) + " " + BuildConfig.VERSION_NAME

    private fun progressTick(i: Int, n: Int, bytesDone: Long, bytesTotal: Long, file: String?, stage: String?) {
        val f = if (bytesTotal > 0) (bytesDone.toDouble() / bytesTotal).toFloat() else if (n > 0) i.toFloat() / n else 0f
        val p = _progress.value
        val elapsed = System.currentTimeMillis() - p.startedAt
        val eta = if (f > 0.01f) ((elapsed / f) * (1 - f)).toLong() else null
        _progress.value = p.copy(fraction = f.coerceIn(0f, 1f), etaMs = eta, file = file, stage = stage, index = i, count = n)
    }

    private fun fileOf(uri: String) = _files.value.firstOrNull { it.uri == uri } ?: InputFile(uri, FileAccess.displayName(app, Uri.parse(uri)) ?: "?")

    private fun weights(list: List<InputFile>) = list.map { maxOf(it.size, 64 * 1024L) }

    private fun analyzeOne(f: InputFile, base: Long, w: Long, total: Long, i: Int, n: Int): Report {
        setStatus(f.uri, FileStatus(FileState.RUNNING))
        progressTick(i, n, base, total, f.name, "copy")
        val (local, temp) = FileAccess.localFile(app, f) { done -> progressTick(i, n, base + (w * 0.05 * done / maxOf(1L, f.size)).toLong(), total, f.name, "copy") }
        try {
            val facts = FileAccess.facts(app, f)
            val r = PdfAnalyzer.analyze(local, facts, AndroidTrust(app), programName(),
                log = { DebugLog.d("[${f.name}] $it") },
                progress = { frac, stage -> progressTick(i, n, base + (w * (0.05 + 0.85 * frac)).toLong(), total, f.name, stage) },
                cancelled = { cancel })
            _reports.value = _reports.value + (f.uri to r)
            saveReport(f.uri, r)
            setStatus(f.uri, FileStatus(if (r.opened) FileState.DONE else FileState.ERROR, r.openError?.let { l10n().t(it) }))
            DebugLog.d("Analysis ${f.name}: ${r.durationMs} ms, ${r.sections.size} sections")
            return r
        } finally { if (temp) local.delete() }
    }

    private fun analyze(job: Job.Analyze) {
        val list = job.uris.map { fileOf(it) }
        val ws = weights(list); val total = ws.sum()
        var base = 0L
        val resolved = ArrayList<Pair<InputFile, Report>>()
        val written = ArrayList<String>()
        for ((i, f) in list.withIndex()) {
            if (cancel) break
            try {
                val r = analyzeOne(f, base, ws[i], total, i, list.size)
                resolved.add(f to r)
                if (job.formats.isNotEmpty()) {
                    progressTick(i, list.size, base + (ws[i] * 0.92).toLong(), total, f.name, "export")
                    written += exportReport(f, r, job.formats)
                }
            } catch (c: Cancelled) { setStatus(f.uri, FileStatus(FileState.PENDING)); throw c
            } catch (e: Throwable) {
                DebugLog.e("Analysis ${f.name}", e)
                setStatus(f.uri, FileStatus(FileState.ERROR, e.message ?: e.toString()))
            }
            base += ws[i]
            progressTick(i + 1, list.size, base, total, f.name, "done")
        }
        if (job.collection && resolved.size > 1 && job.formats.isNotEmpty()) {
            val l = l10n()
            FileAccess.target(app, settings, resolved.first().first)?.let { tgt ->
                try {
                    val w = FileAccess.write(app, tgt, "PDF_inspector_" + t("suffix_collection") + "_" + java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.ROOT).format(java.util.Date()) + ".xlsx", ExportFormat.XLSX.mime) {
                        XlsxExport.writeCollection(resolved.map { ReportView.resolve(it.second, l) }, it, l)
                    }
                    written += w.name
                } catch (e: Exception) { DebugLog.e("Collection report", e) }
            }
        }
        if (written.isNotEmpty()) message(t("ui_msg_written", written.size))
    }

    /** Writes the chosen export formats for one report; returns written file names. */
    fun exportReport(f: InputFile, r: Report, formats: Set<ExportFormat>): List<String> {
        val tgt = FileAccess.target(app, settings, f) ?: run {
            setStatus(f.uri, FileStatus(FileState.ERROR, t("ui_msg_no_output")))
            return emptyList()
        }
        val l = l10n()
        val rr: RReport = ReportView.resolve(r, l)
        val base = f.name.substringBeforeLast('.') + "_" + t("suffix_report")
        val out = ArrayList<String>()
        val rtl = settings.language in setOf("ar", "ur")
        for (fmt in formats.sortedBy { it.ordinal }) {
            try {
                if (fmt == ExportFormat.XMP) {
                    r.xmp.forEach { p ->
                        val nm = f.name.substringBeforeLast('.') + "_XMP" + (if (p.where.k == "v_where_document") "" else "_${p.index + 1}") + ".xml"
                        out += FileAccess.write(app, tgt, nm, fmt.mime) { it.write(p.xml.toByteArray(Charsets.UTF_8)) }.name
                    }
                    continue
                }
                val w = FileAccess.write(app, tgt, "$base.${fmt.ext}", fmt.mime) { os ->
                    when (fmt) {
                        ExportFormat.TXT -> TxtExport.write(rr, os, l)
                        ExportFormat.PDF -> PdfReportWriter.write(rr, os, l, rtl)
                        ExportFormat.SDOCX -> SdocxExport.write(rr, os, l)
                        ExportFormat.DOCX -> DocxExport.write(rr, os, l)
                        ExportFormat.XLSX -> XlsxExport.write(rr, os, l)
                        ExportFormat.JSON -> JsonExport.write(r, rr, os)
                        ExportFormat.XMP -> {}
                    }
                }
                if (fmt == ExportFormat.SDOCX && w.file != null) {
                    val v = SdocxValidator.validate(w.file)
                    if (!v.ok) DebugLog.d("SDOCX check: ${v.errors}")
                }
                out += w.name
                DebugLog.d("Export ${fmt.name}: ${w.name}")
            } catch (e: Throwable) { DebugLog.e("Export ${fmt.name} ${f.name}", e); message(t("ui_msg_export_failed", fmt.ext, e.message ?: e.toString())) }
        }
        return out
    }

    private fun inputFromWritten(w: Written, tgt: OutputTarget): InputFile = when (tgt) {
        is OutputTarget.Dir -> InputFile(w.uri.toString(), w.name, w.file?.length() ?: -1)
        is OutputTarget.Tree -> InputFile(w.uri.toString(), w.name, FileAccess.size(app, w.uri), tgt.treeUri.toString(), tgt.parentDocId)
    }

    private fun applyAndAnalyze(f: InputFile, ops: List<EditOp>, incremental: Boolean, suffixKey: String, i: Int, n: Int, base: Long, w: Long, total: Long): InputFile? {
        val tgt = FileAccess.target(app, settings, f) ?: run { setStatus(f.uri, FileStatus(FileState.ERROR, t("ui_msg_no_output"))); return null }
        progressTick(i, n, base, total, f.name, "edit")
        val (local, temp) = FileAccess.localFile(app, f)
        val outTmp = File(File(app.cacheDir, "work").apply { mkdirs() }, "out_${System.nanoTime()}.pdf")
        try {
            val res = PdfEditor.apply(local, outTmp, ops, incremental) { DebugLog.d("[edit ${f.name}] $it") }
            DebugLog.d("Edit ${f.name}: ${res.done} warnings=${res.warnings}")
            res.warnings.forEach { message(f.name + ": " + it) }
            progressTick(i, n, base + w / 2, total, f.name, "write")
            val written = FileAccess.write(app, tgt, f.name.substringBeforeLast('.') + "_" + t(suffixKey) + ".pdf", "application/pdf") { os -> outTmp.inputStream().use { it.copyTo(os, 1 shl 16) } }
            val nf = inputFromWritten(written, tgt)
            add(listOf(nf))
            message(t("ui_msg_saved_as", written.name))
            analyzeOne(nf, base + w / 2, w / 2, total, i, n)
            return nf
        } finally { outTmp.delete(); if (temp) local.delete() }
    }

    private fun clean(job: Job.Clean) {
        val list = job.uris.map { fileOf(it) }
        val ws = weights(list); val total = ws.sum(); var base = 0L
        for ((i, f) in list.withIndex()) {
            if (cancel) break
            try { applyAndAnalyze(f, listOf(job.op), false, "suffix_cleaned", i, list.size, base, ws[i], total) } catch (c: Cancelled) { throw c } catch (e: Throwable) {
                DebugLog.e("Clean ${f.name}", e); setStatus(f.uri, FileStatus(FileState.ERROR, e.message ?: e.toString()))
            }
            base += ws[i]
        }
    }

    private fun edit(job: Job.Edit) {
        val f = fileOf(job.uri)
        val nf = applyAndAnalyze(f, job.ops, job.incremental, "suffix_edited", 0, 1, 0, maxOf(f.size, 1), maxOf(f.size, 1))
        if (nf != null) pendingEdits.value = pendingEdits.value - job.uri
    }

    private fun extract(job: Job.Extract) {
        val f = fileOf(job.uri)
        val tgt = FileAccess.target(app, settings, f) ?: run { message(t("ui_msg_no_output")); return }
        val (local, temp) = FileAccess.localFile(app, f)
        try {
            val sub = FileAccess.subfolder(app, tgt, f.name.substringBeforeLast('.') + "_" + t("suffix_images"))
            val n = ImageExtractor.extract(app, local, sub, f.name.substringBeforeLast('.'), { DebugLog.d(it) }) { i, c -> progressTick(i, c, 0, 0, f.name, "images"); if (cancel) throw Cancelled() }
            message(t("ui_msg_images_extracted", n, FileAccess.describe(app, sub)))
        } finally { if (temp) local.delete() }
    }

    private fun export(job: Job.Export) {
        var n = 0
        job.uris.forEachIndexed { i, u ->
            val f = fileOf(u); val r = _reports.value[u] ?: return@forEachIndexed
            progressTick(i, job.uris.size, 0, 0, f.name, "export")
            n += exportReport(f, r, job.formats).size
        }
        message(t("ui_msg_written", n))
    }

    fun outputDescription(): String? = settings.outputTree?.let { t ->
        val tree = Uri.parse(t)
        FileAccess.realPath(app, DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)).toString()) ?: t
    }
}
