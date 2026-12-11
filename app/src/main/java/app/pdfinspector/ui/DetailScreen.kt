package app.pdfinspector.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pdfinspector.R
import app.pdfinspector.app.AndroidL10n
import app.pdfinspector.app.FileAccess
import app.pdfinspector.app.Job
import app.pdfinspector.app.JobManager
import app.pdfinspector.core.edit.EditOp
import app.pdfinspector.core.export.ExportFormat
import app.pdfinspector.core.model.EditRef
import app.pdfinspector.core.model.EditTarget
import app.pdfinspector.core.model.Entry
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.model.Report
import app.pdfinspector.core.model.SectionId
import app.pdfinspector.core.model.ValueKind
import app.pdfinspector.core.util.Dates

private fun addOp(uri: String, op: EditOp) {
    val cur = JobManager.pendingEdits.value[uri] ?: emptyList()
    JobManager.pendingEdits.value = JobManager.pendingEdits.value + (uri to (cur + op))
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(a: MainActivity, uri: String) {
    val reports by JobManager.reports.collectAsState()
    val pendingAll by JobManager.pendingEdits.collectAsState()
    val progress by JobManager.progress.collectAsState()
    val r = reports[uri]
    val l = remember(a) { AndroidL10n(a) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { JobManager.events.collect { snack.showSnackbar(it) } }
    if (r == null) { a.screen = Screen.Main; return }
    val ops = pendingAll[uri] ?: emptyList()
    var tab by remember(uri) { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Entry?>(null) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var showOps by remember { mutableStateOf(false) }
    var showSave by remember { mutableStateOf(false) }
    val file = JobManager.files.collectAsState().value.firstOrNull { it.uri == uri }

    fun needOutput(): Boolean {
        val f = file ?: return false
        if (FileAccess.target(a, a.settings, f) == null) { a.askOutput = true; return false }
        return true
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(r.fs.displayName, maxLines = 1, style = MaterialTheme.typography.titleMedium) },
                navigationIcon = { IconButton(onClick = { a.screen = Screen.Main }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
                actions = {
                    IconButton(onClick = { if (needOutput()) JobManager.start(Job.Export(listOf(uri), a.settings.formats.ifEmpty { setOf(ExportFormat.TXT) })) }, enabled = !progress.running) {
                        Icon(Icons.Default.Share, stringResource(R.string.ui_export_report))
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, null) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.ui_export_report)) }, onClick = { menu = false; if (needOutput()) JobManager.start(Job.Export(listOf(uri), a.settings.formats.ifEmpty { setOf(ExportFormat.TXT) })) })
                            ExportFormat.entries.forEach { fmt ->
                                DropdownMenuItem(text = { Text(stringResource(R.string.ui_export_as, if (fmt == ExportFormat.XMP) "XMP-XML" else "." + fmt.ext)) }, onClick = { menu = false; if (needOutput()) JobManager.start(Job.Export(listOf(uri), setOf(fmt))) })
                            }
                            DropdownMenuItem(text = { Text(stringResource(R.string.ui_extract_images)) }, onClick = { menu = false; if (needOutput()) JobManager.start(Job.Extract(uri)) })
                            if (r.xmp.isNotEmpty()) DropdownMenuItem(text = { Text(stringResource(R.string.ui_xmp_source)) }, onClick = { menu = false; a.screen = Screen.XmpSource(uri, 0) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.ui_reanalyze)) }, onClick = { menu = false; JobManager.start(Job.Analyze(listOf(uri), emptySet(), false)) })
                        }
                    }
                })
        },
        bottomBar = {
            if (ops.isNotEmpty()) BottomAppBar {
                Text(stringResource(R.string.ui_pending, ops.size), Modifier.padding(start = 12.dp).weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { showOps = true }) { Text(stringResource(R.string.ui_show)) }
                TextButton(onClick = { showSave = true }, enabled = !progress.running) { Icon(Icons.Default.Save, null); Text(stringResource(R.string.ui_save)) }
            }
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (progress.running) ProgressCard(progress, Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp))
            val sections = r.sections
            if (tab >= sections.size) tab = 0
            // simple section bar (horizontally scrollable)
            val barState = rememberScrollState()
            Row(Modifier.fillMaxWidth().horizontalScroll(barState).padding(horizontal = 4.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                sections.forEachIndexed { i, s ->
                    androidx.compose.material3.FilterChip(selected = i == tab, onClick = { tab = i }, label = { Text(l.section(s.id), maxLines = 1, softWrap = false) })
                }
            }
            HorizontalDivider()
            val sec = sections.getOrNull(tab) ?: return@Column
            val expanded = remember(uri, tab) { mutableStateMapOf<String, Boolean>() }
            Box(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) { SectionActions(a, r, uri, sec.id) { dialog = it } }
            val listState = remember(uri, tab) { androidx.compose.foundation.lazy.LazyListState() }
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(sec.groups.size) { gi ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(8.dp)) { GroupView(sec.groups[gi], "$gi", 0, expanded, l) { editing = it } }
                    }
                }
            }
        }
    }

    editing?.let { e -> EditDialog(a, r, uri, e) { editing = null } }
    dialog?.let { d -> ActionDialog(a, r, uri, d) { dialog = null } }
    if (showOps) AlertDialog(onDismissRequest = { showOps = false }, title = { Text(stringResource(R.string.ui_pending, ops.size)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ops.forEachIndexed { i, op ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(describeOp(op), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        IconButton(onClick = { JobManager.pendingEdits.value = JobManager.pendingEdits.value + (uri to ops.filterIndexed { j, _ -> j != i }) }) { Icon(Icons.Default.Delete, null) }
                    }
                    HorizontalDivider()
                }
            }
        },
        confirmButton = { TextButton(onClick = { showOps = false }) { Text(stringResource(R.string.ui_close)) } },
        dismissButton = { TextButton(onClick = { JobManager.pendingEdits.value = JobManager.pendingEdits.value - uri; showOps = false }) { Text(stringResource(R.string.ui_discard_all)) } })
    if (showSave) {
        val hasInfoOps = ops.any { it is EditOp.InfoSet || it is EditOp.InfoDelete || it is EditOp.InfoDeleteAll }
        var incremental by remember { mutableStateOf(r.edit.signatureCount > 0 && ops.none { it is EditOp.Clean || it is EditOp.SetVersion }) }
        var sync by remember { mutableStateOf(hasInfoOps && r.edit.hasDocXmp) }
        AlertDialog(onDismissRequest = { showSave = false }, title = { Text(stringResource(R.string.ui_save_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.ui_save_text), style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(sync, { sync = it }); Text(stringResource(R.string.ui_save_sync_xmp), style = MaterialTheme.typography.bodyMedium) }
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(incremental, { incremental = it }); Text(stringResource(R.string.ui_save_incremental), style = MaterialTheme.typography.bodyMedium) }
                    if (r.edit.signatureCount > 0) Text(stringResource(R.string.ui_save_signed_warning), style = MaterialTheme.typography.bodySmall, color = levelColor(Level.WARN))
                }
            },
            confirmButton = { TextButton(onClick = {
                showSave = false
                if (needOutput()) JobManager.start(Job.Edit(uri, ops + if (sync) listOf(EditOp.XmpSyncFromInfo) else emptyList(), incremental))
            }) { Text(stringResource(R.string.ui_save)) } },
            dismissButton = { TextButton(onClick = { showSave = false }) { Text(stringResource(R.string.ui_cancel)) } })
    }
}

