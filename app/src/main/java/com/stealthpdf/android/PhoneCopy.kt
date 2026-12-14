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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps a copy of every library document in a folder the person picks on their phone (for
 * example Documents/StealthPDF). The library itself lives in the app's private storage, which
 * Android deletes when the app is uninstalled; the folder copy stays, and choosing the folder
 * again later brings the documents back.
 *
 * Copying is a one-way mirror: a new or changed document is written to the folder, a renamed
 * one is written under its new name, and a deleted one is removed from the folder. Only files
 * this app wrote are ever changed or removed there. Nothing needs a storage permission: the
 * person grants this one folder through Android's own folder picker.
 */
object PhoneCopy {

    const val REQ_FOLDER = 4201
    private const val PREFS = "phone_copy"
    private const val MIME = "application/pdf"

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "phone-copy").apply { priority = Thread.MIN_PRIORITY } }
    private val queued = AtomicBoolean(false)
    private val lock = Any()

    class Child(val id: String, val name: String, val size: Long)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun folder(ctx: Context): Uri? = prefs(ctx).getString("tree", null)?.let { Uri.parse(it) }
    fun isOn(ctx: Context) = folder(ctx) != null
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
     * Uses the folder the person picked from now on. Returns the PDFs in it that the library
     * doesn't have yet, so they can be offered back (after a reinstall, for example).
     */
    fun adopt(ctx: Context, tree: Uri): List<Child> = synchronized(lock) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        ctx.contentResolver.takePersistableUriPermission(tree, flags)
        val old = folder(ctx)
        if (old != null && old != tree) release(ctx, old)
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val name = runCatching {
            ctx.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, rootId),
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
        prefs(ctx).edit().putString("tree", tree.toString()).putString("name", name).putBoolean("problem", false)
            .putString("index", "{}").apply()
        val have = DocStore.dir(ctx).list()?.toSet() ?: emptySet()
        children(ctx, tree).filter { it.name.endsWith(".pdf", true) && it.name !in have && it.size > 0 }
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
                index.put(target.name, entry(target, c.id))
                n++
            } finally {
                tmp.delete()
            }
        }
        saveIndex(ctx, index)
        n
    }

    /** Stops copying. Files already in the folder stay there. */
    fun stop(ctx: Context) = synchronized(lock) {
        folder(ctx)?.let { release(ctx, it) }
        prefs(ctx).edit().remove("tree").remove("name").remove("problem").remove("index").apply()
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
        val cr = ctx.contentResolver
        val granted = cr.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }
        val present = if (granted) runCatching { children(ctx, tree) }.getOrNull() else null
        if (present == null) {
            prefs(ctx).edit().putBoolean("problem", true).apply()
            return "The folder can't be reached. Choose it again."
        }
        val byId = present.associateBy { it.id }
        val byName = present.associateBy { it.name }
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        val index = index(ctx)
        val docs = DocStore.list(ctx, DocStore.Sort.NAME)
        var failed = 0

        for (f in docs) {
            val e = index.optJSONObject(f.name)
            val copy = e?.optString("id")?.let { byId[it] }
            if (e != null && copy != null && e.optLong("lm") == f.lastModified() && e.optLong("len") == f.length() && copy.size == f.length()) continue
            try {
                val id = when {
                    copy != null -> { write(ctx, tree, parent, copy.id, f) }
                    // A same-named file of the same size is the copy from before (after a reinstall).
                    byName[f.name]?.size == f.length() -> byName.getValue(f.name).id
                    else -> create(ctx, parent, f)
                }
                index.put(f.name, entry(f, id))
            } catch (e: Exception) {
                failed++
            }
        }
        // Documents removed or renamed in the app: remove the copies this app made, if unchanged.
        val live = docs.map { it.name }.toSet()
        for (name in index.keys().asSequence().toList()) {
            if (name in live) continue
            val e = index.optJSONObject(name)
            val copy = e?.optString("id")?.let { byId[it] }
            if (e != null && copy != null && copy.size == e.optLong("len")) {
                runCatching { DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, copy.id)) }
            }
            index.remove(name)
        }
        saveIndex(ctx, index)
        prefs(ctx).edit().putBoolean("problem", false).apply()
        if (failed > 0) "$failed document${if (failed == 1) "" else "s"} couldn't be copied." else null
    }

    /** Writes over a copy this app made earlier, or replaces it if the folder can't overwrite. */
    private fun write(ctx: Context, tree: Uri, parent: Uri, id: String, f: File): String {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        val ok = runCatching {
            ctx.contentResolver.openOutputStream(uri, "wt")?.use { o -> f.inputStream().use { it.copyTo(o) } } != null
        }.getOrDefault(false)
        if (ok) return id
        // Some folders can't empty a file first; a fresh file avoids leaving old bytes behind.
        runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, uri) }
        return create(ctx, parent, f)
    }

    private fun create(ctx: Context, parent: Uri, f: File): String {
        val uri = DocumentsContract.createDocument(ctx.contentResolver, parent, MIME, f.name)
            ?: throw IllegalStateException("The folder didn't take a new file")
        try {
            ctx.contentResolver.openOutputStream(uri, "w")?.use { o -> f.inputStream().use { it.copyTo(o) } }
                ?: throw IllegalStateException("The new file couldn't be written")
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, uri) }
            throw e
        }
        return DocumentsContract.getDocumentId(uri)
    }

    private fun children(ctx: Context, tree: Uri): List<Child> {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId)
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_MIME_TYPE)
        val out = ArrayList<Child>()
        ctx.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(3) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                out.add(Child(c.getString(0), c.getString(1) ?: continue, if (c.isNull(2)) -1 else c.getLong(2)))
            }
        } ?: throw IllegalStateException("The folder can't be read")
        return out
    }

    private fun entry(f: File, id: String) = JSONObject().put("id", id).put("lm", f.lastModified()).put("len", f.length())

    private fun index(ctx: Context): JSONObject = runCatching { JSONObject(prefs(ctx).getString("index", "{}")!!) }.getOrDefault(JSONObject())

    private fun saveIndex(ctx: Context, j: JSONObject) { prefs(ctx).edit().putString("index", j.toString()).commit() }
}
