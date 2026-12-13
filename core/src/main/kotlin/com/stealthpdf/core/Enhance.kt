package com.stealthpdf.core

import kotlin.math.max
import kotlin.math.min

/** Look of a scanned page, like the filters in scanner apps. */
enum class ScanFilter(val label: String) {
    /** Picks Color, Gray or Black & white for each page by what is on it. */
    AUTO("Auto"),
    ORIGINAL("Original"),
    AUTO_COLOR("Color"),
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

    /** Cleans the page in place and returns the look actually used (Auto resolves to one). */
    fun apply(pixels: IntArray, width: Int, height: Int, filter: ScanFilter): ScanFilter {
        if (filter == ScanFilter.ORIGINAL) return filter
        val bg = background(pixels, width, height)
        val used = if (filter == ScanFilter.AUTO) classifyAtFixedSize(pixels, width, height, bg) else filter
        when (used) {
            ScanFilter.AUTO_COLOR -> { autoColor(pixels, bg); sharpen(pixels, width, height) }
            ScanFilter.GRAYSCALE -> { gray(pixels, bg); sharpen(pixels, width, height) }
            ScanFilter.BLACK_WHITE -> blackWhite(pixels, bg)
            else -> Unit
        }
        return used
    }

    /**
     * Auto decides on a copy about 1000 pixels across, so the small preview and the full-size
     * saved page come to the same answer.
     */
    private fun classifyAtFixedSize(pixels: IntArray, width: Int, height: Int, bg: FloatArray): ScanFilter {
        val k = GrayImage.ceilDiv(max(width, height), 1000)
        if (k <= 1) return classify(pixels, width, height, bg)
        val dw = width / k
        val dh = height / k
        if (dw < 3 || dh < 3) return classify(pixels, width, height, bg)
        val small = IntArray(dw * dh)
        val n = k * k
        for (y in 0 until dh) for (x in 0 until dw) {
            var r = 0; var g = 0; var b = 0
            for (yy in y * k until y * k + k) {
                val row = yy * width
                for (xx in x * k until x * k + k) {
                    val p = pixels[row + xx]
                    r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
                }
            }
            small[y * dw + x] = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
        }
        return classify(small, dw, dh, background(small, dw, dh))
    }

    /**
     * Decides how a page should look, from the photo with its lighting evened out:
     * - real colour (a coloured stamp, logo, blue ink or a photo) keeps colour;
     * - no colour and almost nothing but paper and ink (a printed or written page) goes
     *   black and white, which is the sharpest and smallest;
     * - no colour but shading or pictures goes gray, so the pictures survive.
     */
    fun classify(pixels: IntArray, width: Int, height: Int, bg: FloatArray): ScanFilter {
        val (fr, fg, fb) = paperBalance(pixels, bg)
        // Ink against paper, pixel by pixel (every other one is plenty).
        var mid = 0
        var ink = 0
        var counted = 0
        var i = 0
        while (i < pixels.size) {
            val v = GrayImage.luma(pixels[i]) * 248f / bg[i]
            if (v < 215f) { if (v < 110f) ink++ else mid++ }
            counted++
            i += 2
        }
        if (counted == 0) return ScanFilter.AUTO_COLOR

        // Colour, judged on small blocks (about 350 across the page, whatever the resolution),
        // so the thin coloured fringes cameras leave along black text average away while a
        // stamp, a logo or a pen signature still shows its colour.
        val cell = max(2, max(width, height) / 350)
        var blocks = 0
        var colourful = 0
        var by = 0
        while (by + cell <= height) {
            var bx = 0
            while (bx + cell <= width) {
                var r = 0f; var g = 0f; var b = 0f; var v = 0f
                for (y in by until by + cell) for (x in bx until bx + cell) {
                    val k = y * width + x
                    val p = pixels[k]
                    val gain = 248f / bg[k]
                    r += ((p shr 16) and 0xFF) * gain * fr
                    g += ((p shr 8) and 0xFF) * gain * fg
                    b += (p and 0xFF) * gain * fb
                    v += GrayImage.luma(p) * gain
                }
                val n = (cell * cell).toFloat()
                r /= n; g /= n; b /= n; v /= n
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                if (v < 230f && v > 40f && chroma > 32f) colourful++
                blocks++
                bx += cell
            }
            by += cell
        }
        // A fifth of a percent of the page in clear colour is a stamp, a signature in blue or a logo.
        if (blocks > 0 && colourful * 500 > blocks) return ScanFilter.AUTO_COLOR
        // Text is mostly solid ink with thin soft edges; pictures and shading are mostly mid-tones.
        return if (mid <= ink * 2 + counted / 200) ScanFilter.BLACK_WHITE else ScanFilter.GRAYSCALE
    }

    /** A light unsharp mask on brightness, so text edges and thin lines stand out. */
    internal fun sharpen(pixels: IntArray, w: Int, h: Int, amount: Float = 0.6f) {
        if (w < 3 || h < 3) return
        // Three rows of the original brightness at a time, so big pages need little extra memory.
        fun lumaRow(y: Int, into: FloatArray) { val row = y * w; for (x in 0 until w) into[x] = GrayImage.luma(pixels[row + x]).toFloat() }
        var prev = FloatArray(w).also { lumaRow(0, it) }
        var cur = FloatArray(w).also { lumaRow(1, it) }
        var next = FloatArray(w)
        for (y in 1 until h - 1) {
            lumaRow(y + 1, next)
            val row = y * w
            for (x in 1 until w - 1) {
                val blur = (prev[x - 1] + prev[x] + prev[x + 1] + cur[x - 1] + cur[x] + cur[x + 1] +
                    next[x - 1] + next[x] + next[x + 1]) / 9f
                val d = ((cur[x] - blur) * amount).toInt()
                if (d == 0) continue
                val c = row + x
                val p = pixels[c]
                val r = (((p shr 16) and 0xFF) + d).coerceIn(0, 255)
                val g = (((p shr 8) and 0xFF) + d).coerceIn(0, 255)
                val b = ((p and 0xFF) + d).coerceIn(0, 255)
                pixels[c] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            val t = prev; prev = cur; cur = next; next = t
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

    /** Per-channel gains that make the paper itself neutral, so yellowish lamp light turns white. */
    private fun paperBalance(pixels: IntArray, bg: FloatArray): FloatArray {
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
        return floatArrayOf(fr, fg, fb)
    }

    private fun autoColor(pixels: IntArray, bg: FloatArray) {
        val (fr, fg, fb) = paperBalance(pixels, bg)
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