@Composable
private fun describeOp(op: EditOp): String = when (op) {
    is EditOp.InfoSet -> stringResource(R.string.ui_op_set, "/" + op.key, op.value)
    is EditOp.InfoDelete -> stringResource(R.string.ui_op_delete, "/" + op.key)
    EditOp.InfoDeleteAll -> stringResource(R.string.ui_op_delete, "/Info")
    is EditOp.SetLang -> if (op.lang == null) stringResource(R.string.ui_op_delete, "/Lang") else stringResource(R.string.ui_op_set, "/Lang", op.lang)
    is EditOp.SetVersion -> stringResource(R.string.ui_op_set, "PDF-Version", op.version)
    is EditOp.SetRotation -> stringResource(R.string.ui_op_set, "/Rotate (" + op.pages + ")", "${op.degrees}°")
    is EditOp.SetDocId -> stringResource(R.string.ui_op_set, "/ID", op.mode)
    is EditOp.XmpSet -> stringResource(R.string.ui_op_set, op.path, op.value)
    is EditOp.XmpDelete -> stringResource(R.string.ui_op_delete, op.path.ifEmpty { op.ns })
    is EditOp.XmpReplace -> stringResource(R.string.ui_op_xmp_replace)
    is EditOp.XmpDeletePacket -> stringResource(R.string.ui_op_delete, "XMP " + (op.objRef ?: ""))
    EditOp.XmpSyncFromInfo -> stringResource(R.string.ui_op_xmp_sync)
    EditOp.XmpDeleteObjectLevel -> stringResource(R.string.ui_op_delete, stringResource(R.string.ui_object_xmp))
    is EditOp.Clean -> stringResource(R.string.ui_op_clean)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SectionActions(a: MainActivity, r: Report, uri: String, id: SectionId, open: (String) -> Unit) {
    val chips = ArrayList<Pair<Int, () -> Unit>>()
    when (id) {
        SectionId.INFO -> { chips += R.string.ui_act_add_info to { open("add_info") }; chips += R.string.ui_act_delete_info to { addOp(uri, EditOp.InfoDeleteAll) } }
        SectionId.GENERAL -> { chips += R.string.ui_act_new_id to { addOp(uri, EditOp.SetDocId("new")) }; chips += R.string.ui_act_rotate to { open("rotate") }; chips += R.string.ui_act_lang to { open("lang") }; chips += R.string.ui_act_version to { open("version") } }
        SectionId.XMP -> {
            chips += R.string.ui_act_add_xmp to { open("add_xmp") }
            chips += R.string.ui_act_xmp_sync to { addOp(uri, EditOp.XmpSyncFromInfo) }
            if (r.xmp.isNotEmpty()) chips += R.string.ui_xmp_source to { a.screen = Screen.XmpSource(uri, 0) }
            if (r.edit.hasDocXmp) chips += R.string.ui_act_delete_doc_xmp to { addOp(uri, EditOp.XmpDeletePacket(r.xmp.firstOrNull { it.where.k == "v_where_document" }?.objRef)) }
            if (r.edit.objectXmpCount > 0) chips += R.string.ui_act_delete_obj_xmp to { addOp(uri, EditOp.XmpDeleteObjectLevel) }
        }
        SectionId.C2PA -> if (r.edit.c2paCount > 0) chips += R.string.ui_act_remove_c2pa to { addOp(uri, EditOp.Clean(c2pa = true)) }
        SectionId.SIGNATURES -> if (r.edit.signatureCount > 0) chips += R.string.ui_act_remove_sigs to { open("remove_sigs") }
        SectionId.IMAGES -> {
            if (r.images.isNotEmpty()) chips += R.string.ui_extract_images to { JobManager.start(Job.Extract(uri)) }
            if (r.edit.jpegWithMetadata > 0 || r.images.isNotEmpty()) chips += R.string.ui_act_strip_images to { addOp(uri, EditOp.Clean(imageMeta = true)) }
        }
        else -> {}
    }
    if (chips.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        chips.forEach { (label, act) ->
            androidx.compose.material3.OutlinedButton(onClick = act, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                Text(stringResource(label), style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
            }
        }
    }
}


@Composable
private fun GroupView(g: Group, path: String, depth: Int, expanded: MutableMap<String, Boolean>, l: AndroidL10n, onEdit: (Entry) -> Unit) {
    val title = g.title?.let { l.t(it) } ?: g.rawTitle ?: ""
    val open = expanded[path] ?: (depth < 2 && (g.entries.size + g.groups.size) < 80)
    if (title.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().combinedClickableCompat { expanded[path] = !open }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, Modifier.size(20.dp))
            Spacer(Modifier.width(4.dp))
            Text(title, style = if (depth == 0) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelLarge,
                color = if (g.level == Level.INFO) MaterialTheme.colorScheme.primary else levelColor(g.level), fontWeight = FontWeight.SemiBold)
        }
    }
    if (!open && title.isNotEmpty()) return
    g.note?.let { Text(l.t(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp, bottom = 4.dp)) }
    Column(Modifier.padding(start = if (depth == 0) 2.dp else 10.dp)) {
        g.entries.forEach { e -> EntryView(e, l, onEdit) }
        g.groups.forEachIndexed { i, sub -> GroupView(sub, "$path.$i", depth + 1, expanded, l, onEdit) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.combinedClickableCompat(onClick: () -> Unit): Modifier = this.combinedClickable(onClick = onClick)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryView(e: Entry, l: AndroidL10n, onEdit: (Entry) -> Unit) {
    val clip = LocalClipboardManager.current
    val label = e.label?.let { l.t(it) } ?: e.rawLabel ?: ""
    val value = e.value ?: e.valueMsg?.let { l.t(it) } ?: ""
    val col = levelColor(e.level)
    Column(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { clip.setText(AnnotatedString(value + (e.raw?.let { "\n$it" } ?: ""))) }).padding(vertical = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = if (e.level == Level.INFO) MaterialTheme.colorScheme.onSurfaceVariant else col, fontWeight = FontWeight.SemiBold)
                e.key?.takeIf { it != label }?.let { Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.outline) }
            }
            e.edit?.let { ref ->
                if (ref.editable) IconButton(onClick = { onEdit(e) }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.Edit, null, Modifier.size(18.dp)) }
                if (ref.deletable) IconButton(onClick = { onEdit(e.copy(edit = ref.copy(editable = false, id = "\u0000delete\u0000" + ref.id))) }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.Delete, null, Modifier.size(18.dp)) }
            }
        }
        Text(value, style = if (e.mono) MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp) else MaterialTheme.typography.bodyMedium,
            color = if (e.level == Level.MUTED) col else MaterialTheme.colorScheme.onSurface)
        e.raw?.let { Text(l.t("l_raw_value") + ": " + it, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        e.extra.forEach { m -> Text("→ " + l.t(m), style = MaterialTheme.typography.bodySmall, color = if (e.level == Level.HIGHLIGHT) col else MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Edit or delete one entry. Delete requests arrive with id prefix "\u0000delete\u0000". */
@Composable
private fun EditDialog(a: MainActivity, r: Report, uri: String, e: Entry, dismiss: () -> Unit) {
    val ref0 = e.edit ?: return dismiss()
    val isDelete = ref0.id.startsWith("\u0000delete\u0000")
    val ref = if (isDelete) ref0.copy(id = ref0.id.removePrefix("\u0000delete\u0000")) else ref0
    val label = e.label?.let { AndroidL10n(a).t(it) } ?: e.rawLabel ?: ref.id

    fun xmpParts(): Triple<String?, String, String> {
        val p = ref.id.split('\u0001')
        val idx = p.getOrNull(0)?.toIntOrNull() ?: 0
        return Triple(r.xmp.getOrNull(idx)?.objRef, p.getOrElse(1) { "" }, p.getOrElse(2) { "" })
    }

    if (isDelete) {
        AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.ui_delete_title)) }, text = { Text(stringResource(R.string.ui_delete_text, label)) },
            confirmButton = { TextButton(onClick = {
                when (ref.target) {
                    EditTarget.INFO -> addOp(uri, EditOp.InfoDelete(ref.id))
                    EditTarget.XMP -> { val (o, ns, path) = xmpParts(); addOp(uri, EditOp.XmpDelete(o, ns, path)) }
                    EditTarget.GENERAL -> when (ref.id) { "lang" -> addOp(uri, EditOp.SetLang(null)); "id" -> addOp(uri, EditOp.SetDocId("delete")) }
                }
                dismiss()
            }) { Text(stringResource(R.string.ui_delete)) } },
            dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.ui_cancel)) } })
        return
    }

    var text by remember { mutableStateOf(when (ref.kind) { ValueKind.DATE -> ref.current?.let { Dates.parsePdf(it) ?: Dates.parseIso(it) }?.let { Dates.toIso(it.instant).replace('T', ' ').take(19) } ?: ""; else -> ref.current ?: "" }) }
    var choice by remember { mutableStateOf(ref.current ?: "") }
    var pages by remember { mutableStateOf("alle") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                e.key?.let { Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace) }
                when (ref.kind) {
                    ValueKind.TRAPPED -> listOf("True", "False", "Unknown").forEach { v -> Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(choice == v, { choice = v }); Text(v) } }
                    ValueKind.VERSION -> listOf("1.3", "1.4", "1.5", "1.6", "1.7", "2.0").forEach { v -> Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(choice == v, { choice = v }); Text("PDF $v") } }
                    ValueKind.ROTATION -> {
                        OutlinedTextField(pages, { pages = it }, label = { Text(stringResource(R.string.ui_pages)) }, singleLine = true)
                        listOf("0", "90", "180", "270").forEach { v -> Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(choice == v, { choice = v }); Text("$v°") } }
                    }
                    ValueKind.DOCID -> listOf("new" to R.string.ui_id_new, "hex" to R.string.ui_id_hex).forEach { (v, s) -> Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(choice == v, { choice = v }); Text(stringResource(s)) } }
                    else -> {}
                }
                if (ref.kind in setOf(ValueKind.TEXT, ValueKind.DATE, ValueKind.LANG, ValueKind.XMP_PROPERTY) || (ref.kind == ValueKind.DOCID && choice == "hex")) {
                    OutlinedTextField(text, { text = it; error = null }, Modifier.fillMaxWidth().heightIn(min = 56.dp), isError = error != null,
                        supportingText = { Text(error ?: when (ref.kind) { ValueKind.DATE -> stringResource(R.string.ui_date_hint); ValueKind.LANG -> stringResource(R.string.ui_lang_hint); else -> "" }) })
                    if (ref.kind == ValueKind.DATE) TextButton(onClick = { text = Dates.toIso(java.time.Instant.now()).replace('T', ' ').take(19) }) { Text(stringResource(R.string.ui_now)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = {
            when (ref.target) {
                EditTarget.INFO -> {
                    if (ref.kind == ValueKind.DATE && Dates.parseUserInput(text) == null) { error = a.getString(R.string.ui_date_invalid); return@TextButton }
                    addOp(uri, EditOp.InfoSet(ref.id, if (ref.kind == ValueKind.TRAPPED) choice else text, ref.kind))
                }
                EditTarget.XMP -> { val (o, ns, path) = xmpParts(); addOp(uri, EditOp.XmpSet(o, ns, path.substringBefore(':'), path, text)) }
                EditTarget.GENERAL -> when (ref.id) {
                    "lang" -> addOp(uri, EditOp.SetLang(text.ifBlank { null }))
                    "version" -> addOp(uri, EditOp.SetVersion(choice.ifBlank { "1.7" }))
                    "rotate" -> addOp(uri, EditOp.SetRotation(pages, choice.toIntOrNull() ?: 0))
                    "id" -> addOp(uri, EditOp.SetDocId(choice.ifBlank { "new" }, text))
                }
            }
            dismiss()
        }) { Text(stringResource(R.string.ui_apply)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.ui_cancel)) } })
}

