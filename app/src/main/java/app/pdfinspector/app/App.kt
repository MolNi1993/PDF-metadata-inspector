package app.pdfinspector.app

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import app.pdfinspector.BuildConfig
import app.pdfinspector.core.util.Fmt
import app.pdfinspector.core.util.PdfBoxSetup
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.io.File

class App : Application() {
    lateinit var settings: Settings

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        // UI language after installation, see DEFAULT_LANG in app/build.gradle.kts
        if (!settings.languageInitialized) {
            settings.language = BuildConfig.DEFAULT_LANG; settings.languageInitialized = true
            // the GitHub edition asks for the language on the first start
            settings.languageChosen = !BuildConfig.FIRST_RUN_LANGUAGE_PICKER
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(BuildConfig.DEFAULT_LANG))
        }
        Fmt.useLanguage(settings.language)
        DebugLog.init(this, settings)
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> DebugLog.crash(e); prev?.uncaughtException(t, e) }
        try { PDFBoxResourceLoader.init(this) } catch (e: Exception) { DebugLog.e("PDFBox init", e) }
        PdfBoxSetup.folder = File(cacheDir, "work").apply { mkdirs(); listFiles()?.forEach { it.delete() } } // leftovers of a crash
        JobManager.init(this, settings)
        InspectorService.ensureChannel(this)
        DebugLog.d("App started, language=${settings.language}, files=${settings.files.size}, edition=${BuildConfig.FLAVOR}")
    }
}
