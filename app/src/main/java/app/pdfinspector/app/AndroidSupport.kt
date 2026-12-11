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
import android.text.TextPaint
import app.pdfinspector.R
import app.pdfinspector.core.crypto.Pki
import app.pdfinspector.core.crypto.TrustSource
import app.pdfinspector.core.export.L10n
import app.pdfinspector.core.export.RGroup
import app.pdfinspector.core.export.RReport
import app.pdfinspector.core.model.Level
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
}

class AndroidL10n(private val ctx: Context) : L10n {
    override fun appName(): String = ctx.getString(R.string.app_name)
    override fun t(key: String, args: List<String>): String {
        val id = LabelMap.ids[key] ?: return if (args.isEmpty()) key else "$key(${args.joinToString("|")})"
        return try { if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args.toTypedArray()) } catch (_: Exception) { ctx.getString(id) }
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

    fun write(r: RReport, out: OutputStream, l: L10n, rtl: Boolean) {
        val doc = PdfDocument()
        var pageNo = 0
        var page: PdfDocument.Page? = null
        var y = 0f
        val width = W - 2 * M
        val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 8.5f; color = Color.rgb(25, 25, 25) }
        val small = TextPaint(body).apply { textSize = 7.5f; color = Color.rgb(90, 90, 90) }
        val mono = TextPaint(body).apply { typeface = Typeface.MONOSPACE; textSize = 7.5f }
        val h1 = TextPaint(body).apply { textSize = 18f; typeface = Typeface.DEFAULT_BOLD; color = Color.rgb(20, 50, 100) }
        val h2 = TextPaint(body).apply { textSize = 13f; typeface = Typeface.DEFAULT_BOLD; color = Color.rgb(20, 50, 100) }
        val h3 = TextPaint(body).apply { textSize = 10f; typeface = Typeface.DEFAULT_BOLD; color = Color.rgb(40, 40, 40) }
        val labelP = TextPaint(body).apply { typeface = Typeface.DEFAULT_BOLD }
        val footer = TextPaint(small)
        val align = if (rtl) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL

        fun newPage() {
            page?.let { p ->
                val c = p.canvas
                c.drawText("${r.title} · ${r.fileName} · $pageNo", M.toFloat(), (H - 20).toFloat(), footer)
                doc.finishPage(p)
            }
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
            y = M.toFloat()
        }
        fun layout(text: String, p: TextPaint, w: Int): StaticLayout =
            StaticLayout.Builder.obtain(text, 0, text.length, p, w).setAlignment(align).setIncludePad(false).setLineSpacing(0f, 1.05f).build()
        fun draw(sl: StaticLayout, x: Float) {
            if (y + sl.height > H - M - 10) newPage()
            val c = page!!.canvas
            c.save(); c.translate(x, y); sl.draw(c); c.restore()
            y += sl.height
        }
        fun para(text: String, p: TextPaint, indent: Int = 0, before: Float = 0f) {
            if (text.isEmpty()) return
            y += before
            // split very long texts into chunks so a single layout never exceeds a page
            text.chunked(3000).forEach { chunk -> draw(layout(chunk, p, width - indent), (M + indent).toFloat()) }
        }
        fun levelColor(lv: Level) = when (lv) { Level.OK -> Color.rgb(46, 125, 50); Level.WARN -> Color.rgb(200, 120, 0); Level.ERROR -> Color.rgb(198, 40, 40); Level.HIGHLIGHT -> Color.rgb(25, 90, 180); Level.MUTED -> Color.rgb(140, 140, 140); else -> Color.rgb(25, 25, 25) }

