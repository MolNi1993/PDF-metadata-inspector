package app.pdfinspector.core.export

import app.pdfinspector.core.model.Entry
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.model.Msg
import app.pdfinspector.core.model.Report
import app.pdfinspector.core.model.SectionId

/** Resolves message keys to text in the current UI language. */
interface L10n {
    fun t(key: String, args: List<String> = emptyList()): String
    fun t(m: Msg): String = t(m.k, m.a)
    fun section(id: SectionId): String = t("s_" + id.name.lowercase())
    fun level(l: Level): String = t("lvl_" + l.name.lowercase())
    /** Name of the app (written into report titles and document properties). */
    fun appName(): String = "PDF inspector"
}

data class REntry(val label: String, val key: String?, val value: String, val raw: String?, val notes: List<String>, val level: Level)
data class RGroup(val title: String, val note: String?, val entries: List<REntry>, val groups: List<RGroup>, val level: Level)
data class RSection(val id: SectionId, val title: String, val groups: List<RGroup>)
data class RReport(val title: String, val fileName: String, val meta: List<Pair<String, String>>, val sections: List<RSection>)

object ReportView {
    /** Metadata may contain control characters and halves of characters, which no document format can hold: "�". */
    private fun clean(s: String): String {
        fun plain(c: Char) = (c >= ' ' || c == '\t' || c == '\n' || c == '\r') && c < '\uFFFE' && !c.isSurrogate()
        if (s.all(::plain)) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val pair = s[i].isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()
            if (pair) out.append(s[i++]).append(s[i]) else out.append(if (plain(s[i])) s[i] else '\uFFFD')
            i++
        }
        return out.toString()
    }

    fun entry(e: Entry, l: L10n): REntry = REntry(
        label = clean(e.label?.let { l.t(it) } ?: e.rawLabel ?: ""),
        key = e.key?.let(::clean),
        value = clean(e.value ?: e.valueMsg?.let { l.t(it) } ?: ""),
        raw = e.raw?.let(::clean),
        notes = e.extra.map { clean(l.t(it)) },
        level = e.level,
    )

    fun group(g: Group, l: L10n): RGroup = RGroup(
        title = clean(g.title?.let { l.t(it) } ?: g.rawTitle ?: ""),
        note = g.note?.let { l.t(it) },
        entries = g.entries.map { entry(it, l) },
        groups = g.groups.map { group(it, l) },
        level = g.level,
    )

    fun resolve(r: Report, l: L10n, sections: Set<SectionId>? = null): RReport {
        val meta = listOf(
            l.t("l_file_name") to r.fs.displayName,
            l.t("l_analyzed_at") to app.pdfinspector.core.util.Dates.localMillis(r.analyzedAt),
            l.t("l_app_version") to r.appVersion,
            l.t("l_duration") to "${r.durationMs} ms",
        ) + listOfNotNull(r.sha256?.let { l.t("l_sha256") to it }, r.openError?.let { l.t("l_status") to l.t(it) })
        return RReport(
            title = l.appName() + " – " + l.t("report_title"),
            fileName = r.fs.displayName,
            meta = meta,
            sections = r.sections.filter { sections == null || it.id in sections }.map { s -> RSection(s.id, l.section(s.id), s.groups.map { group(it, l) }) },
        )
    }

    /** Flat rows for tables (xlsx): path of group titles, entry. */
    fun rows(g: RGroup, path: String, out: MutableList<Pair<String, REntry>>) {
        val p = if (path.isEmpty()) g.title else if (g.title.isEmpty()) path else "$path › ${g.title}"
        g.entries.forEach { out.add(p to it) }
        g.groups.forEach { rows(it, p, out) }
    }

    fun valueLine(e: REntry): String = buildString {
        append(e.value)
        if (e.raw != null && e.raw != e.value) append("  [").append(e.raw).append("]")
    }
}