/** Section-level dialogs (add field, rotate all, …). */
@Composable
private fun ActionDialog(a: MainActivity, r: Report, uri: String, kind: String, dismiss: () -> Unit) {
    var k by remember { mutableStateOf("") }
    var v by remember { mutableStateOf("") }
    var ns by remember { mutableStateOf("http://purl.org/dc/elements/1.1/") }
    var prefix by remember { mutableStateOf("dc") }
    var isDate by remember { mutableStateOf(false) }
    var choice by remember { mutableStateOf("90") }
    var pages by remember { mutableStateOf("alle") }
    when (kind) {
        "remove_sigs" -> AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.ui_act_remove_sigs)) }, text = { Text(stringResource(R.string.ui_remove_sigs_warning)) },
            confirmButton = { TextButton(onClick = { addOp(uri, EditOp.Clean(signatures = true)); dismiss() }) { Text(stringResource(R.string.ui_delete)) } },
            dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.ui_cancel)) } })
        else -> AlertDialog(onDismissRequest = dismiss,
            title = { Text(stringResource(when (kind) { "add_info" -> R.string.ui_act_add_info; "add_xmp" -> R.string.ui_act_add_xmp; "rotate" -> R.string.ui_act_rotate; "lang" -> R.string.ui_act_lang; else -> R.string.ui_act_version })) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    when (kind) {
                        "add_info" -> {
                            OutlinedTextField(k, { k = it.replace(Regex("[\\s/()<>\\[\\]{}%#]"), "") }, label = { Text(stringResource(R.string.ui_key)) }, singleLine = true)
                            Row(Modifier.horizontalScroll(rememberScrollState())) { listOf("Title", "Author", "Subject", "Keywords", "Creator", "Producer", "CreationDate", "ModDate").forEach { s -> TextButton(onClick = { k = s; isDate = s.endsWith("Date") }) { Text(s, fontSize = 12.sp) } } }
                            OutlinedTextField(v, { v = it }, label = { Text(stringResource(R.string.ui_value)) })
                            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(isDate, { isDate = it }); Text(stringResource(R.string.ui_is_date)) }
                        }
                        "add_xmp" -> {
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                listOf("dc" to "http://purl.org/dc/elements/1.1/", "xmp" to "http://ns.adobe.com/xap/1.0/", "xmpRights" to "http://ns.adobe.com/xap/1.0/rights/",
                                    "pdf" to "http://ns.adobe.com/pdf/1.3/", "pdfx" to "http://ns.adobe.com/pdfx/1.3/", "photoshop" to "http://ns.adobe.com/photoshop/1.0/",
                                    "Iptc4xmpExt" to "http://iptc.org/std/Iptc4xmpExt/2008-02-29/").forEach { (p, u) -> TextButton(onClick = { prefix = p; ns = u }) { Text(p, fontSize = 12.sp) } }
                            }
                            OutlinedTextField(ns, { ns = it }, label = { Text(stringResource(R.string.ui_namespace)) }, singleLine = true)
                            OutlinedTextField(prefix, { prefix = it }, label = { Text(stringResource(R.string.ui_prefix)) }, singleLine = true)
                            OutlinedTextField(k, { k = it }, label = { Text(stringResource(R.string.ui_property)) }, singleLine = true)
                            OutlinedTextField(v, { v = it }, label = { Text(stringResource(R.string.ui_value)) })
                        }
                        "rotate" -> {
                            OutlinedTextField(pages, { pages = it }, label = { Text(stringResource(R.string.ui_pages)) }, singleLine = true)
                            listOf("0", "90", "180", "270").forEach { d -> Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(choice == d, { choice = d }); Text("$d°") } }
                        }
                        "lang" -> { OutlinedTextField(v, { v = it }, label = { Text("/Lang") }, supportingText = { Text(stringResource(R.string.ui_lang_hint)) }, singleLine = true) }
                        "version" -> listOf("1.4", "1.5", "1.6", "1.7", "2.0").forEach { d -> Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(choice == d, { choice = d }); Text("PDF $d") } }
                    }
                }
            },
            confirmButton = { TextButton(onClick = {
                when (kind) {
                    "add_info" -> if (k.isNotBlank()) addOp(uri, EditOp.InfoSet(k, v, if (isDate) ValueKind.DATE else if (k == "Trapped") ValueKind.TRAPPED else ValueKind.TEXT))
                    "add_xmp" -> if (k.isNotBlank() && ns.isNotBlank()) addOp(uri, EditOp.XmpSet(r.xmp.firstOrNull { it.where.k == "v_where_document" }?.objRef ?: "catalog", ns.trim(), prefix.trim(), prefix.trim() + ":" + k.trim().substringAfter(':'), v))
                    "rotate" -> addOp(uri, EditOp.SetRotation(pages, choice.toIntOrNull() ?: 0))
                    "lang" -> addOp(uri, EditOp.SetLang(v.ifBlank { null }))
                    "version" -> addOp(uri, EditOp.SetVersion(if (choice in setOf("0", "90", "180", "270")) "1.7" else choice))
                }
                dismiss()
            }) { Text(stringResource(R.string.ui_apply)) } },
            dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.ui_cancel)) } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun XmpSourceScreen(a: MainActivity, uri: String, index0: Int) {
    val r = JobManager.reports.collectAsState().value[uri] ?: run { a.screen = Screen.Main; return }
    val l = remember(a) { AndroidL10n(a) }
    var index by remember { mutableIntStateOf(index0.coerceIn(0, maxOf(0, r.xmp.size - 1))) }
    val p = r.xmp.getOrNull(index)
    var edit by remember(index) { mutableStateOf(false) }
    var text by remember(index) { mutableStateOf(p?.xml ?: "") }
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.ui_xmp_source)) }, navigationIcon = { IconButton(onClick = { a.screen = Screen.Detail(uri) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
            actions = {
                TextButton(onClick = { JobManager.start(Job.Export(listOf(uri), setOf(ExportFormat.XMP))) }) { Text(stringResource(R.string.ui_export)) }
                if (!edit) TextButton(onClick = { edit = true }) { Text(stringResource(R.string.ui_edit)) }
                else TextButton(onClick = { addOp(uri, EditOp.XmpReplace(p?.objRef ?: "catalog", text)); a.screen = Screen.Detail(uri) }) { Text(stringResource(R.string.ui_apply)) }
            })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(8.dp)) {
            if (r.xmp.size > 1) Row(Modifier.horizontalScroll(rememberScrollState())) {
                r.xmp.forEachIndexed { i, x -> TextButton(onClick = { index = i }) { Text("${i + 1}: " + l.t(x.where), fontWeight = if (i == index) FontWeight.Bold else FontWeight.Normal) } }
            }
            p?.let { Text(l.t(it.where) + " · " + it.bytes + " B" + (it.objRef?.let { o -> " · $o R" } ?: ""), style = MaterialTheme.typography.labelMedium) }
            if (edit) OutlinedTextField(text, { text = it }, Modifier.fillMaxSize(), textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp))
            else SelectionContainer(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                Text(p?.xml ?: "", style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp))
            }
        }
    }
}
