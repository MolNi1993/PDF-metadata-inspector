package app.pdfinspector.core.util

import com.tom_roush.fontbox.FontBoxFont
import com.tom_roush.fontbox.ttf.TTFParser
import com.tom_roush.fontbox.ttf.TrueTypeFont
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.font.CIDFontMapping
import com.tom_roush.pdfbox.pdmodel.font.FontMapper
import com.tom_roush.pdfbox.pdmodel.font.FontMappers
import com.tom_roush.pdfbox.pdmodel.font.FontMapping
import com.tom_roush.pdfbox.pdmodel.font.PDCIDSystemInfo
import com.tom_roush.pdfbox.pdmodel.font.PDFontDescriptor
import java.io.File

/** Settings for PDFBox; every PDF is opened with [setting]. */
object PdfBoxSetup {
    /** Folder for temporary files. */
    @Volatile var folder: File? = null

    init { FontMappers.set(NoFontSearch) }

    /** Large PDFs are kept partly on disk. */
    fun setting(): MemoryUsageSetting = MemoryUsageSetting.setupMixed(96L * 1024 * 1024).setTempDir(folder)

    /**
     * Reading text needs some font in place of those that are missing in a PDF, but its shapes do not matter.
     * PDFBox would read all fonts of the device for that after each start; one font is enough.
     */
    private object NoFontSearch : FontMapper {
        private val font: TrueTypeFont by lazy {
            PDFBoxResourceLoader.getStream("com/tom_roush/pdfbox/resources/ttf/LiberationSans-Regular.ttf").use { TTFParser().parse(it) }
        }

        override fun getTrueTypeFont(baseFont: String?, descriptor: PDFontDescriptor?) = FontMapping(font, true)
        override fun getFontBoxFont(baseFont: String?, descriptor: PDFontDescriptor?) = FontMapping<FontBoxFont>(font, true)
        override fun getCIDFont(baseFont: String?, descriptor: PDFontDescriptor?, info: PDCIDSystemInfo?) = CIDFontMapping(null, font, true)
    }
}
