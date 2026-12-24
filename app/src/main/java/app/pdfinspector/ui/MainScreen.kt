package app.pdfinspector.ui

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Toc
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pdfinspector.R
import app.pdfinspector.app.DebugLog
import app.pdfinspector.app.FileAccess
import app.pdfinspector.app.FileState
import app.pdfinspector.app.InputFile
import app.pdfinspector.app.InspectorService
import app.pdfinspector.app.Job
import app.pdfinspector.app.JobManager
import app.pdfinspector.app.Progress
import app.pdfinspector.core.edit.EditOp
import app.pdfinspector.core.export.ExportFormat
import app.pdfinspector.core.util.Fmt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MainScreen(a: MainActivity) {
    val files by JobManager.files.collectAsState()
    val status by JobManager.status.collectAsState()
    val progress by JobManager.progress.collectAsState()
    val reports by JobManager.reports.collectAsState()
    val snack = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf(false) }
    var showMd by remember { mutableStateOf(false) }
    var showClean by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf(false) }
    var debugNow by remember { mutableStateOf(DebugLog.manual) }
    var formats by remember { mutableStateOf(a.settings.formats) }
    var collection by remember { mutableStateOf(a.settings.collection) }
    @Suppress("UNUSED_VARIABLE") val ov = a.outputVersion
    LaunchedEffect(Unit) { JobManager.events.collect { snack.showSnackbar(it) } }

    fun ensureOutput(list: List<InputFile>, needsOutput: Boolean): Boolean {
        if (!needsOutput) return true
        val missing = list.any { FileAccess.target(a, a.settings, it) == null }
        if (missing) a.askOutput = true
        return !missing
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name), fontWeight = FontWeight.SemiBold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.primary, titleContentColor = MaterialTheme.colorScheme.onPrimary, actionIconContentColor = MaterialTheme.colorScheme.onPrimary),
                actions = {
                    IconButton(onClick = { a.screen = Screen.Prefs }) { Icon(Icons.Default.Settings, stringResource(R.string.ui_settings)) }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, null) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.ui_settings)) }, onClick = { menu = false; a.screen = Screen.Prefs })
                            DropdownMenuItem(text = { Text(stringResource(R.string.ui_logs)) }, onClick = { menu = false; a.screen = Screen.Logs })
                            DropdownMenuItem(
                                text = { Text(stringResource(if (debugNow) R.string.ui_debug_menu_off else R.string.ui_debug_menu_on)) },
                                leadingIcon = { Checkbox(debugNow, null) },
                                onClick = {
                                    menu = false; debugNow = !debugNow; DebugLog.manual = debugNow
                                    DebugLog.d("Manual logging: $debugNow")
                                    JobManager.message(a.getString(if (debugNow) R.string.ui_debug_now_on else R.string.ui_debug_now_off))
                                })
                            DropdownMenuItem(text = { Text(stringResource(R.string.ui_about)) }, onClick = { menu = false; a.screen = Screen.About })
                        }
                    }
                })
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // ---------------- input
            Card(colors = CardDefaults.cardColors()) {
                Column(Modifier.padding(12.dp)) {
                    Text(stringResource(R.string.ui_input), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalButton(onClick = { a.pickOne.launch(arrayOf("application/pdf")) }) { Icon(Icons.Default.InsertDriveFile, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_pick_single)) }
                        FilledTonalButton(onClick = { a.pickMany.launch(arrayOf("application/pdf")) }) { Icon(Icons.Default.LibraryAdd, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_pick_multi)) }
                        FilledTonalButton(onClick = { a.pickFolder.launch(null) }) { Icon(Icons.Default.FolderOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_pick_folder)) }
                        FilledTonalButton(onClick = { showMd = true }) { Icon(Icons.Default.Toc, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_pick_markdown)) }
                    }
                    Text(stringResource(R.string.ui_add_hint), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.ui_file_count, files.size), style = MaterialTheme.typography.labelLarge)
                    if (files.isNotEmpty()) {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                            items(files, key = { it.uri }) { f ->
                                val st = status[f.uri]
                                Row(Modifier.fillMaxWidth().clickable(enabled = reports.containsKey(f.uri)) { a.screen = Screen.Detail(f.uri) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val (icon, col) = when (st?.state) {
                                        FileState.DONE -> Icons.Default.CheckCircle to MaterialTheme.colorScheme.secondary
                                        FileState.ERROR -> Icons.Default.Error to MaterialTheme.colorScheme.tertiary
                                        FileState.RUNNING -> Icons.Default.HourglassTop to MaterialTheme.colorScheme.primary
                                        else -> Icons.Default.Description to MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                    Icon(icon, null, tint = col, modifier = Modifier.size(22.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(iso(f.name), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                        val sub = listOfNotNull(if (f.size >= 0) iso(Fmt.dec(f.size / 1048576.0, 2) + " MB") else null,
                                            st?.message, if (st?.state == FileState.DONE) stringResource(R.string.ui_tap_details) else null).joinToString(" · ")
                                        if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                                    }
                                    IconButton(onClick = { JobManager.remove(f.uri) }, enabled = !progress.running) { Icon(Icons.Default.Close, stringResource(R.string.ui_remove)) }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }

            // ---------------- output
            Card {
                Column(Modifier.padding(12.dp)) {
                    Text(stringResource(R.string.ui_output), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Folder, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(JobManager.outputDescription()?.let { iso(it) } ?: stringResource(R.string.ui_output_input_folder), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    }
                    Row {
                        TextButton(onClick = { a.pickOutput.launch(null) }) { Text(stringResource(R.string.ui_output_choose)) }
                        if (a.settings.outputTree != null) TextButton(onClick = { a.settings.outputTree = null; a.outputVersion++ }) { Text(stringResource(R.string.ui_output_reset)) }
                    }
                    Text(stringResource(R.string.ui_formats), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ExportFormat.entries.forEach { fmt ->
                            FilterChip(selected = fmt in formats, onClick = {
                                formats = if (fmt in formats) formats - fmt else formats + fmt; a.settings.formats = formats
                            }, label = { Text(formatName(fmt)) })
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(collection, { collection = it; a.settings.collection = it })
                        Text(stringResource(R.string.ui_collection), style = MaterialTheme.typography.bodySmall)
                    }
                    if (formats.isEmpty()) Text(stringResource(R.string.ui_formats_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // ---------------- actions
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (ensureOutput(files, formats.isNotEmpty()))
                        if (!JobManager.start(Job.Analyze(files.map { it.uri }, formats, collection))) JobManager.message(a.getString(R.string.ui_msg_busy))
                }, enabled = files.isNotEmpty() && !progress.running, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_analyze))
                }
                OutlinedButton(onClick = { showClean = true }, enabled = files.isNotEmpty() && !progress.running, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.CleaningServices, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_clean))
                }
            }

            // ---------------- progress
            if (progress.running) ProgressCard(progress)

            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { confirmReset = true }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.RestartAlt, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_reset)) }
                OutlinedButton(onClick = { if (progress.running) confirmExit = true else a.exitApp() }, modifier = Modifier.weight(1f)) { Icon(Icons.AutoMirrored.Filled.ExitToApp, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_exit)) }
            }
        }
    }

    if (showMd) MarkdownDialog(a) { showMd = false }
    if (showClean) CleanDialog(a, files.size, onDismiss = { showClean = false }) { op ->
        showClean = false
        if (ensureOutput(files, true)) JobManager.start(Job.Clean(files.map { it.uri }, op))
    }
    if (confirmReset) AlertDialog(onDismissRequest = { confirmReset = false }, title = { Text(stringResource(R.string.ui_reset)) }, text = { Text(stringResource(R.string.ui_reset_confirm)) },
        confirmButton = { TextButton(onClick = { confirmReset = false; JobManager.reset() }) { Text(stringResource(R.string.ui_yes)) } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.ui_cancel)) } })
    if (confirmExit) AlertDialog(onDismissRequest = { confirmExit = false }, title = { Text(stringResource(R.string.ui_exit)) }, text = { Text(stringResource(R.string.ui_exit_confirm)) },
        confirmButton = { TextButton(onClick = { confirmExit = false; a.exitApp() }) { Text(stringResource(R.string.ui_yes)) } },
        dismissButton = { TextButton(onClick = { confirmExit = false }) { Text(stringResource(R.string.ui_cancel)) } })
    if (a.askOutput) OutputMissingDialog(a)
}

