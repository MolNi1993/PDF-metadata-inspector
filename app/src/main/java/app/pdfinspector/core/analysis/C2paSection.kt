package app.pdfinspector.core.analysis

import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.PDResources
import app.pdfinspector.core.c2pa.C2paAnalyzer
import app.pdfinspector.core.c2pa.DigitalSourceTypes
import app.pdfinspector.core.c2pa.Jumbf
import app.pdfinspector.core.model.Entry
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.model.GroupBuilder
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.model.Msg
import app.pdfinspector.core.util.ByteSource
import app.pdfinspector.core.util.Bytes
import java.util.IdentityHashMap

/** All image XObjects of the document with the pages that use them. */
object ImageWalker {
    data class Img(val stream: COSStream, val objNum: Long, val gen: Int, val pages: MutableSet<Int>)

    val STOP = listOf("DCTDecode", "DCT", "JPXDecode", "CCITTFaxDecode", "CCF", "JBIG2Decode")

    fun collect(ctx: Ctx): List<Img> {
        val doc = ctx.doc
        val byStream = IdentityHashMap<COSStream, Img>()
        val refs = IdentityHashMap<COSStream, Pair<Long, Int>>()
        for (o in doc.document.objects) {
            val b = try { o.getObject() } catch (_: Exception) { null } as? COSStream ?: continue
            refs[b] = o.objectNumber to o.generationNumber
            if (b.getCOSName(COSName.SUBTYPE) == COSName.IMAGE) byStream[b] = Img(b, o.objectNumber, o.generationNumber, sortedSetOf())
        }
        val visited = java.util.Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>()) // resources seen on the current page
        fun walk(res: PDResources?, page: Int, depth: Int) {
            if (res == null || depth > 12 || !visited.add(res.cosObject)) return
            val xo = res.cosObject.getDictionaryObject(COSName.XOBJECT) as? COSDictionary ?: return
            for (n in xo.keySet()) {
                val s = xo.getDictionaryObject(n) as? COSStream ?: continue
                when (s.getCOSName(COSName.SUBTYPE)) {
                    COSName.IMAGE -> {
                        val r = refs[s]
                        byStream.getOrPut(s) { Img(s, r?.first ?: -1, r?.second ?: 0, sortedSetOf()) }.pages.add(page)
                        // soft masks
                        (s.getDictionaryObject(COSName.SMASK) as? COSStream)?.let { m -> refs[m]?.let { rr -> byStream.getOrPut(m) { Img(m, rr.first, rr.second, sortedSetOf()) }.pages.add(page) } }
                    }
                    COSName.FORM -> try { walk(PDFormXObject(s).resources, page, depth + 1) } catch (_: Exception) {}
                }
            }
        }
        doc.pages.forEachIndexed { i, p ->
            ctx.check()
            visited.clear()
            walk(p.resources, i + 1, 0)
            try {
                p.annotations.forEach { a -> a.appearance?.normalAppearance?.appearanceStream?.let { ap -> walk(ap.resources, i + 1, 1) } }
            } catch (_: Exception) {}
        }
        return byStream.values.sortedBy { it.objNum }
    }

    fun rawBytes(img: Img, limit: Long = 256L * 1024 * 1024): ByteArray? = try {
        PDStream(img.stream).createInputStream(STOP).use { it.readBytes() }.takeIf { it.size <= limit }
    } catch (_: Exception) { null }

    fun lastFilter(img: Img): String? = PDStream(img.stream).filters?.lastOrNull()?.name
}

