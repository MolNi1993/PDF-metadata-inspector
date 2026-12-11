package app.pdfinspector.core.model

import kotlinx.serialization.Serializable

/**
 * Localisable text: [k] is a string-resource key (e.g. "l_title"), [a] are its
 * format arguments. Arguments are inserted unchanged (they are data, not text).
 */
@Serializable
data class Msg(val k: String, val a: List<String> = emptyList()) {
    constructor(k: String, vararg args: Any?) : this(k, args.map { it?.toString() ?: "" })
}

@Serializable
enum class Level { INFO, OK, WARN, ERROR, MUTED, HIGHLIGHT }

@Serializable
enum class EditTarget { INFO, GENERAL, XMP }

@Serializable
enum class ValueKind { TEXT, DATE, TRAPPED, LANG, VERSION, ROTATION, DOCID, XMP_PROPERTY }

/** Reference that tells the UI how an entry can be changed or deleted. */
@Serializable
data class EditRef(
    val target: EditTarget,
    val id: String,
    val editable: Boolean = true,
    val deletable: Boolean = true,
    val kind: ValueKind = ValueKind.TEXT,
    val current: String? = null,
)

/**
 * One line of a report. The label is either localisable ([label]) or a raw
 * string ([rawLabel], e.g. a custom PDF key or an XMP path). [key] is the
 * technical key (/Title, xmpMM:DocumentID, EXIF tag …). [value]/[valueMsg] is
 * the interpreted value, [raw] the unmodified raw value when it differs.
 */
@Serializable
data class Entry(
    val label: Msg? = null,
    val rawLabel: String? = null,
    val key: String? = null,
    val value: String? = null,
    val valueMsg: Msg? = null,
    val raw: String? = null,
    val extra: List<Msg> = emptyList(),
    val level: Level = Level.INFO,
    val edit: EditRef? = null,
    val mono: Boolean = false,
)

@Serializable
data class Group(
    val title: Msg? = null,
    val rawTitle: String? = null,
    val entries: List<Entry> = emptyList(),
    val groups: List<Group> = emptyList(),
    val level: Level = Level.INFO,
    val note: Msg? = null,
)

@Serializable
enum class SectionId { SUMMARY, INFO, GENERAL, FILESYSTEM, XMP, C2PA, SIGNATURES, IMAGES, PROBLEMS }

@Serializable
data class Section(val id: SectionId, val groups: List<Group>)

@Serializable
data class XmpPacket(
    val index: Int,
    /** Where the packet lives: "document", "page 3", "image 12 0 R" … (localised via [where]). */
    val where: Msg,
    val objRef: String?,
    val xml: String,
    val bytes: Int,
    val parseError: String? = null,
)

/** An embedded image that can be extracted without re-encoding. */
@Serializable
data class ImageRef(
    val objNum: Long,
    val gen: Int,
    val pages: List<Int>,
    val width: Int,
    val height: Int,
    val filters: List<String>,
    val ext: String,
)

/** Current editable values, used to prefill edit dialogs. */
@Serializable
data class EditState(
    val info: Map<String, String> = emptyMap(),
    val lang: String? = null,
    val version: String? = null,
    val pageCount: Int = 0,
    val hasDocXmp: Boolean = false,
    val objectXmpCount: Int = 0,
    val signatureCount: Int = 0,
    val c2paCount: Int = 0,
    val jpegWithMetadata: Int = 0,
    val embeddedFileCount: Int = 0,
    val encrypted: Boolean = false,
    val idPresent: Boolean = false,
)

@Serializable
data class FsFacts(
    val displayName: String,
    val uri: String,
    val path: String? = null,
    val provider: String? = null,
    val mime: String? = null,
    val size: Long = -1,
    val lastModified: Long? = null,
    val created: Long? = null,
    val lastAccess: Long? = null,
    val folder: String? = null,
)

@Serializable
data class Report(
    val formatVersion: Int = 1,
    val appVersion: String = "",
    val fs: FsFacts,
    val analyzedAt: Long,
    val durationMs: Long = 0,
    val opened: Boolean = true,
    val openError: Msg? = null,
    val sections: List<Section> = emptyList(),
    val xmp: List<XmpPacket> = emptyList(),
    val images: List<ImageRef> = emptyList(),
    val edit: EditState = EditState(),
    val sha256: String? = null,
)

/** Builders used by the analysers. */
class GroupBuilder(private val title: Msg? = null, private val rawTitle: String? = null) {
    val entries = ArrayList<Entry>()
    val groups = ArrayList<Group>()
    var level: Level = Level.INFO
    var note: Msg? = null

    fun add(e: Entry): GroupBuilder { entries.add(e); return this }

    fun kv(labelKey: String, value: String?, key: String? = null, raw: String? = null, level: Level = Level.INFO,
           edit: EditRef? = null, mono: Boolean = false, extra: List<Msg> = emptyList()): GroupBuilder =
        add(Entry(label = Msg(labelKey), key = key, value = value, raw = raw?.takeIf { it != value }, level = level, edit = edit, mono = mono, extra = extra))

    fun km(labelKey: String, value: Msg, key: String? = null, raw: String? = null, level: Level = Level.INFO,
           edit: EditRef? = null, extra: List<Msg> = emptyList()): GroupBuilder =
        add(Entry(label = Msg(labelKey), key = key, valueMsg = value, raw = raw, level = level, edit = edit, extra = extra))

    fun rk(rawLabel: String, value: String?, key: String? = null, raw: String? = null, level: Level = Level.INFO,
           edit: EditRef? = null, mono: Boolean = false, extra: List<Msg> = emptyList()): GroupBuilder =
        add(Entry(rawLabel = rawLabel, key = key, value = value, raw = raw?.takeIf { it != value }, level = level, edit = edit, mono = mono, extra = extra))

    fun group(g: Group?): GroupBuilder { if (g != null) groups.add(g); return this }

    fun isEmpty() = entries.isEmpty() && groups.isEmpty()

    fun build() = Group(title, rawTitle, entries.toList(), groups.toList(), level, note)
}

fun group(titleKey: String, vararg args: Any?, block: GroupBuilder.() -> Unit): Group =
    GroupBuilder(Msg(titleKey, *args)).apply(block).build()

fun rawGroup(title: String, block: GroupBuilder.() -> Unit): Group =
    GroupBuilder(rawTitle = title).apply(block).build()
