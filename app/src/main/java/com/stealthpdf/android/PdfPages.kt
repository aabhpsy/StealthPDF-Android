package com.stealthpdf.android

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import java.io.Closeable
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Draws PDF pages to bitmaps with Android's built-in renderer. It can't open files that need
 * a password; those are unlocked first (with the user's password) before viewing.
 */
class PdfPages(val file: File) : Closeable {
    private val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer: PdfRenderer = try {
        PdfRenderer(pfd)
    } catch (e: Exception) {
        pfd.close(); throw e
    }
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    val count: Int get() = renderer.pageCount

    /** Page size in points as it is displayed (the renderer already applies the page's turn). */
    fun size(index: Int): Pair<Int, Int> = synchronized(LOCK) {
        renderer.openPage(index).use { Pair(it.width, it.height) }
    }

    /** The picture [render] already made for these settings, if it is still kept. */
    fun cached(index: Int, widthPx: Int, extraRotation: Int = 0): Bitmap? =
        cache.get("$index/$widthPx/$extraRotation")

    /** Renders a page [widthPx] wide, turned by [extraRotation] degrees (for unsaved edits). */
    fun render(index: Int, widthPx: Int, extraRotation: Int = 0): Bitmap {
        val key = "$index/$widthPx/$extraRotation"
        cache.get(key)?.let { if (!it.isRecycled) return it }
        val bmp = synchronized(LOCK) {
            renderer.openPage(index).use { page ->
                val turned = extraRotation % 180 != 0
                val pw = page.width.toFloat()
                val ph = page.height.toFloat()
                // Width on screen corresponds to the page's height when turned sideways.
                val scale = widthPx / (if (turned) ph else pw)
                val bw = max(1, ((if (turned) ph else pw) * scale).roundToInt())
                val bh = max(1, ((if (turned) pw else ph) * scale).roundToInt())
                val out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                out.eraseColor(Color.WHITE)
                val m = Matrix()
                m.postScale(scale, scale)
                when ((extraRotation % 360 + 360) % 360) {
                    90 -> { m.postRotate(90f); m.postTranslate(bw.toFloat(), 0f) }
                    180 -> { m.postRotate(180f); m.postTranslate(bw.toFloat(), bh.toFloat()) }
                    270 -> { m.postRotate(270f); m.postTranslate(0f, bh.toFloat()) }
                }
                page.render(out, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                out
            }
        }
        cache.put(key, bmp)
        return bmp
    }

    override fun close() {
        synchronized(LOCK) {
            runCatching { renderer.close() }
            runCatching { pfd.close() }
        }
        cache.evictAll()
    }

    companion object {
        /** PDFium isn't safe to use from two threads at once, even on different files. */
        val LOCK = Any()

        /** Previews are named after the file, so they can be found and removed with it. */
        fun thumbPrefix(file: File): String {
            val h = java.security.MessageDigest.getInstance("SHA-256").digest(file.name.toByteArray(Charsets.UTF_8))
            return "t" + h.take(12).joinToString("") { "%02x".format(it) } + "_"
        }

        fun forgetThumbnails(file: File, cacheDir: File) {
            File(cacheDir, "thumbs").listFiles()?.forEach { if (it.name.startsWith(thumbPrefix(file))) it.delete() }
        }

        /** A small picture of page 1 for the library list, cached on disk by file and date. */
        fun thumbnail(file: File, cacheDir: File, widthPx: Int): Bitmap? {
            val dir = File(cacheDir, "thumbs").apply { mkdirs() }
            val key = File(dir, "${thumbPrefix(file)}${file.lastModified()}_${file.length()}_$widthPx.png")
            if (key.exists()) android.graphics.BitmapFactory.decodeFile(key.path)?.let { return it }
            // The file changed since its last preview: drop the old pictures.
            dir.listFiles()?.forEach { if (it.name.startsWith(thumbPrefix(file)) && it != key) it.delete() }
            return try {
                PdfPages(file).use { p ->
                    if (p.count == 0) return null
                    val b = p.render(0, widthPx).copy(Bitmap.Config.ARGB_8888, false)
                    key.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    b
                }
            } catch (e: Exception) {
                null
            }
        }
    }
}
