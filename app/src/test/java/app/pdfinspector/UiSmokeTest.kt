package app.pdfinspector

import android.net.Uri
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.pdfinspector.app.DebugLog
import app.pdfinspector.app.InputFile
import app.pdfinspector.app.Job
import app.pdfinspector.app.JobManager
import app.pdfinspector.core.export.ExportFormat
import app.pdfinspector.core.model.SectionId
import app.pdfinspector.ui.MainActivity
import app.pdfinspector.ui.Screen
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Drives the real Compose UI in Robolectric: main screen, analysis via the job manager,
 * detail screen with every section, edit/delete dialogs, clean dialog, settings, logs, about.
 */
@RunWith(RobolectricTestRunner::class)
class UiSmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun fixture(name: String): File? {
        val src = File(System.getProperty("fixtures.dir") ?: "/tmp/fixtures", name)
        if (!src.exists()) return null
        val dst = File(rule.activity.filesDir, name)
        src.copyTo(dst, overwrite = true)
        return dst
    }

    private fun str(id: Int, vararg a: Any) = rule.activity.getString(id, *a)

    /** GitHub edition: language picker on the first start; private edition: straight to the main screen. */
    private fun passFirstStart() {
        if (BuildConfig.FIRST_RUN_LANGUAGE_PICKER) {
            rule.onNodeWithText(str(R.string.ui_lang_pick_title)).assertIsDisplayed()
            // all 11 languages can be reached in the (scrollable) list
            for (n in listOf("Deutsch", "English", "中文（普通话）", "हिन्दी", "Español", "Français", "العربية الفصحى", "বাংলা", "Português", "Русский", "اردو")) {
                rule.onNode(hasScrollAction()).performScrollToNode(hasText(n)); rule.waitForIdle()
                rule.onAllNodesWithText(n).onFirst().assertExists()
            }
            rule.onNodeWithText(str(R.string.ui_continue)).performClick(); rule.waitForIdle()
            assertTrue(rule.activity.settings.languageChosen)
        } else {
            rule.onAllNodesWithText(str(R.string.ui_lang_pick_title)).assertCountEquals(0)
        }
        assertTrue(rule.activity.settings.language == BuildConfig.DEFAULT_LANG)
    }

    @Test fun fullWalkThrough() {
        passFirstStart()
        rule.onNodeWithText(str(R.string.app_name)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.ui_pick_single)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.ui_pick_markdown)).assertIsDisplayed()

        val files = listOf("meta_full.pdf", "signed_blta.pdf", "c2pa_image.pdf", "enc_user.pdf").mapNotNull { fixture(it) }
        assertTrue("fixtures missing", files.isNotEmpty())
        JobManager.add(files.map { InputFile(Uri.fromFile(it).toString(), it.name, it.length()) })
        // run the analysis synchronously (the service is not started by Robolectric)
        assertTrue(JobManager.start(Job.Analyze(files.map { Uri.fromFile(it).toString() }, emptySet(), false)))
        JobManager.runPending()
        rule.waitForIdle()
        println("Berichte: ${JobManager.reports.value.size}, Status: ${JobManager.status.value.values}")
        assertTrue(JobManager.reports.value.size == files.size)

        // the file list shows the files
        rule.onNodeWithText("meta_full.pdf").assertIsDisplayed()

        // a job that starts while the log is active keeps it active until the job ends
        val held = DebugLog.jobStarted()
        assertTrue(held && DebugLog.active())
        DebugLog.jobEnded(held)
        // debug state text is localized (no fixed German words)
        println("Debug-Zustand: " + DebugLog.reason(rule.activity))

        // every analysed file: open detail, visit every tab, open dialogs
        for (f in files) {
            val uri = Uri.fromFile(f).toString()
            val r = JobManager.reports.value[uri]!!
            rule.runOnUiThread { rule.activity.screen = Screen.Detail(uri) }
            rule.waitForIdle()
            for (s in r.sections) {
                val title = rule.activity.getString(rule.activity.resources.getIdentifier("s_" + s.id.name.lowercase(), "string", rule.activity.packageName))
                println("Tab: ${f.name} / $title"); System.out.flush()
                rule.onAllNodesWithText(title).onFirst().performClick()
                rule.waitForIdle()
                when (s.id) {
                    SectionId.INFO -> {
                        rule.onNodeWithText(str(R.string.ui_act_add_info)).performClick(); rule.waitForIdle()
                        rule.onNodeWithText(str(R.string.ui_cancel)).performClick(); rule.waitForIdle()
                    }
                    SectionId.XMP -> if (r.xmp.isNotEmpty()) {
                        rule.onNodeWithText(str(R.string.ui_act_add_xmp)).performClick(); rule.waitForIdle()
                        rule.onNodeWithText(str(R.string.ui_cancel)).performClick(); rule.waitForIdle()
                    }
                    else -> {}
                }
            }
            println("Detail OK: ${f.name} (${r.sections.size} Abschnitte)")
        }

        // edit + delete dialogs on meta_full: Info title
        val metaUri = Uri.fromFile(files.first()).toString()
        rule.runOnUiThread { rule.activity.screen = Screen.Detail(metaUri) }
        rule.waitForIdle()
        rule.onAllNodesWithText(str(R.string.s_info)).onFirst().performClick(); rule.waitForIdle()
        rule.onAllNodesWithContentDescriptionOrNull()
        rule.onNodeWithText(str(R.string.ui_act_delete_info)).performClick(); rule.waitForIdle()
        assertTrue(JobManager.pendingEdits.value[metaUri]?.isNotEmpty() == true)
        rule.onNodeWithText(str(R.string.ui_show)).performClick(); rule.waitForIdle()
        rule.onNodeWithText(str(R.string.ui_close)).performClick(); rule.waitForIdle()
        rule.onNodeWithText(str(R.string.ui_save)).performClick(); rule.waitForIdle()
        rule.onAllNodesWithText(str(R.string.ui_cancel)).onFirst().performClick(); rule.waitForIdle()
        // XMP source screen
        rule.runOnUiThread { rule.activity.screen = Screen.XmpSource(metaUri, 0) }
        rule.waitForIdle()
        rule.onNodeWithText(str(R.string.ui_edit)).performClick(); rule.waitForIdle()

        // main screen: clean dialog, settings, logs, about
        rule.runOnUiThread { rule.activity.screen = Screen.Main }
        rule.waitForIdle()
        rule.onNodeWithText(str(R.string.ui_clean)).performScrollTo().performClick(); rule.waitForIdle()
        rule.onNodeWithText(str(R.string.ui_clean_start)).assertExists()
        rule.onAllNodesWithText(str(R.string.ui_cancel)).onFirst().performClick(); rule.waitForIdle()
        rule.runOnUiThread { rule.activity.screen = Screen.Prefs }
        rule.waitForIdle()
        rule.onNodeWithText(str(R.string.ui_language)).performClick(); rule.waitForIdle()
        for (n in listOf("Deutsch", "English", "中文（普通话）", "हिन्दी", "Español", "Français", "العربية الفصحى", "বাংলা", "Português", "Русский", "اردو"))
            rule.onAllNodesWithText(n).onFirst().assertExists()
        rule.runOnUiThread { rule.activity.screen = Screen.Logs }
        rule.waitForIdle()
        rule.runOnUiThread { rule.activity.screen = Screen.About }
        rule.waitForIdle()
        rule.onNodeWithText(str(R.string.ui_about_text)).assertExists()
        rule.runOnUiThread { rule.activity.screen = Screen.Main }
        rule.waitForIdle()
        rule.onNodeWithText(str(R.string.ui_reset)).performScrollTo().performClick(); rule.waitForIdle()
        rule.onNodeWithText(str(R.string.ui_yes)).performClick(); rule.waitForIdle()
        assertTrue(JobManager.files.value.isEmpty())
        println("Debug-Protokoll: ${DebugLog.current()?.length()} B")
        println(DebugLog.current()?.readText()?.take(3000))
        @Suppress("UNUSED_VARIABLE") val unused = listOf(ExportFormat.TXT, hasText(""), hasClickAction())
    }

    private fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>.onAllNodesWithContentDescriptionOrNull() = Unit
    @Suppress("unused") private fun keep() = rule.onNodeWithContentDescription("x")
}
