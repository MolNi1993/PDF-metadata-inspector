package app.pdfinspector.app

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import app.pdfinspector.core.model.FsFacts
import java.io.File
import java.io.OutputStream
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/** Where new files go. */
sealed class OutputTarget {
    data class Tree(val treeUri: Uri, val parentDocId: String) : OutputTarget()
    data class Dir(val dir: File) : OutputTarget()
}

data class Written(val name: String, val uri: Uri, val file: File?)

object FileAccess {
    fun hasFullAccess(): Boolean = try { Environment.isExternalStorageManager() } catch (_: Exception) { false }

    fun isFile(uri: String) = uri.startsWith("file:")

    /** Best-effort mapping of a document URI to a real path. */
    fun realPath(ctx: Context, uriStr: String): String? {
        val uri = Uri.parse(uriStr)
        if (uri.scheme == "file") return uri.path
        return try {
            val docId = if (DocumentsContract.isDocumentUri(ctx, uri)) DocumentsContract.getDocumentId(uri)
                else if (DocumentsContract.isTreeUri(uri)) DocumentsContract.getTreeDocumentId(uri) else return null
            when (uri.authority) {
                "com.android.externalstorage.documents" -> {
                    val (vol, path) = docId.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                    if (vol.equals("primary", true)) "${Environment.getExternalStorageDirectory().absolutePath}/$path" else "/storage/$vol/$path"
                }
                "com.android.providers.downloads.documents" -> when {
                    docId.startsWith("raw:") -> docId.removePrefix("raw:")
                    docId.startsWith("msf:") -> mediaPath(ctx, docId.removePrefix("msf:").toLongOrNull())
                    else -> null
                }
                "com.android.providers.media.documents" -> mediaPath(ctx, docId.substringAfter(':').toLongOrNull())
                else -> null
            }?.trimEnd('/')
        } catch (_: Exception) { null }
    }

