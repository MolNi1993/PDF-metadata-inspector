package app.pdfinspector.ui

import android.content.Intent
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.os.LocaleListCompat
import app.pdfinspector.BuildConfig
import app.pdfinspector.R
import app.pdfinspector.app.DebugLog
import app.pdfinspector.app.FileAccess
import app.pdfinspector.app.JobManager
import java.io.File

/** Language tag → native name (shown in its own script). */
val LANGUAGES = listOf(
    "de" to "Deutsch", "en" to "English", "zh-CN" to "中文（普通话）", "hi" to "हिन्दी", "es" to "Español", "fr" to "Français",
    "ar" to "العربية الفصحى", "bn" to "বাংলা", "pt" to "Português", "ru" to "Русский", "ur" to "اردو",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SubScaffold(a: MainActivity, title: String, back: Screen = Screen.Main, content: @Composable (Modifier) -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text(title) }, navigationIcon = { IconButton(onClick = { a.screen = back }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } }) }) { pad ->
        content(Modifier.padding(pad))
    }
}

@Composable
fun SettingsScreen(a: MainActivity) {
    val s = a.settings
    var langOpen by remember { mutableStateOf(false) }
    var lang by remember { mutableStateOf(s.language) }
    var subfolders by remember { mutableStateOf(s.includeSubfolders) }
    var permanent by remember { mutableStateOf(s.logMinutes < 0) }
    var minutes by remember { mutableStateOf(if (s.logMinutes < 0) "1" else s.logMinutes.toString()) }
    var manual by remember { mutableStateOf(DebugLog.manual) }
    @Suppress("UNUSED_VARIABLE") val ov = a.outputVersion
    SubScaffold(a, stringResource(R.string.ui_settings)) { m ->
        Column(m.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // language (collapsed by default)
            Card {
                Column(Modifier.padding(12.dp)) {
                    Row(Modifier.fillMaxWidth().clickable { langOpen = !langOpen }, verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Language, null); Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.ui_language), style = MaterialTheme.typography.titleMedium)
                            Text(LANGUAGES.firstOrNull { it.first == lang }?.second ?: lang, style = MaterialTheme.typography.bodyMedium)
                        }
                        Icon(if (langOpen) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                    }
                    if (langOpen) LANGUAGES.forEach { (tag, name) ->
                        Row(Modifier.fillMaxWidth().clickable {
                            lang = tag; s.language = tag; langOpen = false
                            DebugLog.d("Language changed: $tag")
                            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
                        }, verticalAlignment = Alignment.CenterVertically) { RadioButton(lang == tag, null); Spacer(Modifier.width(8.dp)); Text(name) }
                    }
                }
            }
            // output
            Card {
                Column(Modifier.padding(12.dp)) {
                    Text(stringResource(R.string.ui_output), style = MaterialTheme.typography.titleMedium)
                    Text(JobManager.outputDescription()?.let { iso(it) } ?: stringResource(R.string.ui_output_input_folder), style = MaterialTheme.typography.bodyMedium)
                    Row {
                        TextButton(onClick = { a.pickOutput.launch(null) }) { Text(stringResource(R.string.ui_output_choose)) }
                        if (s.outputTree != null) TextButton(onClick = { s.outputTree = null; a.outputVersion++ }) { Text(stringResource(R.string.ui_output_reset)) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.ui_subfolders), Modifier.weight(1f))
                        Switch(subfolders, { subfolders = it; s.includeSubfolders = it })
                    }
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    Text(stringResource(if (FileAccess.hasFullAccess()) R.string.ui_full_access_on else R.string.ui_full_access_off), style = MaterialTheme.typography.bodySmall)
                    if (!FileAccess.hasFullAccess()) TextButton(onClick = { a.requestFullAccess() }) { Text(stringResource(R.string.ui_grant_full_access)) }
                }
            }
            // debug protocol
            Card {
                Column(Modifier.padding(12.dp)) {
                    Text(stringResource(R.string.ui_debug), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.ui_debug_help), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.ui_debug_permanent), Modifier.weight(1f))
                        Switch(permanent, { permanent = it; s.logMinutes = if (it) -1 else (minutes.toIntOrNull() ?: 1).coerceAtLeast(0); DebugLog.setMinutes(s.logMinutes) })
                    }
                    if (!permanent) OutlinedTextField(minutes, { v -> minutes = v.filter { it.isDigit() }.take(6); s.logMinutes = (minutes.toIntOrNull() ?: 1); DebugLog.setMinutes(s.logMinutes) },
                        label = { Text(stringResource(R.string.ui_debug_minutes)) }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.ui_debug_now), Modifier.weight(1f))
                        Switch(manual, { manual = it; DebugLog.manual = it; DebugLog.d("Manual logging: $it") })
                    }
                    Text(stringResource(R.string.ui_debug_state, DebugLog.reason(a)), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { a.screen = Screen.Logs }) { Text(stringResource(R.string.ui_logs)) }
                }
            }
        }
    }
}

