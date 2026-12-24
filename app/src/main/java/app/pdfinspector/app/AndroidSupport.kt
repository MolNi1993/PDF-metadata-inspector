package app.pdfinspector.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.view.View
import app.pdfinspector.R
import app.pdfinspector.core.crypto.Pki
import app.pdfinspector.core.crypto.TrustSource
import app.pdfinspector.core.export.L10n
import app.pdfinspector.core.export.REntry
import app.pdfinspector.core.export.RGroup
import app.pdfinspector.core.export.RReport
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.util.PdfBoxSetup
import java.io.OutputStream
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Locale

object Localized {
    fun locale(tag: String): Locale = Locale.forLanguageTag(tag)

    /** Context whose resources use the app language (also for services on Android 11/12). */
    fun context(ctx: Context, tag: String): Context {
        val cfg = Configuration(ctx.resources.configuration)
        cfg.setLocale(locale(tag))
        cfg.setLayoutDirection(locale(tag))
        return ctx.createConfigurationContext(cfg)
    }

    fun isRtl(tag: String) = tag == "ar" || tag == "ur"

    /** File names and values keep their own reading direction inside Arabic and Urdu texts; for display only. */
    fun iso(s: String) = "\u2068$s\u2069"
}

/**
 * Texts in the language of [ctx]. [isolate]: in Arabic and Urdu, inserted values keep their own reading direction
 * (for screen and PDF, not for data).
 */
class AndroidL10n(private val ctx: Context, isolate: Boolean = false) : L10n {
    private val mark = isolate && ctx.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
    override fun appName(): String = ctx.getString(R.string.app_name)
    fun value(s: String) = if (mark) Localized.iso(s) else s
    override fun t(key: String, args: List<String>): String {
        val id = LabelMap.ids[key] ?: return if (args.isEmpty()) key else "$key(${args.joinToString("|")})"
        val a = if (mark && key != "m_raw") args.map(::value) else args
        return try { if (a.isEmpty()) ctx.getString(id) else ctx.getString(id, *a.toTypedArray()) } catch (_: Exception) { ctx.getString(id) }
    }
}

/** Trust anchors: bundled C2PA lists + Android system CA store (offline). */
class AndroidTrust(private val ctx: Context) : TrustSource {
    private val cache = HashMap<String, List<X509Certificate>>()
    @Synchronized override fun anchors(kind: String): List<X509Certificate> = cache.getOrPut(kind) {
        try {
            when (kind) {
                "c2pa" -> Pki.pemCerts(ctx.assets.open("trust/C2PA-TRUST-LIST.pem").bufferedReader().readText())
                "c2pa-tsa" -> Pki.pemCerts(ctx.assets.open("trust/C2PA-TSA-TRUST-LIST.pem").bufferedReader().readText())
                "system" -> {
                    val ks = KeyStore.getInstance("AndroidCAStore"); ks.load(null)
                    ks.aliases().toList().mapNotNull { ks.getCertificate(it) as? X509Certificate }
                }
                else -> emptyList()
            }
        } catch (e: Exception) { DebugLog.e("trust $kind", e); emptyList() }
    }
}

/** PDF report via Android's PdfDocument (system fonts → every script incl. RTL works). */
object PdfReportWriter {
    private const val W = 595; private const val H = 842; private const val M = 40
    private const val BOTTOM = H - M - 10
    /** Longer texts are drawn in pieces, so they continue on the next page. */
    private const val MAX_LINES = 12

    fun write(r: RReport, out: OutputStream, l: AndroidL10n, rtl: Boolean) {
        val doc = PdfDocument()
        try { Writer(doc, r, l, rtl).run(); doc.writeTo(out) } finally { doc.close() }
    }

    private fun levelColor(lv: Level) = when (lv) {
        Level.OK -> Color.rgb(46, 125, 50); Level.WARN -> Color.rgb(200, 120, 0); Level.ERROR -> Color.rgb(198, 40, 40)
        Level.HIGHLIGHT -> Color.rgb(25, 90, 180); Level.MUTED -> Color.rgb(140, 140, 140); else -> Color.rgb(25, 25, 25)
    }