    @Suppress("DEPRECATION")
    private fun mediaPath(ctx: Context, id: Long?): String? {
        id ?: return null
        return try {
            ctx.contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.MediaColumns.DATA), "${MediaStore.MediaColumns._ID}=?", arrayOf(id.toString()), null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null }
    }

    fun displayName(ctx: Context, uri: Uri): String? = if (uri.scheme == "file") uri.lastPathSegment else try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: Exception) { null }

    fun size(ctx: Context, uri: Uri): Long = if (uri.scheme == "file") File(uri.path!!).length() else try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L } ?: -1L
    } catch (_: Exception) { -1L }

    fun facts(ctx: Context, f: InputFile): FsFacts {
        val uri = Uri.parse(f.uri)
        var name = f.name; var size = f.size; var mime: String? = null; var modified: Long? = null
        if (uri.scheme == "file") {
            val file = File(uri.path!!)
            size = file.length(); modified = file.lastModified(); mime = "application/pdf"
        } else try {
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    fun col(n: String) = c.getColumnIndex(n).takeIf { it >= 0 }
                    col(OpenableColumns.DISPLAY_NAME)?.let { c.getString(it) }?.let { name = it }
                    col(OpenableColumns.SIZE)?.let { if (!c.isNull(it)) size = c.getLong(it) }
                    col(DocumentsContract.Document.COLUMN_MIME_TYPE)?.let { mime = c.getString(it) }
                    col(DocumentsContract.Document.COLUMN_LAST_MODIFIED)?.let { if (!c.isNull(it)) modified = c.getLong(it) }
                }
            }
        } catch (e: Exception) { DebugLog.e("facts ${f.uri}", e) }
        if (mime == null) mime = try { ctx.contentResolver.getType(uri) } catch (_: Exception) { null }
        val path = realPath(ctx, f.uri)
        var created: Long? = null; var accessed: Long? = null
        if (path != null) try {
            val file = File(path)
            if (file.canRead()) {
                val a = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
                created = a.creationTime().toMillis().takeIf { it > 0 && it != a.lastModifiedTime().toMillis() }
                accessed = a.lastAccessTime().toMillis().takeIf { it > 0 }
                if (modified == null) modified = a.lastModifiedTime().toMillis()
            }
        } catch (_: Exception) {}
        return FsFacts(name, f.uri, path, uri.authority ?: uri.scheme, mime, size, modified, created, accessed, path?.substringBeforeLast('/'))
    }

    /** Local file for analysis: the real file if readable, otherwise a cache copy. */
    fun localFile(ctx: Context, f: InputFile, progress: (Long) -> Unit = {}): Pair<File, Boolean> {
        val uri = Uri.parse(f.uri)
        if (uri.scheme == "file") return File(uri.path!!) to false
        realPath(ctx, f.uri)?.let { p -> val file = File(p); if (file.canRead() && file.isFile) return file to false }
        val dir = File(ctx.cacheDir, "work").apply { mkdirs() }
        val out = File(dir, "in_${System.nanoTime()}.pdf")
        ctx.contentResolver.openInputStream(uri)!!.use { ins -> out.outputStream().use { o ->
            val buf = ByteArray(1 shl 17); var done = 0L
            while (true) { val n = ins.read(buf); if (n <= 0) break; o.write(buf, 0, n); done += n; progress(done) }
        } }
        return out to true
    }

    // ------------------------------------------------------------------ folders

    data class Child(val docId: String, val name: String, val mime: String, val size: Long)

    fun children(ctx: Context, tree: Uri, parentDocId: String): List<Child> {
        val r = ArrayList<Child>()
        val u = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        try {
            ctx.contentResolver.query(u, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { c ->
                while (c.moveToNext()) r.add(Child(c.getString(0), c.getString(1) ?: "?", c.getString(2) ?: "", if (c.isNull(3)) -1 else c.getLong(3)))
            }
        } catch (e: Exception) { DebugLog.e("children $tree", e) }
        return r
    }

    fun isPdf(name: String, mime: String) = mime == "application/pdf" || name.lowercase().endsWith(".pdf")

    fun listTree(ctx: Context, tree: Uri, recursive: Boolean): List<InputFile> {
        val out = ArrayList<InputFile>()
        fun walk(docId: String, depth: Int) {
            for (c in children(ctx, tree, docId)) {
                if (c.mime == DocumentsContract.Document.MIME_TYPE_DIR) { if (recursive && depth < 20) walk(c.docId, depth + 1) }
                else if (isPdf(c.name, c.mime)) out.add(InputFile(DocumentsContract.buildDocumentUriUsingTree(tree, c.docId).toString(), c.name, c.size, tree.toString(), docId))
            }
        }
        walk(DocumentsContract.getTreeDocumentId(tree), 0)
        return out.sortedBy { it.name.lowercase() }
    }

    /**
     * Markdown list → files. Supports "- a.pdf", "* a.pdf", "1. a.pdf", "- [x] a.pdf" (skips "[ ]"),
     * links "[Title](path.pdf)" and absolute paths (with full file access).
     */
    fun parseMarkdown(text: String): List<String> {
        val r = ArrayList<String>()
        for (raw in text.lines()) {
            var l = raw.trim().trimStart('\uFEFF')
            if (l.isEmpty() || l.startsWith("#") || l.startsWith(">")) continue
            l = l.replace(Regex("^([-*+]|\\d+[.)])\\s+"), "")
            if (Regex("^\\[ \\]\\s").containsMatchIn(l)) continue
            l = l.replace(Regex("^\\[[xX]\\]\\s+"), "")
            // The address of a link may itself contain one level of parentheses: [Title](Report (final).pdf)
            val link = Regex("\\[[^\\]]*\\]\\(((?:[^()]|\\([^()]*\\))+)\\)").find(l)?.groupValues?.get(1)
            val target = (link ?: l).trim().trim('`', '"', '\'', '<', '>').removePrefix("file://")
            if (target.isNotEmpty() && (target.lowercase().endsWith(".pdf") || link != null)) r.add(target)
        }
        return r
    }

    /** An entry exactly as written, then with %20 and the like decoded. */
    fun spellings(entry: String): List<String> =
        listOf(entry, try { URLDecoder.decode(entry.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { entry }).distinct()

    /** Resolve a relative path inside a tree. */
    fun resolveInTree(ctx: Context, tree: Uri, path: String): InputFile? {
        val parts = path.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty()) return null
        var docId = DocumentsContract.getTreeDocumentId(tree)
        for ((i, p) in parts.withIndex()) {
            val c = children(ctx, tree, docId).firstOrNull { it.name == p } ?: children(ctx, tree, docId).firstOrNull { it.name.equals(p, true) } ?: return null
            if (i == parts.lastIndex) return if (c.mime == DocumentsContract.Document.MIME_TYPE_DIR) null else InputFile(DocumentsContract.buildDocumentUriUsingTree(tree, c.docId).toString(), c.name, c.size, tree.toString(), docId)
            docId = c.docId
        }
        return null
    }

    // ------------------------------------------------------------------ output

    /** Output folder for [f]: default output folder, otherwise the input folder (if writable). */
    fun target(ctx: Context, settings: Settings, f: InputFile): OutputTarget? {
        settings.outputTree?.let { t ->
            val tree = Uri.parse(t)
            return OutputTarget.Tree(tree, DocumentsContract.getTreeDocumentId(tree))
        }
        if (f.treeUri != null && f.parentDocId != null) return OutputTarget.Tree(Uri.parse(f.treeUri), f.parentDocId)
        val path = realPath(ctx, f.uri) ?: return null
        val dir = File(path).parentFile ?: return null
        return if (hasFullAccess() && dir.canWrite()) OutputTarget.Dir(dir) else null
    }

    fun describe(ctx: Context, t: OutputTarget): String = when (t) {
        is OutputTarget.Dir -> t.dir.absolutePath
        is OutputTarget.Tree -> realPath(ctx, DocumentsContract.buildDocumentUriUsingTree(t.treeUri, t.parentDocId).toString())
            ?: DocumentsContract.getTreeDocumentId(t.treeUri)
    }

    private fun uniqueName(existing: Set<String>, name: String): String {
        if (name !in existing) return name
        val base = name.substringBeforeLast('.'); val ext = name.substringAfterLast('.', "")
        var i = 2
        while (true) { val n = "$base ($i)" + if (ext.isNotEmpty()) ".$ext" else ""; if (n !in existing) return n; i++ }
    }

    fun sanitize(name: String): String = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim().ifEmpty { "file" }

    /** File names are limited to 255 bytes; some room is left for " (99)". */
    private const val MAX_NAME = 240

    /** "name_suffix.ext" for a new file; only the name is shortened if the whole would be too long. */
    fun outputName(source: String, suffix: String, ext: String): String {
        val end = "_$suffix.$ext"
        var stem = source.substringBeforeLast('.')
        while ((stem + end).toByteArray().size > MAX_NAME) stem = stem.dropLast(if (stem.length > 1 && stem.last().isLowSurrogate()) 2 else 1)
        return stem.trimEnd() + end
    }

    /** Create a new file (never overwrites) and let [block] write it. */
    fun write(ctx: Context, t: OutputTarget, name0: String, mime: String, block: (OutputStream) -> Unit): Written {
        val name = sanitize(name0)
        return when (t) {
            is OutputTarget.Dir -> {
                t.dir.mkdirs()
                val n = uniqueName(t.dir.list()?.toSet() ?: emptySet(), name)
                val f = File(t.dir, n)
                try { f.outputStream().buffered(1 shl 16).use(block) } catch (e: Throwable) { f.delete(); throw e }
                try { android.media.MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), null, null) } catch (_: Exception) {}
                Written(n, Uri.fromFile(f), f)
            }
            is OutputTarget.Tree -> {
                val existing = children(ctx, t.treeUri, t.parentDocId).map { it.name }.toSet()
                val n = uniqueName(existing, name)
                val parent = DocumentsContract.buildDocumentUriUsingTree(t.treeUri, t.parentDocId)
                val uri = DocumentsContract.createDocument(ctx.contentResolver, parent, mime, n) ?: throw IllegalStateException("createDocument failed")
                try { ctx.contentResolver.openOutputStream(uri, "w")!!.buffered(1 shl 16).use(block) } catch (e: Throwable) {
                    try { DocumentsContract.deleteDocument(ctx.contentResolver, uri) } catch (_: Exception) {}
                    throw e
                }
                // the provider may have adjusted the name
                Written(displayName(ctx, uri) ?: n, uri, null)
            }
        }
    }

    /** Subfolder inside a target (for extracted images). */
    fun subfolder(ctx: Context, t: OutputTarget, name0: String): OutputTarget {
        val name = sanitize(name0)
        return when (t) {
            is OutputTarget.Dir -> {
                var n = name; var i = 2
                while (File(t.dir, n).exists()) { n = "$name ($i)"; i++ }
                OutputTarget.Dir(File(t.dir, n).apply { mkdirs() })
            }
            is OutputTarget.Tree -> {
                val existing = children(ctx, t.treeUri, t.parentDocId).map { it.name }.toSet()
                val n = uniqueName(existing, name)
                val parent = DocumentsContract.buildDocumentUriUsingTree(t.treeUri, t.parentDocId)
                val uri = DocumentsContract.createDocument(ctx.contentResolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, n) ?: throw IllegalStateException("mkdir failed")
                OutputTarget.Tree(t.treeUri, DocumentsContract.getDocumentId(uri))
            }
        }
    }
}