/** First start of the GitHub edition: choose the UI language (English is preselected). */
@Composable
fun LanguagePickerScreen(a: MainActivity) {
    var lang by remember { mutableStateOf(a.settings.language) }
    Scaffold { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.Language, null, Modifier.padding(top = 8.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.ui_lang_pick_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.ui_lang_pick_text), style = MaterialTheme.typography.bodyMedium)
            LazyColumn(Modifier.weight(1f)) {
                items(LANGUAGES) { (tag, name) ->
                    Row(Modifier.fillMaxWidth().clickable {
                        lang = tag
                        if (tag != a.settings.language) {
                            a.settings.language = tag
                            DebugLog.d("First start: language $tag")
                            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
                        }
                    }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(lang == tag, null); Spacer(Modifier.width(12.dp)); Text(name, style = MaterialTheme.typography.bodyLarge)
                    }
                    HorizontalDivider()
                }
            }
            Button(onClick = {
                a.settings.languageChosen = true
                a.languageChosen = true
                DebugLog.d("First start: language confirmed ${a.settings.language}")
            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_continue)) }
        }
    }
}

@Composable
fun LogsScreen(a: MainActivity) {
    var version by remember { mutableIntStateOf(0) }
    val files = remember(version) { DebugLog.files() }
    SubScaffold(a, stringResource(R.string.ui_logs)) { m ->
        Column(m.fillMaxSize().padding(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { val n = DebugLog.deleteAll(); version++; JobManager.message(a.getString(R.string.ui_logs_deleted, n)) }) { Text(stringResource(R.string.ui_logs_delete)) }
            }
            LazyColumn {
                items(files) { f ->
                    Row(Modifier.fillMaxWidth().clickable { a.screen = Screen.LogView(f.absolutePath) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(iso(f.name), style = MaterialTheme.typography.bodyMedium)
                            Text(iso("${f.length() / 1024} KB") + if (f == DebugLog.current()) " · " + stringResource(R.string.ui_logs_current) else "", style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { a.pendingLogToSave = f; a.saveLog.launch(f.name) }) { Text(stringResource(R.string.ui_save)) }
                        TextButton(onClick = { share(a, f) }) { Text(stringResource(R.string.ui_share)) }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

private fun share(a: MainActivity, f: File) {
    try {
        val u = FileProvider.getUriForFile(a, a.packageName + ".files", f)
        a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), f.name))
    } catch (e: Exception) { JobManager.message(e.toString()) }
}

@Composable
fun LogViewScreen(a: MainActivity, f: File) {
    val text = remember(f) { try { f.readText().let { if (it.length > 400_000) it.takeLast(400_000) else it } } catch (e: Exception) { e.toString() } }
    SubScaffold(a, f.name, Screen.Logs) { m ->
        Column(m.fillMaxSize().padding(8.dp)) {
            Row { TextButton(onClick = { a.pendingLogToSave = f; a.saveLog.launch(f.name) }) { Text(stringResource(R.string.ui_save)) }; TextButton(onClick = { share(a, f) }) { Text(stringResource(R.string.ui_share)) } }
            SelectionContainer(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
        }
    }
}

@Composable
fun AboutScreen(a: MainActivity) {
    val lic = remember { try { a.assets.open("licenses/THIRD_PARTY.txt").bufferedReader().readText() } catch (e: Exception) { e.toString() } }
    SubScaffold(a, stringResource(R.string.ui_about)) { m ->
        Column(m.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
            Text("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.ui_about_text), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            Text(lic, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
        }
    }
}

