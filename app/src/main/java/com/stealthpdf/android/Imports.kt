package com.stealthpdf.android

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.stealthpdf.core.ImportLimits
import com.stealthpdf.core.TooLargeException
import java.io.File

/** Bringing files in: the system file picker, "Open with" and "Share to StealthPDF". */
object Imports {

    const val REQ_PICK = 4101
    const val REQ_EXPORT = 4102

    fun pickIntent(imagesOnly: Boolean = false): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (imagesOnly) "image/*" else "*/*"
            if (!imagesOnly) putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/pdf", "image/*"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }

    fun exportIntent(name: String): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            putExtra(Intent.EXTRA_TITLE, name)
        }

    /** All content addresses carried by a picker result or a share/open intent. */
    fun urisFrom(data: Intent?): List<Uri> {
        if (data == null) return emptyList()
        val out = LinkedHashSet<Uri>()
        data.data?.let { out.add(it) }
        data.clipData?.let { c: ClipData -> for (i in 0 until c.itemCount) c.getItemAt(i).uri?.let { out.add(it) } }
        if (data.action == Intent.ACTION_SEND) {
            val u: Uri? = if (Build.VERSION.SDK_INT >= 33) data.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") data.getParcelableExtra(Intent.EXTRA_STREAM)
            u?.let { out.add(it) }
        }
        if (data.action == Intent.ACTION_SEND_MULTIPLE) {
            val list: List<Uri>? = if (Build.VERSION.SDK_INT >= 33) data.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") data.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            list?.let { out.addAll(it) }
        }
        // Only content addresses that another app granted us; raw file paths are refused.
        return out.filter { it.scheme == "content" }
    }

    class Incoming(val pdfs: List<Pair<File, String>>, val images: List<File>, val skipped: Int, val tooBig: Int = 0) {
        /** A short note about anything that was left out, or null when everything came in. */
        fun leftOutNote(): String? = when {
            tooBig > 0 && skipped > 0 -> "$tooBig item(s) were too large and $skipped weren't PDFs or photos, so they were skipped."
            tooBig > 0 -> "$tooBig item(s) were too large or there wasn't enough space, so they were skipped."
            skipped > 0 -> "$skipped item(s) weren't PDFs or photos and were skipped."
            else -> null
        }
    }

    /**
     * Copies picked or shared items into a private work folder, sorting PDFs from photos.
     * Other apps can send files here, so the number and size of items are capped and
     * every copy stops at the cap, whatever size the sender claimed.
     */
    fun copyIn(activity: Activity, uris: List<Uri>): Incoming {
        val session = File(DocStore.tmpDir(activity), "in_" + System.currentTimeMillis()).apply { mkdirs() }
        val pdfs = ArrayList<Pair<File, String>>()
        val images = ArrayList<File>()
        var skipped = 0
        var tooBig = maxOf(0, uris.size - ImportLimits.MAX_ITEMS)
        var total = 0L
        uris.take(ImportLimits.MAX_ITEMS).forEachIndexed { i, uri ->
            val f = File(session, "item_$i")
            try {
                val claimed = DocStore.size(activity, uri)
                val room = minOf(ImportLimits.MAX_FILE_BYTES, ImportLimits.MAX_TOTAL_BYTES - total,
                    session.usableSpace - 50L * 1024 * 1024)
                if (room <= 0 || (claimed != null && claimed > room)) { tooBig++; return@forEachIndexed }
                val type = activity.contentResolver.getType(uri) ?: ""
                val name = DocStore.displayName(activity, uri) ?: "Document"
                val n = activity.contentResolver.openInputStream(uri)?.let { DocStore.copyIn(it, f, room) } ?: run { skipped++; return@forEachIndexed }
                total += n
                when {
                    type == "application/pdf" || DocStore.isPdf(f) -> pdfs.add(f to name)
                    type.startsWith("image/") || looksLikeImage(f) -> images.add(f)
                    else -> { f.delete(); skipped++ }
                }
            } catch (e: TooLargeException) {
                f.delete(); tooBig++
            } catch (e: Exception) {
                f.delete(); skipped++
            }
        }
        return Incoming(pdfs, images, skipped, tooBig)
    }

    private fun looksLikeImage(f: File): Boolean {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.path, o)
        return o.outWidth > 0 && o.outHeight > 0
    }
}
