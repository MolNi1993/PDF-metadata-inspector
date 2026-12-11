package app.pdfinspector.core.analysis

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import app.pdfinspector.core.c2pa.C2paResult
import app.pdfinspector.core.crypto.TrustSource
import app.pdfinspector.core.model.EditState
import app.pdfinspector.core.model.FsFacts
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.model.GroupBuilder
import app.pdfinspector.core.model.ImageRef
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.model.Msg
import app.pdfinspector.core.model.Report
import app.pdfinspector.core.model.Section
import app.pdfinspector.core.model.SectionId
import app.pdfinspector.core.model.XmpPacket
import app.pdfinspector.core.util.ByteSource
import app.pdfinspector.core.util.Fmt
import app.pdfinspector.core.util.MultiHash
import java.io.File
import java.util.concurrent.CancellationException

class Cancelled : CancellationException("cancelled")

/** Shared state of one analysis run. */
class Ctx(
    val file: File,
    val src: ByteSource,
    val fs: FsFacts,
    val trust: TrustSource?,
    val log: (String) -> Unit,
    private val progressCb: (Float, String) -> Unit,
    val cancelled: () -> Boolean,
) {
    lateinit var doc: PDDocument
    var hashes: MultiHash.Result? = null
    val problems = ArrayList<Pair<Msg, Level>>()
    val xmp = ArrayList<XmpPacket>()
    val images = ArrayList<ImageRef>()
    val c2pa = C2paResult()
    var edit = EditState()
    var docXmpFacts = XmpFacts()
    private val summaryEntries = ArrayList<Pair<Int, app.pdfinspector.core.model.Entry>>()
    fun sum(order: Int, e: app.pdfinspector.core.model.Entry) { synchronized(summaryEntries) { summaryEntries.add(order to e) } }
    fun summaryGroup(): Group = GroupBuilder(Msg("g_summary")).apply { summaryEntries.sortedBy { it.first }.forEach { add(it.second) } }.build()

    fun progress(f: Float, what: String) { progressCb(f.coerceIn(0f, 1f), what) }
    fun check() { if (cancelled()) throw Cancelled() }
    fun problem(m: Msg, l: Level = Level.WARN) { problems.add(m to l) }

    /** Run [block], recording any failure as a problem instead of aborting the whole analysis. */
    inline fun <T> safe(what: String, block: () -> T): T? = try { block() } catch (c: Cancelled) { throw c } catch (e: Throwable) {
        log("FEHLER in $what: ${e.stackTraceToString().take(3000)}")
        problem(Msg("m_section_error", what, e.javaClass.simpleName + ": " + (e.message ?: "")), Level.ERROR)
        null
    }
}

/** Facts from the document-level XMP that other sections reuse. */
data class XmpFacts(
    val props: Map<String, String> = emptyMap(),   // "prefix:name" (top-level simple) → value, plus "ns|name"
    val provenance: String? = null,
)

object PdfAnalyzer {
    const val FORMAT = 1

