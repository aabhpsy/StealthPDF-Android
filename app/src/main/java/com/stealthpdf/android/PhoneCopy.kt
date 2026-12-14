package com.stealthpdf.android

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps a copy of every library document on the phone, in a "StealthPDF" folder inside the
 * folder the person picks (for example Documents/StealthPDF). The library itself lives in the
 * app's private storage, which Android deletes when the app is uninstalled; the folder copy
 * stays, and choosing the folder again later brings the documents back.
 *
 * Copying is a one-way mirror: a new or changed document is written to the folder, a renamed
 * one is written under its new name, and a deleted one is removed from the folder. The app only
 * ever works inside its own "StealthPDF" folder, so the person's other files are never touched,
 * and even there it only replaces or removes a file that is still exactly the copy it wrote.
 * Nothing needs a storage permission: the person grants the folder through Android's own picker.
 */
object PhoneCopy {

    const val REQ_FOLDER = 4201
    private const val PREFS = "phone_copy"
    private const val MIME = "application/pdf"
    private const val SUB = "StealthPDF"
    /** A document changed this recently may still be being written; it is copied on the next run. */
    private const val SETTLE_MS = 3_000L

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "phone-copy").apply { priority = Thread.MIN_PRIORITY } }
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "phone-copy-timer").apply { isDaemon = true } }
    private val queued = AtomicBoolean(false)
    private val lock = Any()

    /** A file in the folder. [size] is -1 when the folder doesn't say. */
    class Child(val id: String, val name: String, val size: Long, val flags: Int = 0) {
        val canRename get() = flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME != 0
        /** True when this still looks like the copy the app wrote ([len] bytes), or the folder can't tell. */
        fun matches(len: Long) = size < 0 || size == len
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun folder(ctx: Context): Uri? = prefs(ctx).getString("tree", null)?.let { Uri.parse(it) }
    /** The id of the app's own "StealthPDF" folder inside the picked one. */
    private fun dirId(ctx: Context): String? = prefs(ctx).getString("dir", null)
    fun isOn(ctx: Context) = folder(ctx) != null && dirId(ctx) != null
    fun folderName(ctx: Context): String = prefs(ctx).getString("name", null) ?: "the folder you chose"
    /** True when the chosen folder couldn't be reached last time (deleted, or access taken away). */
    fun hasProblem(ctx: Context) = isOn(ctx) && prefs(ctx).getBoolean("problem", false)

    fun snoozed(ctx: Context) = System.currentTimeMillis() < prefs(ctx).getLong("snooze_until", 0)
    fun snooze(ctx: Context) { prefs(ctx).edit().putLong("snooze_until", System.currentTimeMillis() + 7L * 86_400_000L).apply() }

    /** Android's folder picker, opened at Documents where the phone allows it. */
    fun pickIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        if (Build.VERSION.SDK_INT >= 26) putExtra(DocumentsContract.EXTRA_INITIAL_URI,
            DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents"))
    }

    /** Copies after every screen the person leaves, so the folder is never far behind. */
    fun watch(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPaused(a: Activity) = syncSoon(app)
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    /**
     * Uses the folder the person picked from now on, copying into a "StealthPDF" folder inside
     * it (or into the picked folder itself when it is already called StealthPDF). Returns the PDFs
     * already in that folder that the library doesn't have, so they can be offered back after a
     * reinstall. Nothing changes if the folder can't be read.
     */
    fun adopt(ctx: Context, tree: Uri): List<Child> = synchronized(lock) {
        val cr = ctx.contentResolver
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        cr.takePersistableUriPermission(tree, flags)
        try {
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            val rootName = runCatching {
                cr.query(DocumentsContract.buildDocumentUriUsingTree(tree, rootId),
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()
            val dir: String
            val name: String
            if (rootName.equals(SUB, ignoreCase = true)) {
                dir = rootId; name = rootName ?: SUB
            } else {
                dir = list(ctx, tree, rootId, dirs = true).firstOrNull { it.name.equals(SUB, ignoreCase = true) }?.id
                    ?: DocumentsContract.createDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, rootId), DocumentsContract.Document.MIME_TYPE_DIR, SUB)
                        ?.let { DocumentsContract.getDocumentId(it) }
                    ?: throw IllegalStateException("The folder didn't take a new folder")
                name = (rootName ?: "the folder you chose") + "/" + SUB
            }
            // Read the folder before switching to it, so a folder that can't be read changes nothing.
            val present = list(ctx, tree, dir, dirs = false)
            val old = folder(ctx)
            if (old != null && old != tree) release(ctx, old)
            prefs(ctx).edit().putString("tree", tree.toString()).putString("dir", dir).putString("name", name)
                .putBoolean("problem", false).putString("index", "{}").commit()
            val have = DocStore.dir(ctx).list()?.toSet() ?: emptySet()
            present.filter { it.name.endsWith(".pdf", true) && it.name !in have && it.size > 0 }
        } catch (e: Exception) {
            if (folder(ctx) != tree) release(ctx, tree)
            throw e
        }
    }

    /**
     * Copies the chosen PDFs from the folder into the library and remembers them as already
     * copied, so they aren't written back a second time. Returns how many came in.
     */
    fun bringIn(ctx: Context, items: List<Child>): Int = synchronized(lock) {
        val tree = folder(ctx) ?: return 0
        val index = index(ctx)
        var n = 0
        for (c in items) {
            val target = File(DocStore.dir(ctx), DocStore.cleanName(c.name.removeSuffix(".pdf").removeSuffix(".PDF")) + ".pdf")
            if (target.exists()) continue
            val tmp = File(DocStore.tmpDir(ctx), "restore_${System.nanoTime()}.pdf")
            try {
                val ok = runCatching {
                    ctx.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, c.id))?.use { i ->
                        tmp.outputStream().use { o -> i.copyTo(o) }
                    } != null
                }.getOrDefault(false)
                if (!ok || !DocStore.isPdf(tmp)) continue
                if (!tmp.renameTo(target)) { tmp.copyTo(target); tmp.delete() }
                // Only a byte-for-byte match counts as the copy, so a different file is never overwritten.
                if (c.matches(target.length())) index.put(target.name, entry(c.id, target.lastModified(), target.length()))
                n++
            } finally {
                tmp.delete()
            }
        }
        saveIndex(ctx, index)
        n
    }

    /** Stops copying. Files already in the folder stay there. Returns at once; the rest runs in the background. */
    fun stop(ctx: Context) {
        val app = ctx.applicationContext
        val tree = folder(app)
        prefs(app).edit().remove("tree").remove("dir").remove("name").remove("problem").remove("index").apply()
        if (tree != null) worker.execute { synchronized(lock) { if (folder(app) != tree) release(app, tree) } }
    }

    private fun release(ctx: Context, tree: Uri) {
        runCatching { ctx.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
    }

    /** Copies in the background; several calls close together make one copy run. */
    fun syncSoon(ctx: Context) {
        val app = ctx.applicationContext
        if (!isOn(app)) return
        if (!queued.compareAndSet(false, true)) return
        worker.execute {
            queued.set(false)
            runCatching { sync(app) }
        }
    }

    /** Copies now and says how it went: null when all is copied, otherwise what went wrong. */
    fun syncNow(ctx: Context): String? = runCatching { sync(ctx.applicationContext) }.fold({ it }, { "The folder couldn't be written." })

    private fun sync(ctx: Context): String? = synchronized(lock) {
        val tree = folder(ctx) ?: return null
        val dir = dirId(ctx) ?: return null
        val cr = ctx.contentResolver
        val granted = cr.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }
        val present = if (granted) runCatching { list(ctx, tree, dir, dirs = false) }.getOrNull() else null
        if (present == null) {
            prefs(ctx).edit().putBoolean("problem", true).apply()
            return "The folder can't be reached. Choose it again."
        }
        // If the library itself can't be read, copy nothing and remove nothing.
        val files = DocStore.dir(ctx).listFiles() ?: return "The documents couldn't be read."
        val docs = files.filter { it.isFile && it.name.endsWith(".pdf", true) }
        // Half-written copies left behind if the app was stopped mid-copy.
        for (c in present) if (c.name.startsWith(".") && c.name.endsWith(".pdf.part"))
            runCatching { DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, c.id)) }
        val byId = present.associateBy { it.id }
        val byName = present.associateBy { it.name }
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, dir)
        val index = index(ctx)
        val now = System.currentTimeMillis()
        var failed = 0
        var later = false

        for (f in docs) {
            val lm = f.lastModified()
            val len = f.length()
            val e = index.optJSONObject(f.name)
            val copy = e?.optString("id")?.let { byId[it] }
            // The copy is still exactly what this app wrote, so it may be replaced or removed.
            val ours = e != null && copy != null && copy.matches(e.optLong("len"))
            if (ours && e!!.optLong("lm") == lm && e.optLong("len") == len) continue
            if (now - lm in 0 until SETTLE_MS) { later = true; continue }
            try {
                val (id, written) = when {
                    ours -> replace(ctx, tree, parent, copy!!, f)
                    // A same-named file of the same size is the copy from before (after a reinstall).
                    copy == null && byName[f.name]?.size == len -> byName.getValue(f.name).id to len
                    // Otherwise a new copy. A copy someone else changed since stays as it is, beside it.
                    else -> create(ctx, parent, f, f.name)
                }
                // Record what was really written. If the document changed meanwhile, the time no
                // longer matches, so the next run replaces this copy with the new version.
                index.put(f.name, entry(id, lm, written))
                if (f.lastModified() != lm || f.length() != len) later = true
            } catch (ex: Exception) {
                failed++
            }
        }
        // Documents removed or renamed in the app: remove the copies this app made, if unchanged.
        // Many copies going at once (or every one) looks like lost data, not a choice, so they stay.
        val live = docs.map { it.name }.toSet()
        val going = index.keys().asSequence().count { it !in live }
        if (going < 3 || going * 2 <= index.length()) {
            for (name in index.keys().asSequence().toList()) {
                if (name in live) continue
                val e = index.optJSONObject(name)
                val copy = e?.optString("id")?.let { byId[it] }
                if (e != null && copy != null && copy.matches(e.optLong("len"))) {
                    runCatching { DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, copy.id)) }
                }
                index.remove(name)
            }
        }
        saveIndex(ctx, index)
        prefs(ctx).edit().putBoolean("problem", false).apply()
        if (later) timer.schedule({ syncSoon(ctx) }, SETTLE_MS, TimeUnit.MILLISECONDS)
        if (failed > 0) "$failed document${if (failed == 1) "" else "s"} couldn't be copied." else null
    }

    /**
     * Replaces a copy this app made earlier. The new copy is written in full under a temporary
     * name first, so the old one is only removed once a complete new one exists.
     */
    private fun replace(ctx: Context, tree: Uri, parent: Uri, copy: Child, f: File): Pair<String, Long> {
        val cr = ctx.contentResolver
        val old = DocumentsContract.buildDocumentUriUsingTree(tree, copy.id)
        val part = if (copy.canRename) runCatching { create(ctx, parent, f, ".${f.name}.part", "application/octet-stream") }.getOrNull() else null
        if (part != null) {
            val partUri = DocumentsContract.buildDocumentUriUsingTree(tree, part.first)
            val gone = runCatching { DocumentsContract.deleteDocument(cr, old) }.getOrDefault(false)
            val renamed = if (gone) runCatching { DocumentsContract.renameDocument(cr, partUri, f.name) }.getOrNull() else null
            if (renamed != null) return DocumentsContract.getDocumentId(renamed) to part.second
            runCatching { DocumentsContract.deleteDocument(cr, partUri) }
            if (gone) return create(ctx, parent, f, f.name)
        }
        // This folder can't rename files: write over the old copy instead.
        val written = runCatching { cr.openOutputStream(old, "wt")?.use { o -> f.inputStream().use { it.copyTo(o) } } }.getOrNull()
            ?: throw IllegalStateException("The copy couldn't be updated")
        return copy.id to written
    }

    /** Writes a new file; returns its id and how many bytes went in. */
    private fun create(ctx: Context, parent: Uri, f: File, name: String, mime: String = MIME): Pair<String, Long> {
        val uri = DocumentsContract.createDocument(ctx.contentResolver, parent, mime, name)
            ?: throw IllegalStateException("The folder didn't take a new file")
        val written = try {
            ctx.contentResolver.openOutputStream(uri, "w")?.use { o -> f.inputStream().use { it.copyTo(o) } }
                ?: throw IllegalStateException("The new file couldn't be written")
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, uri) }
            throw e
        }
        return DocumentsContract.getDocumentId(uri) to written
    }

    private fun list(ctx: Context, tree: Uri, parentId: String, dirs: Boolean): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_FLAGS)
        val out = ArrayList<Child>()
        ctx.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if ((c.getString(3) == DocumentsContract.Document.MIME_TYPE_DIR) != dirs) continue
                out.add(Child(c.getString(0), c.getString(1) ?: continue, if (c.isNull(2)) -1 else c.getLong(2), if (c.isNull(4)) 0 else c.getInt(4)))
            }
        } ?: throw IllegalStateException("The folder can't be read")
        return out
    }

    private fun entry(id: String, lm: Long, len: Long) = JSONObject().put("id", id).put("lm", lm).put("len", len)

    private fun index(ctx: Context): JSONObject = runCatching { JSONObject(prefs(ctx).getString("index", "{}")!!) }.getOrDefault(JSONObject())

    private fun saveIndex(ctx: Context, j: JSONObject) { prefs(ctx).edit().putString("index", j.toString()).commit() }
}