    private class Writer(private val doc: PdfDocument, private val r: RReport, private val l: AndroidL10n, private val rtl: Boolean) {
        private val width = W - 2 * M
        private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 8.5f; color = Color.rgb(25, 25, 25) }
        private val small = TextPaint(body).apply { textSize = 7.5f; color = Color.rgb(90, 90, 90) }
        private val mono = TextPaint(body).apply { typeface = Typeface.MONOSPACE; textSize = 7.5f }
        private val bold = TextPaint(body).apply { typeface = Typeface.DEFAULT_BOLD }
        private val h1 = TextPaint(bold).apply { textSize = 18f; color = Color.rgb(20, 50, 100) }
        private val h2 = TextPaint(bold).apply { textSize = 13f; color = Color.rgb(20, 50, 100) }
        private val h3 = TextPaint(bold).apply { textSize = 10f; color = Color.rgb(40, 40, 40) }
        private val h4 = TextPaint(h3).apply { textSize = 9f }
        private val rule = Paint().apply { color = Color.rgb(180, 190, 210); strokeWidth = 0.8f }
        private val footer = TextPaint(small).apply { if (rtl) textAlign = Paint.Align.RIGHT }

        private var pageNo = 0
        private var page: PdfDocument.Page? = null
        private var y = 0f

        fun run() {
            newPage()
            para(r.title, h1)
            y += 4
            r.meta.forEach { (k, v) -> para("$k: " + l.value(v), small) }
            for (s in r.sections) {
                if (y > H * 0.75f) newPage()
                para(s.title, h2, before = 12f)
                page!!.canvas.drawLine(M.toFloat(), y + 2, (W - M).toFloat(), y + 2, rule)
                y += 6
                s.groups.forEach { group(it, 0) }
            }
            finishPage()
        }

        private fun finishPage() {
            val p = page ?: return
            p.canvas.drawText("${r.title} · ${r.fileName} · $pageNo", (if (rtl) W - M else M).toFloat(), (H - 20).toFloat(), footer)
            doc.finishPage(p)
            page = null
        }

        private fun newPage() {
            finishPage()
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
            y = M.toFloat()
        }

        private fun layout(text: String, p: TextPaint, w: Int): StaticLayout {
            // Arabic and Urdu reports start every line at the right margin, Latin values too
            val opposite = rtl && !TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(text, 0, text.length)
            return StaticLayout.Builder.obtain(text, 0, text.length, p, w)
                .setAlignment(if (opposite) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false).setLineSpacing(0f, 1.05f).build()
        }

        private fun pieces(text: String, p: TextPaint, w: Int): List<StaticLayout> =
            (if (rtl) text.split('\n') else listOf(text)).flatMap { t ->
                val all = layout(t, p, w)
                if (all.lineCount <= MAX_LINES) listOf(all)
                else (0 until all.lineCount step MAX_LINES).map { a ->
                    layout(t.substring(all.getLineStart(a), all.getLineEnd(minOf(a + MAX_LINES, all.lineCount) - 1)).removeSuffix("\n"), p, w)
                }
            }

        private fun draw(sl: StaticLayout, x: Int) {
            val c = page!!.canvas
            c.save(); c.translate(x.toFloat(), y); sl.draw(c); c.restore()
        }

        private fun para(text: String, p: TextPaint, indent: Int = 0, before: Float = 0f) {
            if (text.isEmpty()) return
            y += before
            for (sl in pieces(text, p, width - indent)) {
                if (y + sl.height > BOTTOM) newPage()
                draw(sl, if (rtl) M else M + indent)
                y += sl.height
            }
        }