        fun group(g: RGroup, depth: Int) {
            val ind = minOf(depth, 4) * 10
            if (g.title.isNotEmpty()) para(g.title, if (depth == 0) h3 else TextPaint(h3).apply { textSize = 9f }, ind, 6f)
            g.note?.let { para(it, small, ind) }
            for (e in g.entries) {
                val lp = TextPaint(labelP).apply { color = levelColor(e.level) }
                val label = e.label.ifEmpty { e.key ?: "" } + (e.key?.takeIf { it != e.label && e.label.isNotEmpty() }?.let { "  [$it]" } ?: "")
                val labelW = (width - ind) * 38 / 100
                val left = layout(label, lp, labelW)
                val valuePaint = if (e.value.length > 50 && !e.value.contains(' ')) mono else body
                val right = layout(e.value.ifEmpty { "—" }, valuePaint, width - ind - labelW - 8)
                val hgt = maxOf(left.height, right.height)
                if (y + hgt > H - M - 10) newPage()
                val c = page!!.canvas
                val xL = if (rtl) (M + width - labelW).toFloat() else (M + ind).toFloat()
                val xR = if (rtl) (M + ind).toFloat() else (M + ind + labelW + 8).toFloat()
                c.save(); c.translate(xL, y); left.draw(c); c.restore()
                c.save(); c.translate(xR, y); right.draw(c); c.restore()
                y += hgt + 1.5f
                e.raw?.let { para(l.t("l_raw_value") + ": " + it, small, ind + labelW + 8) }
                e.notes.forEach { n -> para("→ $n", small, ind + labelW + 8) }
            }
            g.groups.forEach { group(it, depth + 1) }
        }

        newPage()
        para(r.title, h1)
        y += 4
        r.meta.forEach { (k, v) -> para("$k: $v", small) }
        for (s in r.sections) {
            if (y > H * 0.75f) newPage()
            para(s.title, h2, 0, 12f)
            page!!.canvas.drawLine(M.toFloat(), y + 2, (W - M).toFloat(), y + 2, Paint().apply { color = Color.rgb(180, 190, 210); strokeWidth = 0.8f })
            y += 6
            s.groups.forEach { group(it, 0) }
        }
        page?.let { p -> p.canvas.drawText("${r.title} · ${r.fileName} · $pageNo", M.toFloat(), (H - 20).toFloat(), footer); doc.finishPage(p) }
        doc.writeTo(out)
        doc.close()
    }
}

/** Image extraction without re-encoding (JPEG/JPEG 2000/JBIG2 raw); others decoded to PNG. */
object ImageExtractor {
    fun extract(ctx: Context, src: java.io.File, target: OutputTarget, baseName: String, log: (String) -> Unit, progress: (Int, Int) -> Unit): Int {
        var n = 0
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(src).use { doc ->
            val objs = doc.document.objects.filter { o -> (try { o.getObject() } catch (_: Exception) { null } as? com.tom_roush.pdfbox.cos.COSStream)?.getCOSName(com.tom_roush.pdfbox.cos.COSName.SUBTYPE) == com.tom_roush.pdfbox.cos.COSName.IMAGE }
            objs.forEachIndexed { i, o ->
                progress(i, objs.size)
                val s = o.getObject() as com.tom_roush.pdfbox.cos.COSStream
                val filters = com.tom_roush.pdfbox.pdmodel.common.PDStream(s).filters?.map { it.name } ?: emptyList()
                val name = "${baseName}_obj${o.objectNumber}"
                try {
                    when (filters.lastOrNull()) {
                        "DCTDecode", "DCT", "JPXDecode", "JBIG2Decode" -> {
                            val ext = when (filters.last()) { "JPXDecode" -> "jp2"; "JBIG2Decode" -> "jb2"; else -> "jpg" }
                            val bytes = com.tom_roush.pdfbox.pdmodel.common.PDStream(s).createInputStream(listOf("DCTDecode", "DCT", "JPXDecode", "JBIG2Decode")).use { it.readBytes() }
                            FileAccess.write(ctx, target, "$name.$ext", if (ext == "jpg") "image/jpeg" else "application/octet-stream") { it.write(bytes) }
                        }
                        else -> {
                            val img = com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject(com.tom_roush.pdfbox.pdmodel.common.PDStream(s), null)
                            val bmp: Bitmap = img.image ?: throw IllegalStateException("decode")
                            FileAccess.write(ctx, target, "$name.png", "image/png") { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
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
