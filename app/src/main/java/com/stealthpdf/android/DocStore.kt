package com.stealthpdf.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import com.stealthpdf.core.FileNames
import com.stealthpdf.core.copyLimited
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The app's own document library: plain PDF files in private storage. Nothing leaves the
 * phone unless the user shares or exports a file.
 */
object DocStore {

    enum class Sort(val label: String) { NEWEST("Newest first"), OLDEST("Oldest first"), NAME("Name A to Z"), SIZE("Largest first") }

    fun dir(ctx: Context): File = File(ctx.filesDir, "docs").apply { mkdirs() }
    fun tmpDir(ctx: Context): File = File(ctx.cacheDir, "work").apply { mkdirs() }

    /**
     * Unsaved scans. Kept in the app's own storage rather than the cache, because Android may
     * empty the cache when the phone runs low on space.
     */
    fun draftDir(ctx: Context): File = File(ctx.filesDir, "scans").apply { mkdirs() }

    fun list(ctx: Context, sort: Sort): List<File> {
        val files = dir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".pdf", true) }?.toList() ?: emptyList()
        return when (sort) {
            Sort.NEWEST -> files.sortedByDescending { it.lastModified() }
            Sort.OLDEST -> files.sortedBy { it.lastModified() }
            Sort.NAME -> files.sortedBy { it.name.lowercase(Locale.ROOT) }
            Sort.SIZE -> files.sortedByDescending { it.length() }
        }
    }

    /** Removes characters that file systems reject and trims the length. */
    fun cleanName(name: String): String = FileNames.clean(name)

    /** A file in the library that doesn't exist yet: "Name", "Name (2)", ... */
    fun newFile(ctx: Context, baseName: String): File {
        val base = cleanName(baseName)
        var f = File(dir(ctx), "$base.pdf")
        var i = 2
        while (f.exists()) { f = File(dir(ctx), "$base ($i).pdf"); i++ }
        return f
    }

    fun scanName(): String = "Scan " + SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.US).format(Date())

    fun rename(ctx: Context, file: File, newName: String): File? {
        val target = File(dir(ctx), cleanName(newName) + ".pdf")
        if (target.exists() && target != file) return null
        if (!file.renameTo(target)) return null
        if (target != file) { forgetCaches(ctx, file); EditDrafts.renamed(ctx, file, target) }
        PhoneCopy.syncSoon(ctx)
        return target
    }

    /** Deletes a library file with its previews and unsaved changes. */
    fun delete(ctx: Context, file: File) {
        file.delete()
        forgetCaches(ctx, file)
        EditDrafts.forget(ctx, file)
        PhoneCopy.syncSoon(ctx)
    }

    /** Writes into a temporary file first and swaps it in, so a failure never leaves half a PDF. */
    fun replaceAtomically(target: File, write: (File) -> Unit) {
        val tmp = File(target.parentFile, ".${target.name}.tmp")
        try {
            write(tmp)
            if (!tmp.exists() || tmp.length() == 0L) throw IllegalStateException("Nothing was written")
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    fun displayName(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    fun size(ctx: Context, uri: Uri): Long? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }.getOrNull()

    /** Copies at most [maxBytes]; past that it stops with [com.stealthpdf.core.TooLargeException]. */
    fun copyIn(input: InputStream, target: File, maxBytes: Long): Long =
        input.use { i -> target.outputStream().use { o -> copyLimited(i, o, maxBytes) } }

    /** Forgets everything cached about a library file: its preview pictures and any shared copy. */
    fun forgetCaches(ctx: Context, file: File) {
        PdfPages.forgetThumbnails(file, ctx.cacheDir)
        runCatching { File(ShareProvider.shareDir(ctx), file.name).delete() }
    }

    /**
     * Earlier versions kept unsaved scans in the cache. Moves them to [draftDir] before anything
     * else runs, so the system can't clear them. Quick: both folders are on the same storage.
     */
    fun moveOldDrafts(ctx: Context) {
        runCatching {
            tmpDir(ctx).listFiles { f -> f.isDirectory && f.name.startsWith(ScanDrafts.PREFIX) }?.forEach { old ->
                val to = File(draftDir(ctx), old.name)
                if (!to.exists() && !old.renameTo(to)) {
                    if (old.copyRecursively(to, overwrite = false)) old.deleteRecursively()
                }
            }
        }
    }

    /**
     * Startup sweep. Removes cache files that no longer belong to anything: previews of deleted
     * PDFs, shared copies a day old (a receiving app may read them much later), placed-signature
     * copies from older versions, and work files older than a day. Unsaved scans and changes
     * are not in the cache and are kept until the person saves or discards them.
     */
    fun sweepCaches(ctx: Context) {
        val now = System.currentTimeMillis()
        runCatching {
            tmpDir(ctx).listFiles()?.forEach {
                if (it.name.startsWith(ScanDrafts.PREFIX)) return@forEach // moved by moveOldDrafts
                if (it.name.startsWith("placed_sig_") || now - it.lastModified() > 86_400_000L) it.deleteRecursively()
            }
        }
        runCatching { EditDrafts.sweep(ctx) }
        runCatching {
            ShareProvider.shareDir(ctx).listFiles()?.forEach { if (now - it.lastModified() > 86_400_000L) it.deleteRecursively() }
        }
        runCatching {
            val live = list(ctx, Sort.NAME).map { PdfPages.thumbPrefix(it) }.toSet()
            File(ctx.cacheDir, "thumbs").listFiles()?.forEach { t ->
                if (live.none { t.name.startsWith(it) }) t.delete()
            }
        }
    }

    fun isPdf(file: File): Boolean = runCatching {
        file.inputStream().use { s ->
            val head = ByteArray(1024)
            val n = s.read(head)
            n > 4 && String(head, 0, n, Charsets.ISO_8859_1).contains("%PDF-")
        }
    }.getOrDefault(false)
}