        private fun group(g: RGroup, depth: Int) {
            val ind = minOf(depth, 4) * 10
            if (g.title.isNotEmpty()) para(g.title, if (depth == 0) h3 else h4, ind, 6f)
            g.note?.let { para(it, small, ind) }
            g.entries.forEach { entry(it, ind) }
            g.groups.forEach { group(it, depth + 1) }
        }

        /** Label and value side by side; long ones go on together on the next page. */
        private fun entry(e: REntry, ind: Int) {
            val label = e.label.ifEmpty { e.key.orEmpty() } + e.key?.takeIf { it != e.label && e.label.isNotEmpty() }?.let { "  " + l.value("[$it]") }.orEmpty()
            val labelW = (width - ind) * 38 / 100
            val valueW = width - ind - labelW - 8
            val left = pieces(label, TextPaint(bold).apply { color = levelColor(e.level) }, labelW)
            val right = pieces(e.value.ifEmpty { "—" }, if (e.value.length > 50 && ' ' !in e.value) mono else body, valueW)
            for (i in 0 until maxOf(left.size, right.size)) {
                val a = left.getOrNull(i); val b = right.getOrNull(i)
                val height = maxOf(a?.height ?: 0, b?.height ?: 0)
                if (y + height > BOTTOM) newPage()
                a?.let { draw(it, if (rtl) W - M - ind - labelW else M + ind) }
                b?.let { draw(it, if (rtl) M else M + ind + labelW + 8) }
                y += height
            }
            y += 1.5f
            e.raw?.let { para(l.t("l_raw_value") + ": " + l.value(it), small, ind + labelW + 8) }
            e.notes.forEach { n -> para("→ $n", small, ind + labelW + 8) }
        }
    }
}

/** Image extraction without re-encoding (JPEG/JPEG 2000/JBIG2 raw); others decoded to PNG. */
object ImageExtractor {
    /** [folder] is only created when there is a first image. Returns the number of written files. */
    fun extract(ctx: Context, src: java.io.File, folder: () -> OutputTarget, sourceName: String, log: (String) -> Unit, progress: (Int, Int) -> Unit): Int {
        var n = 0
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(src, "", PdfBoxSetup.setting()).use { doc ->
            val objs = doc.document.objects.filter { o -> (try { o.getObject() } catch (_: Exception) { null } as? com.tom_roush.pdfbox.cos.COSStream)?.getCOSName(com.tom_roush.pdfbox.cos.COSName.SUBTYPE) == com.tom_roush.pdfbox.cos.COSName.IMAGE }
            objs.forEachIndexed { i, o ->
                progress(i, objs.size)
                val s = o.getObject() as com.tom_roush.pdfbox.cos.COSStream
                val filters = com.tom_roush.pdfbox.pdmodel.common.PDStream(s).filters?.map { it.name } ?: emptyList()
                val name = FileAccess.outputName(sourceName, "obj${o.objectNumber}", "")
                try {
                    when (filters.lastOrNull()) {
                        "DCTDecode", "DCT", "JPXDecode", "JBIG2Decode" -> {
                            val ext = when (filters.last()) { "JPXDecode" -> "jp2"; "JBIG2Decode" -> "jb2"; else -> "jpg" }
                            val bytes = com.tom_roush.pdfbox.pdmodel.common.PDStream(s).createInputStream(listOf("DCTDecode", "DCT", "JPXDecode", "JBIG2Decode")).use { it.readBytes() }
                            FileAccess.write(ctx, folder(), name + ext, if (ext == "jpg") "image/jpeg" else "application/octet-stream") { it.write(bytes) }
                        }
                        else -> {
                            val img = com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject(com.tom_roush.pdfbox.pdmodel.common.PDStream(s), null)
                            val bmp: Bitmap = img.image ?: throw IllegalStateException("decode")
                            FileAccess.write(ctx, folder(), name + "png", "image/png") { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            bmp.recycle()
                        }
                    }
                    n++
                } catch (e: Exception) { log("Image ${o.objectNumber}: $e") }
            }
        }
        return n
    }
}
