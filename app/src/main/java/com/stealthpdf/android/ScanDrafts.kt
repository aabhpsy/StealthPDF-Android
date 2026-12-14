package com.stealthpdf.android

import android.content.Context
import java.io.File

/**
 * Keeps scanned pages safe until they are saved. Every scan session writes its photos to its
 * own "scan_" folder in the app's storage. If the app closes before the pages become a PDF,
 * the folder stays, and the next visit to the library offers to finish it. Nothing expires:
 * only saving or discarding removes the folder.
 */
object ScanDrafts {

    const val PREFIX = "scan_"
    private const val TARGET_FILE = "target.txt"

    /** Folders that a screen in this process is still using, so they are never offered as drafts. */
    private val active = HashMap<String, Int>()

    class Draft(val dir: File, val photos: List<File>, val target: String?)

    @Synchronized fun hold(dir: File) { val k = dir.canonicalPath; active[k] = (active[k] ?: 0) + 1 }
    @Synchronized fun release(dir: File) {
        val k = dir.canonicalPath
        val n = (active[k] ?: return) - 1
        if (n <= 0) active.remove(k) else active[k] = n
    }
    @Synchronized private fun inUse(dir: File) = dir.canonicalPath in active

    /** Remembers which PDF the pages are meant for, so a recovered draft goes to the same file. */
    fun setTarget(dir: File, target: String?) {
        runCatching { if (target != null) File(dir, TARGET_FILE).writeText(target) }
    }

    /** Unsaved scans, newest first. Only folders inside the app's work area are looked at. */
    fun find(ctx: Context): List<Draft> {
        val root = DocStore.draftDir(ctx)
        val dirs = root.listFiles { f -> f.isDirectory && f.name.startsWith(PREFIX) } ?: return emptyList()
        val now = System.currentTimeMillis()
        return dirs.filter { !inUse(it) }.mapNotNull { d ->
            val photos = d.listFiles { f -> f.isFile && f.name.endsWith(".jpg") && f.length() > 0 }
                ?.sortedBy { it.name } ?: emptyList()
            if (photos.isEmpty()) {
                // An empty folder an hour old is left over from a scan with no pages.
                if (now - d.lastModified() > 3_600_000L) d.deleteRecursively()
                return@mapNotNull null
            }
            val target = runCatching { File(d, TARGET_FILE).readText().trim() }.getOrNull()
                ?.takeIf { t -> t.isNotEmpty() && File(t).let { it.exists() && it.canonicalPath.startsWith(DocStore.dir(ctx).canonicalPath + File.separator) } }
            Draft(d, photos, target)
        }.sortedByDescending { it.dir.lastModified() }
    }

    /**
     * Removes the photos once they are saved or thrown away, along with the scan folders they
     * came from. Only scan folders in the drafts area and import folders in the work area are touched.
     */
    fun discard(ctx: Context, photos: Collection<File>) {
        val drafts = runCatching { DocStore.draftDir(ctx).canonicalFile }.getOrNull() ?: return
        val work = runCatching { DocStore.tmpDir(ctx).canonicalFile }.getOrNull() ?: return
        val dirs = HashSet<File>()
        for (p in photos) {
            p.delete()
            val parent = runCatching { p.canonicalFile.parentFile }.getOrNull() ?: continue
            if ((parent.parentFile == drafts && parent.name.startsWith(PREFIX)) ||
                (parent.parentFile == work && parent.name.startsWith("in_"))) dirs.add(parent)
        }
        // A scan folder holds only its photos and the target note. An import folder may still
        // hold other files, so it goes only when it is empty.
        for (d in dirs) if (d.name.startsWith(PREFIX)) d.deleteRecursively() else d.delete()
    }
}