/** Progress with percentage, elapsed time, estimated remaining time, current file and step, and a stop button. */
@Composable
fun ProgressCard(progress: Progress, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${(progress.fraction * 100).toInt()} %", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { JobManager.cancel() }) { Icon(Icons.Default.Stop, null); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.ui_stop)) }
            }
            LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            var now by remember { mutableStateOf(System.currentTimeMillis()) }
            LaunchedEffect(progress.startedAt) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
            val elapsed = (now - progress.startedAt).coerceAtLeast(0)
            Text(stringResource(R.string.ui_elapsed) + " " + InspectorService.fmtDuration(elapsed) + "   ·   " + stringResource(R.string.ui_remaining) + " " + (progress.etaMs?.let { InspectorService.fmtDuration(it) } ?: "…"))
            progress.file?.let { Text(stringResource(R.string.ui_current_file, minOf(progress.index + 1, maxOf(progress.count, 1)), maxOf(progress.count, 1), iso(it)), style = MaterialTheme.typography.bodySmall, maxLines = 2) }
            progress.stage?.let { Text(stageText(it), style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
fun stageText(stage: String): String = when (stage) {
    "copy" -> stringResource(R.string.ui_stage_copy); "hash" -> stringResource(R.string.ui_stage_hash); "open" -> stringResource(R.string.ui_stage_open)
    "info", "general" -> stringResource(R.string.ui_stage_meta); "text" -> stringResource(R.string.ui_stage_text); "signatures" -> stringResource(R.string.ui_stage_signatures)
    "c2pa" -> stringResource(R.string.ui_stage_c2pa); "images" -> stringResource(R.string.ui_stage_images); "export" -> stringResource(R.string.ui_stage_export)
    "edit", "write" -> stringResource(R.string.ui_stage_edit); "done" -> stringResource(R.string.ui_stage_done); else -> stringResource(R.string.ui_stage_meta)
}

@Composable
fun OutputMissingDialog(a: MainActivity) {
    AlertDialog(onDismissRequest = { a.askOutput = false },
        title = { Text(stringResource(R.string.ui_output_missing_title)) },
        text = { Text(stringResource(R.string.ui_output_missing_text)) },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = { a.askOutput = false; a.requestFullAccess() }) { Text(stringResource(R.string.ui_grant_full_access)) }
                TextButton(onClick = { a.askOutput = false; a.pickOutput.launch(null) }) { Text(stringResource(R.string.ui_output_choose)) }
                TextButton(onClick = { a.askOutput = false }) { Text(stringResource(R.string.ui_cancel)) }
            }
        })
}

