package com.stealthpdf.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import com.stealthpdf.core.EdgeDetector
import com.stealthpdf.core.Enhance
import com.stealthpdf.core.GrayImage
import com.stealthpdf.core.Pt
import com.stealthpdf.core.Quad
import com.stealthpdf.core.ScanFilter
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Turns a camera photo into a clean, straight page image. */
object ScanProcessor {

    /** Longest side of finished pages: about 300 dpi for an A4 sheet. */
    const val PAGE_MAX = 3000
    const val PREVIEW_MAX = 1600

    fun exifRotation(file: File): Int = runCatching {
        when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }.getOrDefault(0)

    /** Decodes a photo upright (following its EXIF turn), with the long side at most [maxSide]. */
    fun decodeUpright(file: File, maxSide: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0) throw IllegalArgumentException("This picture couldn't be read")
        val opts = BitmapFactory.Options().apply {
            inSampleSize = GrayImage.sampleSizeFor(bounds.outWidth, bounds.outHeight, maxSide)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp = BitmapFactory.decodeFile(file.path, opts) ?: throw IllegalArgumentException("This picture couldn't be read")
        val longSide = max(bmp.width, bmp.height)
        if (longSide > maxSide) {
            val f = maxSide.toFloat() / longSide
            val s = Bitmap.createScaledBitmap(bmp, max(1, (bmp.width * f).roundToInt()), max(1, (bmp.height * f).roundToInt()), true)
            if (s !== bmp) bmp.recycle()
            bmp = s
        }
        val rot = exifRotation(file)
        if (rot != 0) {
            val m = Matrix().apply { postRotate(rot.toFloat()) }
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (r !== bmp) bmp.recycle()
            bmp = r
        }
        return bmp
    }

    /** Finds the page; the answer is scaled 0..1 by the bitmap's width and height. */
    fun detect(bmp: Bitmap): Quad {
        val small = if (max(bmp.width, bmp.height) > 640) {
            val f = 640f / max(bmp.width, bmp.height)
            Bitmap.createScaledBitmap(bmp, max(1, (bmp.width * f).toInt()), max(1, (bmp.height * f).toInt()), true)
        } else bmp
        val px = IntArray(small.width * small.height)
        small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
        val q = EdgeDetector.detect(GrayImage.fromArgb(px, small.width, small.height))
        val w = small.width.toDouble()
        val h = small.height.toDouble()
        if (small !== bmp) small.recycle()
        val found = q ?: Quad.fullImage(w.toInt(), h.toInt(), 0.0)
        return normalize(found, w, h)
    }

    fun normalize(q: Quad, w: Double, h: Double) =
        Quad(Pt(q.tl.x / w, q.tl.y / h), Pt(q.tr.x / w, q.tr.y / h), Pt(q.br.x / w, q.br.y / h), Pt(q.bl.x / w, q.bl.y / h))

    fun denormalize(q: Quad, w: Double, h: Double) =
        Quad(Pt(q.tl.x * w, q.tl.y * h), Pt(q.tr.x * w, q.tr.y * h), Pt(q.br.x * w, q.br.y * h), Pt(q.bl.x * w, q.bl.y * h))

    /**
     * Straightens [src] along [quadNorm], turns it by [rotation] and applies [filter].
     * [maxSide] caps the output's long side.
     */
    fun render(src: Bitmap, quadNorm: Quad, rotation: Int, filter: ScanFilter, maxSide: Int): Bitmap =
        renderLook(src, quadNorm, rotation, filter, maxSide).first

    /** Like [render], and also says which look was used (Auto picks one per page). */
    fun renderLook(src: Bitmap, quadNorm: Quad, rotation: Int, filter: ScanFilter, maxSide: Int): Pair<Bitmap, ScanFilter> {
        val q = denormalize(quadNorm, src.width.toDouble(), src.height.toDouble())
        var (ow, oh) = q.outputSize()
        val longSide = max(ow, oh)
        if (longSide > maxSide) {
            val f = maxSide.toDouble() / longSide
            ow = max(1, (ow * f).roundToInt()); oh = max(1, (oh * f).roundToInt())
        }
        val out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        val m = Matrix()
        val srcPts = floatArrayOf(
            q.tl.x.toFloat(), q.tl.y.toFloat(), q.tr.x.toFloat(), q.tr.y.toFloat(),
            q.br.x.toFloat(), q.br.y.toFloat(), q.bl.x.toFloat(), q.bl.y.toFloat()
        )
        val dstPts = floatArrayOf(0f, 0f, ow.toFloat(), 0f, ow.toFloat(), oh.toFloat(), 0f, oh.toFloat())
        if (!m.setPolyToPoly(srcPts, 0, dstPts, 0, 4)) {
            // Degenerate corners: fall back to a plain scale of the whole picture.
            m.setScale(ow.toFloat() / src.width, oh.toFloat() / src.height)
        }
        Canvas(out).apply {
            drawColor(android.graphics.Color.WHITE)
            drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
        var result = out
        val rot = ((rotation % 360) + 360) % 360
        if (rot != 0) {
            val rm = Matrix().apply { postRotate(rot.toFloat()) }
            result = Bitmap.createBitmap(out, 0, 0, out.width, out.height, rm, true)
            if (result !== out) out.recycle()
        }
        var used = filter
        if (filter != ScanFilter.ORIGINAL) {
            val w = result.width
            val h = result.height
            val px = IntArray(w * h)
            result.getPixels(px, 0, w, 0, 0, w, h)
            used = Enhance.apply(px, w, h, filter)
            if (!result.isMutable) {
                val c = result.copy(Bitmap.Config.ARGB_8888, true)
                result.recycle()
                result = c
            }
            result.setPixels(px, 0, w, 0, 0, w, h)
        }
        return result to used
    }

    /** Full-quality page written to [dir]; black-and-white pages are kept lossless (PNG). */
    fun finishPage(photo: File, quadNorm: Quad, rotation: Int, filter: ScanFilter, dir: File, index: Int): PdfOps.ScanPage {
        val src = decodeUpright(photo, min(4000, PAGE_MAX + 600))
        val (page, used) = try { renderLook(src, quadNorm, rotation, filter, PAGE_MAX) } finally { src.recycle() }
        val bw = used == ScanFilter.BLACK_WHITE
        val out = File(dir, "final_%03d.%s".format(index, if (bw) "png" else "jpg"))
        out.outputStream().use {
            if (bw) page.compress(Bitmap.CompressFormat.PNG, 100, it)
            else page.compress(Bitmap.CompressFormat.JPEG, 90, it)
        }
        page.recycle()
        return PdfOps.ScanPage(out, bw)
    }
}