    fun analyze(
        file: File, fs: FsFacts, trust: TrustSource?, appVersion: String,
        log: (String) -> Unit = {}, progress: (Float, String) -> Unit = { _, _ -> }, cancelled: () -> Boolean = { false },
    ): Report {
        val t0 = System.currentTimeMillis()
        val src = ByteSource.FileSrc(file)
        src.use {
            val ctx = Ctx(file, src, fs, trust, log, progress, cancelled)
            // 1) hashes over the raw file (0 … 30 %)
            ctx.progress(0f, "hash")
            ctx.hashes = file.inputStream().buffered(1 shl 17).use { ins ->
                MultiHash.of(ins, src.size) { done -> ctx.progress(0.30f * done / maxOf(1L, src.size), "hash"); if (ctx.cancelled()) throw Cancelled() }
            }
            log("Hashes: SHA-256 ${ctx.hashes?.sha256}")

            // header check
            val head = src.readFully(0, minOf(src.size, 2048L).toInt())
            val headerIdx = app.pdfinspector.core.util.Bytes.indexOf(head, "%PDF-".toByteArray())
            val fsSection = Section(SectionId.FILESYSTEM, listOf(FsSection.build(fs, src.size)))

            // 2) open with PDFBox (30 … 38 %)
            ctx.progress(0.31f, "open")
            val doc = try {
                PDDocument.load(file, "", MemoryUsageSetting.setupMixed(96L * 1024 * 1024))
            } catch (e: InvalidPasswordException) {
                log("Password protected: $e")
                return failed(ctx, fs, src.size, Msg("m_password"), fsSection, headerIdx, appVersion, t0)
            } catch (e: Throwable) {
                log("PDF nicht lesbar: ${e.stackTraceToString().take(2000)}")
                return failed(ctx, fs, src.size, Msg("m_not_pdf", e.javaClass.simpleName + ": " + (e.message ?: "")), fsSection, headerIdx, appVersion, t0)
            }
            doc.use { d ->
                ctx.doc = d
                ctx.progress(0.38f, "info")
                val xmpSection = ctx.safe("XMP") { XmpSection.build(ctx) }               // first: provides facts
                ctx.progress(0.42f, "info")
                val info = ctx.safe("Info") { InfoSection.build(ctx) }
                ctx.progress(0.45f, "general")
                val general = ctx.safe("General") { GeneralSection.build(ctx, head, headerIdx) }
                ctx.progress(0.62f, "signatures")
                val sigs = ctx.safe("Signatures") { SignatureSection.build(ctx) }
                ctx.progress(0.72f, "c2pa")
                val c2pa = ctx.safe("C2PA") { C2paSection.build(ctx) }
                ctx.progress(0.82f, "images")
                val images = ctx.safe("Images") { ImageSection.build(ctx) }
                ctx.progress(0.98f, "summary")

                val sections = ArrayList<Section>()
                sections.add(Section(SectionId.SUMMARY, listOf(ctx.summaryGroup())))
                info?.let { sections.add(Section(SectionId.INFO, it)) }
                general?.let { sections.add(Section(SectionId.GENERAL, it)) }
                sections.add(fsSection)
                xmpSection?.let { sections.add(Section(SectionId.XMP, it)) }
                c2pa?.let { sections.add(Section(SectionId.C2PA, it)) }
                sigs?.let { sections.add(Section(SectionId.SIGNATURES, it)) }
                images?.let { sections.add(Section(SectionId.IMAGES, it)) }
                if (ctx.problems.isNotEmpty()) sections.add(Section(SectionId.PROBLEMS, listOf(problemsGroup(ctx))))
                ctx.progress(1f, "done")
                return Report(
                    formatVersion = FORMAT, appVersion = appVersion, fs = fs.copy(size = src.size), analyzedAt = System.currentTimeMillis(),
                    durationMs = System.currentTimeMillis() - t0, opened = true, sections = sections, xmp = ctx.xmp.toList(),
                    images = ctx.images.toList(), edit = ctx.edit, sha256 = ctx.hashes?.sha256,
                )
            }
        }
    }

    private fun problemsGroup(ctx: Ctx): Group {
        val g = GroupBuilder(Msg("g_problems"))
        ctx.problems.forEach { (m, l) -> g.add(app.pdfinspector.core.model.Entry(valueMsg = m, level = l)) }
        return g.build()
    }

    private fun failed(ctx: Ctx, fs: FsFacts, size: Long, err: Msg, fsSection: Section, headerIdx: Int, appVersion: String, t0: Long): Report {
        val g = GroupBuilder(Msg("g_summary"))
        g.km("l_status", err, level = Level.ERROR)
        g.kv("l_file_size", Fmt.size(size))
        g.km("l_pdf_header", if (headerIdx >= 0) Msg("v_present") else Msg("v_missing"), level = if (headerIdx >= 0) Level.INFO else Level.ERROR)
        val h = ctx.hashes
        val hg = GroupBuilder(Msg("g_hashes"))
        if (h != null) { hg.kv("l_sha256", h.sha256, mono = true); hg.kv("l_sha512", h.sha512, mono = true); hg.kv("l_sha1", h.sha1, mono = true); hg.kv("l_md5", h.md5, mono = true) }
        // a protected file can still carry raw XMP / C2PA → scan raw bytes
        val raw = GroupBuilder(Msg("g_raw_scan"))
        RawScan.run(ctx, raw)
        return Report(FORMAT, appVersion, fs.copy(size = size), System.currentTimeMillis(), System.currentTimeMillis() - t0, false, err,
            listOf(Section(SectionId.SUMMARY, listOf(g.build(), hg.build(), raw.build())), fsSection), ctx.xmp.toList(), emptyList(), EditState(encrypted = true), h?.sha256)
    }
}
