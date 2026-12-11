package app.pdfinspector.core.analysis

import app.pdfinspector.core.c2pa.C2paAnalyzer
import app.pdfinspector.core.c2pa.Jumbf
import app.pdfinspector.core.model.Entry
import app.pdfinspector.core.model.FsFacts
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.model.GroupBuilder
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.model.Msg
import app.pdfinspector.core.model.XmpPacket
import app.pdfinspector.core.util.Dates
import app.pdfinspector.core.util.Fmt

/** File system properties – kept strictly apart from the metadata stored inside the PDF. */
object FsSection {
    fun build(fs: FsFacts, size: Long): Group {
        val g = GroupBuilder(Msg("g_filesystem"))
        g.note = Msg("m_fs_note")
        g.kv("l_file_name", fs.displayName)
        fs.path?.let { g.kv("l_fs_path", it, mono = true) }
        fs.folder?.let { g.kv("l_fs_folder", it, mono = true) }
        g.kv("l_fs_uri", fs.uri, mono = true)
        fs.provider?.let { g.kv("l_fs_provider", it, mono = true) }
        g.kv("l_file_size", Fmt.size(if (fs.size >= 0) fs.size else size))
        fs.mime?.let { g.kv("l_fs_mime", it) }
        fun time(label: String, v: Long?) {
            if (v == null || v <= 0) g.add(Entry(label = Msg(label), valueMsg = Msg("v_not_available"), level = Level.MUTED))
            else g.add(Entry(label = Msg(label), value = Dates.utcMillis(v), extra = listOf(Msg("m_local_time", Dates.localMillis(v)))))
        }
        time("l_fs_created", fs.created)
        time("l_fs_modified", fs.lastModified)
        time("l_fs_accessed", fs.lastAccess)
        return g.build()
    }
}

/** Raw byte scan for files PDFBox cannot open (e.g. password protected). */
object RawScan {
    fun run(ctx: Ctx, g: GroupBuilder) {
        if (ctx.src.size > 64L * 1024 * 1024) { g.km("l_note", Msg("m_raw_scan_note"), level = Level.MUTED); return }
        val all = ctx.src.readFully(0, ctx.src.size.toInt())
        val t = String(all, Charsets.ISO_8859_1)
        var i = t.indexOf("<?xpacket begin")
        var n = 0
        while (i >= 0 && n < 50) {
            val e = t.indexOf("<?xpacket end", i)
            if (e < 0) break
            val end = t.indexOf("?>", e).let { if (it < 0) e + 20 else it + 2 }
            val xml = String(all, i, end - i, Charsets.UTF_8)
            ctx.xmp.add(XmpPacket(n, Msg("v_where_raw", i), null, xml, end - i))
            n++
            i = t.indexOf("<?xpacket begin", end)
        }
        g.kv("l_xmp_packets", n.toString(), extra = if (n > 0) listOf(Msg("m_see_xmp_raw")) else emptyList())
        val stores = Jumbf.scan(all)
        g.kv("l_c2pa_store_count", stores.size.toString())
        if (stores.isNotEmpty()) {
            val an = C2paAnalyzer(ctx.trust, ctx.log)
            stores.forEach { an.analyze(it, Msg("v_c2pa_in_raw", it.offsetInContainer), ctx.src, ctx.c2pa) }
            ctx.c2pa.groups.forEach { g.group(it) }
        }
        g.km("l_note", Msg("m_raw_scan_note"), level = Level.MUTED)
    }
}
