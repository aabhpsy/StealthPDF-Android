package com.stealthpdf.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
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
    fun cleanName(name: String): String {
        var n = name.trim().removeSuffix(".pdf").removeSuffix(".PDF")
        n = n.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), " ").replace(Regex("\\s+"), " ").trim()
        if (n.isEmpty() || n == "." || n == "..") n = "Document"
        return n.take(80)
    }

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
        return if (file.renameTo(target)) target else null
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

    fun copyIn(input: InputStream, target: File) {
        input.use { i -> target.outputStream().use { o -> i.copyTo(o) } }
    }

    fun isPdf(file: File): Boolean = runCatching {
        file.inputStream().use { s ->
            val head = ByteArray(1024)
            val n = s.read(head)
            n > 4 && String(head, 0, n, Charsets.ISO_8859_1).contains("%PDF-")
        }
    }.getOrDefault(false)
}
