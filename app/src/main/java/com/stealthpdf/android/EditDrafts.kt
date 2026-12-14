package com.stealthpdf.android

import android.content.Context
import com.stealthpdf.core.PageRef
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Keeps unsaved changes to a document safe in the app's own storage: a new page arrangement,
 * and what was typed, signed or stamped in Fill & sign. If the app is closed, or the phone
 * stops it in the background, the changes come back the next time the document is opened.
 *
 * Each draft remembers the size and time of the file it was made for, and is only used while
 * the file is still exactly the same. Saving or discarding the changes removes the draft.
 */
object EditDrafts {

    private const val PLAN = ".plan.json"
    private const val FILL = ".fill.json"

    fun dir(ctx: Context): File = File(ctx.filesDir, "edits").apply { mkdirs() }

    /** Placed signatures live here (not in the cache), so a kept draft still has its pictures. */
    fun sigDir(ctx: Context): File = File(dir(ctx), "signatures").apply { mkdirs() }

    /** Identifies one exact version of a file. Taken when the file is opened, so a draft always matches what was on screen. */
    fun stampOf(doc: File) = "${doc.lastModified()}:${doc.length()}"
    private fun planFile(ctx: Context, doc: File) = File(dir(ctx), doc.name + PLAN)
    private fun fillFile(ctx: Context, doc: File) = File(dir(ctx), doc.name + FILL)

    private fun write(target: File, json: JSONObject) {
        runCatching { DocStore.replaceAtomically(target) { it.writeText(json.toString()) } }
    }

    /** The draft's content, or null when there is none or the file has changed since. */
    private fun read(target: File, doc: File): JSONObject? {
        if (!target.exists()) return null
        val j = runCatching { JSONObject(target.readText()) }.getOrNull()
        if (j == null || j.optString("stamp") != stampOf(doc)) { target.delete(); return null }
        return j
    }

    // ---------- Page arrangement ----------

    fun savePlan(ctx: Context, doc: File, stamp: String, refs: List<PageRef>) {
        val pages = JSONArray()
        for (r in refs) pages.put(JSONArray().put(r.source).put(r.rotation))
        write(planFile(ctx, doc), JSONObject().put("stamp", stamp).put("pages", pages))
    }

    fun loadPlan(ctx: Context, doc: File): List<PageRef>? {
        val j = read(planFile(ctx, doc), doc) ?: return null
        return runCatching {
            val a = j.getJSONArray("pages")
            (0 until a.length()).map { val p = a.getJSONArray(it); PageRef(p.getInt(0), p.getInt(1)) }
        }.getOrNull()
    }

    fun clearPlan(ctx: Context, doc: File) { planFile(ctx, doc).delete() }

    // ---------- Fill & sign ----------

    fun saveFill(ctx: Context, doc: File, stamp: String, content: JSONObject) {
        write(fillFile(ctx, doc), content.put("stamp", stamp))
    }

    fun loadFill(ctx: Context, doc: File): JSONObject? = read(fillFile(ctx, doc), doc)

    fun clearFill(ctx: Context, doc: File) { fillFile(ctx, doc).delete() }

    /** A placed signature named in a draft, only if it is one of ours. */
    fun signature(ctx: Context, name: String): File? {
        val f = File(sigDir(ctx), name)
        return f.takeIf { name.startsWith("placed_sig_") && !name.contains('/') && it.isFile }
    }

    /** Keeps a renamed document's drafts with it. */
    fun renamed(ctx: Context, from: File, to: File) {
        for (suffix in listOf(PLAN, FILL)) {
            val a = File(dir(ctx), from.name + suffix)
            if (a.exists()) a.renameTo(File(dir(ctx), to.name + suffix))
        }
    }

    /** Removes a deleted document's drafts. */
    fun forget(ctx: Context, doc: File) { clearPlan(ctx, doc); clearFill(ctx, doc) }

    /**
     * Startup tidy-up: drafts of documents that are gone, and placed signatures that no draft
     * uses any more (a day old, so a screen that is still open never loses one).
     */
    fun sweep(ctx: Context) {
        val docs = DocStore.dir(ctx).list()?.toSet() ?: return
        val used = HashSet<String>()
        dir(ctx).listFiles()?.forEach { f ->
            if (!f.isFile) return@forEach
            val doc = when {
                f.name.endsWith(PLAN) -> f.name.removeSuffix(PLAN)
                f.name.endsWith(FILL) -> f.name.removeSuffix(FILL)
                else -> null
            }
            if (doc == null) { if (f.name.endsWith(".tmp")) f.delete(); return@forEach }
            if (doc !in docs) { f.delete(); return@forEach }
            if (f.name.endsWith(FILL)) runCatching {
                val marks = JSONObject(f.readText()).optJSONArray("marks") ?: JSONArray()
                for (i in 0 until marks.length()) marks.getJSONObject(i).optString("sig").takeIf { it.isNotEmpty() }?.let { used.add(it) }
            }
        }
        val now = System.currentTimeMillis()
        sigDir(ctx).listFiles()?.forEach { if (it.name !in used && now - it.lastModified() > 86_400_000L) it.delete() }
    }
}