@Composable
fun MarkdownDialog(a: MainActivity, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var base by remember { mutableStateOf<Uri?>(null) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ui_pick_markdown)) },
        text = {
            Column {
                Text(stringResource(R.string.ui_md_help), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 120.dp), placeholder = { Text(stringResource(R.string.ui_md_example)) })
                Row {
                    TextButton(onClick = { a.mdFileCallback = { t -> if (t != null) text = t }; a.pickMdFile.launch(arrayOf("text/*", "application/octet-stream")) }) { Text(stringResource(R.string.ui_md_load)) }
                    TextButton(onClick = { a.mdBaseCallback = { u -> base = u }; a.pickMdBase.launch(null) }) { Text(stringResource(R.string.ui_md_base)) }
                }
                Text(base?.let { FileAccess.realPath(a, it.toString()) ?: it.toString() } ?: stringResource(R.string.ui_md_no_base), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val entries = FileAccess.parseMarkdown(text)
                Thread {
                    val found = ArrayList<InputFile>(); var missing = 0
                    for (e in entries) {
                        val f = when {
                            e.startsWith("/") -> FileAccess.spellings(e).map { java.io.File(it) }.firstOrNull { it.canRead() }?.let { InputFile(Uri.fromFile(it).toString(), it.name, it.length()) }
                            e.startsWith("content://") -> InputFile(e, FileAccess.displayName(a, Uri.parse(e)) ?: e)
                            base != null -> FileAccess.spellings(e).firstNotNullOfOrNull { FileAccess.resolveInTree(a, base!!, it) }
                            else -> null
                        }
                        if (f != null) found.add(f) else missing++
                    }
                    a.runOnUiThread {
                        val added = JobManager.add(found)
                        JobManager.message(a.getString(R.string.ui_msg_added, added) + if (missing > 0) " " + a.getString(R.string.ui_msg_md_missing, missing) else "")
                    }
                }.start()
                onDismiss()
            }, enabled = text.isNotBlank()) { Text(stringResource(R.string.ui_add)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_cancel)) } })
}

@Composable
fun CleanDialog(a: MainActivity, count: Int, onDismiss: () -> Unit, onStart: (EditOp.Clean) -> Unit) {
    var info by remember { mutableStateOf(true) }
    var xmp by remember { mutableStateOf(true) }
    var c2pa by remember { mutableStateOf(true) }
    var img by remember { mutableStateOf(true) }
    var sig by remember { mutableStateOf(false) }
    var emb by remember { mutableStateOf(false) }
    var piece by remember { mutableStateOf(true) }
    var ids by remember { mutableStateOf(true) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.ui_clean_title, count)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                @Composable fun row(v: Boolean, set: (Boolean) -> Unit, label: Int) = Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { set(!v) }) { Checkbox(v, set); Text(stringResource(label), style = MaterialTheme.typography.bodyMedium) }
                row(info, { info = it }, R.string.ui_clean_info)
                row(xmp, { xmp = it }, R.string.ui_clean_xmp)
                row(c2pa, { c2pa = it }, R.string.ui_clean_c2pa)
                row(img, { img = it }, R.string.ui_clean_images)
                row(piece, { piece = it }, R.string.ui_clean_pieceinfo)
                row(ids, { ids = it }, R.string.ui_clean_ids)
                row(emb, { emb = it }, R.string.ui_clean_embedded)
                row(sig, { sig = it }, R.string.ui_clean_signatures)
                Text(stringResource(R.string.ui_clean_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onStart(EditOp.Clean(info, xmp, c2pa, sig, img, emb, piece, ids)) }) { Text(stringResource(R.string.ui_clean_start)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_cancel)) } })
}