object C2paSection {
    fun build(ctx: Ctx): List<Group> {
        val an = C2paAnalyzer(ctx.trust, ctx.log)
        val res = ctx.c2pa
        val checked = IdentityHashMap<COSStream, Boolean>()
        val search = GroupBuilder(Msg("g_c2pa_search"))

        // 1) associated / embedded files (/AF, /EmbeddedFiles, /FileAttachment)
        val embedded = GeneralSection.collectEmbedded(ctx)
        var afManifest = 0
        for (e in embedded) {
            ctx.check()
            val stream = e.file?.cosObject ?: continue
            checked[stream] = true
            val declared = maxOf(e.file.size.toLong(), e.file.length.toLong())
            val bytes = try {
                if (declared > 64L * 1024 * 1024 && e.relationship != "C2PA_Manifest") {
                    // large attachment: only sniff the beginning (manifest stores are small; images carry them up front)
                    e.file.createInputStream().use { ins -> val b = ByteArray(1 shl 20); var n = 0; while (n < b.size) { val r = ins.read(b, n, b.size - n); if (r <= 0) break; n += r }; b.copyOf(n) }
                } else e.file.toByteArray()
            } catch (_: Exception) { continue }
            val mime = e.file.subtype
            val isC2paMime = mime == "application/c2pa" || mime == "application/x-c2pa-manifest-store"
            if (e.relationship == "C2PA_Manifest") afManifest++
            val found = Jumbf.findIn(bytes)
            for (f in found) {
                // a bare manifest store binds to the PDF itself; a file with an embedded manifest binds to that file
                val asset = when {
                    !Jumbf.looksLikeJumbf(bytes) -> ByteSource.Mem(bytes)
                    e.relationship == "C2PA_Manifest" || isC2paMime -> ctx.src
                    else -> null
                }
                an.analyze(f, Msg("v_c2pa_in_file", e.name, e.relationship ?: "–", mime ?: "–"), asset, res)
            }
            if (found.isEmpty() && (isC2paMime || e.relationship == "C2PA_Manifest")) {
                search.kv("l_c2pa_unreadable", e.name, level = Level.WARN); res.errors++
            }
        }
        search.kv("l_c2pa_af", afManifest.toString(), key = "/AF /AFRelationship /C2PA_Manifest")
        search.kv("l_c2pa_embedded_checked", embedded.size.toString(), key = "/EmbeddedFiles · /FileAttachment")

        // 2) images (JPEG APP11, JPEG 2000 boxes …)
        var imgCount = 0; var imgWith = 0
        for (img in ImageWalker.collect(ctx)) {
            ctx.check()
            checked[img.stream] = true
            imgCount++
            val f = ImageWalker.lastFilter(img)
            if (f !in listOf("DCTDecode", "DCT", "JPXDecode")) continue
            val raw = ImageWalker.rawBytes(img) ?: continue
            val found = Jumbf.findIn(raw)
            if (found.isNotEmpty()) imgWith++
            found.forEach { an.analyze(it, Msg("v_c2pa_in_image", "${img.objNum} ${img.gen} R", GeneralSection.ranges(img.pages.toList()).ifEmpty { "–" }), ByteSource.Mem(raw), res) }
        }
        search.kv("l_c2pa_images_checked", "$imgCount · $imgWith", key = "XObject /Image")

        // 3) fonts and all other streams (time-bounded)
        var fonts = 0; var streams = 0
        val t0 = System.currentTimeMillis()
        for (o in ctx.doc.document.objects) {
            ctx.check()
            if (System.currentTimeMillis() - t0 > 60_000) { search.km("l_note", Msg("m_c2pa_scan_timeout"), level = Level.WARN); break }
            val s = try { o.getObject() } catch (_: Exception) { null } as? COSStream ?: continue
            if (checked.containsKey(s)) continue
            checked[s] = true
            val len = s.getLong(COSName.LENGTH)
            if (len > 32L * 1024 * 1024) continue
            val bytes = try { s.createInputStream().use { it.readBytes() } } catch (_: Exception) { continue }
            streams++
            if (Jumbf.isSfnt(bytes)) fonts++
            if (!Jumbf.isSfnt(bytes) && Bytes.indexOf(bytes, "jumd".toByteArray()) < 0) continue
            val bare = Jumbf.looksLikeJumbf(bytes)
            Jumbf.findIn(bytes).forEach { an.analyze(it, Msg("v_c2pa_in_object", "${o.objectNumber} ${o.generationNumber} R", (s.getCOSName(COSName.TYPE) ?: s.getCOSName(COSName.SUBTYPE))?.name ?: "Stream"), if (bare) null else ByteSource.Mem(bytes), res) }
        }
        search.kv("l_c2pa_streams_checked", "$streams · Fonts $fonts", key = "COSStream")

        // 4) raw file bytes (uncompressed JUMBF anywhere in the file) — only if nothing found yet
        if (res.stores == 0 && ctx.src.size < 64L * 1024 * 1024) {
            val all = ctx.src.readFully(0, ctx.src.size.toInt())
            Jumbf.scan(all).forEach { an.analyze(it, Msg("v_c2pa_in_raw", it.offsetInContainer), ctx.src, res) }
        }
        // 5) remote manifest reference in XMP
        val remote = ctx.docXmpFacts.provenance
        search.add(Entry(label = Msg("l_c2pa_remote"), key = "XMP dcterms:provenance", value = remote, valueMsg = if (remote == null) Msg("v_none") else null,
            extra = if (remote != null) listOf(Msg("m_remote_not_fetched")) else emptyList(), level = if (remote != null) Level.HIGHLIGHT else Level.INFO, mono = remote != null))

        // overview
        val ov = GroupBuilder(Msg("g_c2pa_overview"))
        ov.km("l_c2pa_present", Msg(if (res.stores > 0) "v_yes" else "v_no"), level = if (res.stores > 0) Level.HIGHLIGHT else Level.INFO)
        ov.kv("l_c2pa_store_count", res.stores.toString(), key = "C2PA Manifest Store")
        ov.kv("l_c2pa_manifest_count", res.manifests.toString(), key = "C2PA Manifest")
        res.activeGenerator?.let { ov.kv("l_c2pa_claim_generator", it) }
        res.activeSigner?.let { ov.kv("l_c2pa_signer", it) }
        res.signatureValid?.let { ov.km("l_c2pa_sig_status", Msg(if (it) "v_sig_valid" else "v_sig_invalid"), level = if (it) Level.OK else Level.ERROR) }
        res.trusted?.let { ov.km("l_c2pa_trust", Msg(if (it) "v_trusted" else "v_untrusted"), level = if (it) Level.OK else Level.WARN) }
        if (res.sourceTypes.isNotEmpty()) res.sourceTypes.forEach { ov.km("l_c2pa_dst", DigitalSourceTypes.meaning(it), raw = it, level = if (DigitalSourceTypes.isAi(it)) Level.HIGHLIGHT else Level.INFO) }
        ov.km("l_ai_hints", if (res.aiHints.isEmpty()) Msg("v_none") else Msg("v_ai_hints", res.aiHints.size), level = if (res.aiHints.isEmpty()) Level.INFO else Level.HIGHLIGHT,
            extra = res.aiHints.take(30).map { Msg("m_raw", it) })
        if (res.stores > 0) ov.km("l_c2pa_validation_result", Msg(if (res.errors == 0) "v_c2pa_valid" else "v_c2pa_invalid", res.errors), level = if (res.errors == 0) Level.OK else Level.ERROR)
        ctx.edit = ctx.edit.copy(c2paCount = res.stores)
        ctx.sum(35, Entry(label = Msg("l_c2pa_present"), valueMsg = Msg(if (res.stores > 0) "v_c2pa_summary" else "v_no", res.manifests, res.activeGenerator ?: "–"),
            level = if (res.stores > 0) Level.HIGHLIGHT else Level.INFO))
        if (res.aiHints.isNotEmpty()) ctx.sum(36, Entry(label = Msg("l_ai_hints"), valueMsg = Msg("v_ai_hints", res.aiHints.size), extra = res.aiHints.take(5).map { Msg("m_raw", it) }, level = Level.HIGHLIGHT))
        return listOf(ov.build(), search.build()) + res.groups
    }

    @Suppress("unused") private fun keep(o: COSObject?) = o
}
