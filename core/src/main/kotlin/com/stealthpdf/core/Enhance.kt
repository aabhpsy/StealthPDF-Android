package com.stealthpdf.core

import kotlin.math.max
import kotlin.math.min

/** Look of a scanned page, like the filters in scanner apps. */
enum class ScanFilter(val label: String) {
    ORIGINAL("Original"),
    AUTO_COLOR("Auto color"),
    GRAYSCALE("Gray"),
    BLACK_WHITE("Black & white");
}

/**
 * Cleans up photos of paper: evens out shadows and uneven light so the paper turns white,
 * then optionally drops to gray or pure black and white.
 *
 * Works on packed ARGB pixels in place, so the Android side can pass Bitmap.getPixels data.
 */
object Enhance {

    fun apply(pixels: IntArray, width: Int, height: Int, filter: ScanFilter) {
        if (filter == ScanFilter.ORIGINAL) return
        val bg = background(pixels, width, height)
        when (filter) {
            ScanFilter.AUTO_COLOR -> autoColor(pixels, bg)
            ScanFilter.GRAYSCALE -> gray(pixels, bg)
            ScanFilter.BLACK_WHITE -> blackWhite(pixels, bg)
            ScanFilter.ORIGINAL -> Unit
        }
    }

    /**
     * Estimates how bright the paper is at every pixel. Text and lines are dark and thin, so
     * a local maximum over a coarse grid, smoothed, follows the paper and ignores the ink.
     */
    internal fun background(pixels: IntArray, width: Int, height: Int): FloatArray {
        val cell = max(4, max(width, height) / 96)
        val gw = GrayImage.ceilDiv(width, cell)
        val gh = GrayImage.ceilDiv(height, cell)
        // Block brightness: a high percentile-ish value (mean of the block's brighter half
        // would be costlier; the max of 2x2 sub-averages resists single noisy pixels).
        val grid = FloatArray(gw * gh)
        val half = max(1, cell / 2)
        for (gy in 0 until gh) for (gx in 0 until gw) {
            var best = 0f
            var sy = gy * cell
            while (sy < min(height, (gy + 1) * cell)) {
                var sx = gx * cell
                while (sx < min(width, (gx + 1) * cell)) {
                    var s = 0
                    var n = 0
                    for (y in sy until min(height, sy + half)) for (x in sx until min(width, sx + half)) {
                        s += GrayImage.luma(pixels[y * width + x]); n++
                    }
                    if (n > 0) best = max(best, s.toFloat() / n)
                    sx += half
                }
                sy += half
            }
            grid[gy * gw + gx] = best
        }
        // Grow bright areas over dark text strokes, then smooth.
        val grown = maxFilter(grid, gw, gh, 2)
        val smooth = boxBlur(boxBlur(grown, gw, gh, 2), gw, gh, 2)

        // Bilinear upsample to full size.
        val out = FloatArray(width * height)
        for (y in 0 until height) {
            val fy = ((y + 0.5f) / cell - 0.5f).coerceIn(0f, (gh - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = min(gh - 1, y0 + 1)
            val ty = fy - y0
            for (x in 0 until width) {
                val fx = ((x + 0.5f) / cell - 0.5f).coerceIn(0f, (gw - 1).toFloat())
                val x0 = fx.toInt()
                val x1 = min(gw - 1, x0 + 1)
                val tx = fx - x0
                val top = smooth[y0 * gw + x0] * (1 - tx) + smooth[y0 * gw + x1] * tx
                val bot = smooth[y1 * gw + x0] * (1 - tx) + smooth[y1 * gw + x1] * tx
                out[y * width + x] = max(24f, top * (1 - ty) + bot * ty)
            }
        }
        return out
    }

    private fun autoColor(pixels: IntArray, bg: FloatArray) {
        // White balance: make the paper itself neutral, so yellowish lamp light turns white.
        var sr = 0.0; var sg = 0.0; var sb = 0.0; var n = 0
        for (i in pixels.indices) {
            val p = pixels[i]
            val gain = 248f / bg[i]
            if (GrayImage.luma(p) * gain < 215f) continue
            sr += ((p shr 16) and 0xFF) * gain
            sg += ((p shr 8) and 0xFF) * gain
            sb += (p and 0xFF) * gain
            n++
        }
        var fr = 1f; var fg = 1f; var fb = 1f
        if (n > pixels.size / 50) {
            val avg = (sr + sg + sb) / (3.0 * n)
            fr = (avg / (sr / n)).toFloat().coerceIn(0.75f, 1.4f)
            fg = (avg / (sg / n)).toFloat().coerceIn(0.75f, 1.4f)
            fb = (avg / (sb / n)).toFloat().coerceIn(0.75f, 1.4f)
        }
        for (i in pixels.indices) {
            val p = pixels[i]
            val gain = 248f / bg[i]
            val r = stretch(((p shr 16) and 0xFF) * gain * fr)
            val g = stretch(((p shr 8) and 0xFF) * gain * fg)
            val b = stretch((p and 0xFF) * gain * fb)
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun gray(pixels: IntArray, bg: FloatArray) {
        for (i in pixels.indices) {
            val v = stretch(GrayImage.luma(pixels[i]) * 248f / bg[i])
            pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
    }

    private fun blackWhite(pixels: IntArray, bg: FloatArray) {
        val norm = IntArray(pixels.size)
        val hist = IntArray(256)
        for (i in pixels.indices) {
            val v = GrayImage.clamp255(GrayImage.luma(pixels[i]) * 248f / bg[i])
            norm[i] = v
            hist[v]++
        }
        val t = otsu(hist).coerceIn(110, 210)
        for (i in pixels.indices) {
            pixels[i] = if (norm[i] > t) -0x1 /* white */ else (0xFF shl 24) /* black */
        }
    }

    /** Lifts near-white paper to white and deepens ink a little. */
    private fun stretch(v: Float): Int {
        val lo = 20f
        val hi = 235f
        return GrayImage.clamp255((v - lo) * 255f / (hi - lo))
    }

    /** Otsu's threshold for a 256-bin histogram. */
    fun otsu(hist: IntArray): Int {
        var total = 0L
        var sum = 0.0
        for (i in 0..255) { total += hist[i]; sum += i.toDouble() * hist[i] }
        if (total == 0L) return 128
        var sumB = 0.0
        var wB = 0L
        var best = 0.0
        var threshold = 128
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0L) continue
            val wF = total - wB
            if (wF == 0L) break
            sumB += t.toDouble() * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > best) { best = between; threshold = t }
        }
        return threshold
    }

    private fun maxFilter(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val out = FloatArray(src.size)
        for (y in 0 until h) for (x in 0 until w) {
            var m = 0f
            for (dy in -r..r) {
                val yy = y + dy
                if (yy !in 0 until h) continue
                for (dx in -r..r) {
                    val xx = x + dx
                    if (xx in 0 until w) m = max(m, src[yy * w + xx])
                }
            }
            out[y * w + x] = m
        }
        return out
    }

    private fun boxBlur(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val out = FloatArray(src.size)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            var n = 0
            for (dy in -r..r) {
                val yy = y + dy
                if (yy !in 0 until h) continue
                for (dx in -r..r) {
                    val xx = x + dx
                    if (xx in 0 until w) { s += src[yy * w + xx]; n++ }
                }
            }
            out[y * w + x] = s / n
        }
        return out
    }
}
