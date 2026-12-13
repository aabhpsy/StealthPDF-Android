package com.stealthpdf.core

import kotlin.math.max
import kotlin.math.min

/**
 * Turns a photo of a signature on paper into ink on a see-through background, cropped
 * close, ready to place on a PDF like a hand-drawn signature.
 *
 * Works on packed ARGB pixels (as Bitmap.getPixels gives them) and returns new pixels whose
 * alpha carries the ink, not premultiplied, as Bitmap.setPixels expects.
 */
object SignatureClean {

    enum class Ink(val label: String, val argb: Int) {
        ORIGINAL("As written", 0),
        BLACK("Black", 0xFF111111.toInt()),
        BLUE("Blue", 0xFF1A3FA0.toInt());
    }

    class Image(val pixels: IntArray, val width: Int, val height: Int)

    /** A rectangle in pixels; [right] and [bottom] are exclusive. */
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
    }

    /** How solid each pixel's ink is (0..255), and the paper-brightness gains used. */
    private class InkMap(val alpha: IntArray, val gain: FloatArray, val box: Box)

    /** Where the ink is, with a small margin, or null when the picture shows no writing. */
    fun inkBox(pixels: IntArray, width: Int, height: Int): Box? = inkMap(pixels, width, height)?.box

    /** The cleaned, cropped signature, or null when the picture shows no writing. */
    fun clean(pixels: IntArray, width: Int, height: Int, ink: Ink): Image? {
        val map = inkMap(pixels, width, height) ?: return null
        val b = map.box
        val out = IntArray(b.width * b.height)
        for (y in b.top until b.bottom) for (x in b.left until b.right) {
            val i = y * width + x
            val a = map.alpha[i]
            val rgb = if (a == 0) 0 else if (ink != Ink.ORIGINAL) ink.argb and 0xFFFFFF else {
                // The pen's own colour, with the paper's light taken out and made a little richer.
                val p = pixels[i]
                val g = map.gain[i]
                fun ch(c: Int) = GrayImage.clamp255((c * g - 30f) * 255f / 200f)
                (ch((p shr 16) and 0xFF) shl 16) or (ch((p shr 8) and 0xFF) shl 8) or ch(p and 0xFF)
            }
            out[(y - b.top) * b.width + (x - b.left)] = (a shl 24) or rgb
        }
        return Image(out, b.width, b.height)
    }

    private fun inkMap(pixels: IntArray, w: Int, h: Int): InkMap? {
        val n = w * h
        if (w < 8 || h < 8) return null
        val bg = Enhance.background(pixels, w, h)
        val gain = FloatArray(n)
        val norm = IntArray(n)
        val hist = IntArray(256)
        for (i in 0 until n) {
            gain[i] = 248f / bg[i]
            val v = GrayImage.clamp255(GrayImage.luma(pixels[i]) * gain[i])
            norm[i] = v
            hist[v]++
        }
        // Too little dark ink on the page: nothing to use.
        var dark = 0
        for (v in 0 until 150) dark += hist[v]
        if (dark < max(24, n / 4000)) return null

        // With the paper evened out to about 248, ink fades from solid to clear between these
        // two levels. Fixed levels suit a signature, which is a small part of the picture.
        val hi = 210
        val lo = 140
        val alpha = IntArray(n)
        val strong = BooleanArray(n)
        var strongCount = 0
        for (i in 0 until n) {
            var a = (hi - norm[i]) * 255 / (hi - lo)
            a = a.coerceIn(0, 255)
            if (a < 40) a = 0
            alpha[i] = a
            if (a >= 128) { strong[i] = true; strongCount++ }
        }
        if (strongCount < 24) return null

        // Drop specks of dust and paper grain: small islands of solid ink.
        val minArea = max(4, strongCount / 2000)
        val kept = BooleanArray(n)
        val label = IntArray(n) // 0 = not visited
        val stack = IntArray(n)
        val members = IntArray(n)
        var next = 1
        for (start in 0 until n) {
            if (!strong[start] || label[start] != 0) continue
            var sp = 0
            var count = 0
            stack[sp++] = start
            label[start] = next
            while (sp > 0) {
                val i = stack[--sp]
                members[count++] = i
                val x = i % w
                val y = i / w
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val j = ny * w + nx
                    if (strong[j] && label[j] == 0) { label[j] = next; stack[sp++] = j }
                }
            }
            if (count >= minArea) for (k in 0 until count) kept[members[k]] = true
            next++
        }

        // Keep only ink close to the kept strokes (their soft edges), and find the bounds.
        val near = dilate(kept, w, h, 2)
        var l = w; var t2 = h; var r = -1; var b = -1
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (!near[i]) { alpha[i] = 0; continue }
            if (kept[i]) {
                if (x < l) l = x
                if (x > r) r = x
                if (y < t2) t2 = y
                if (y > b) b = y
            }
        }
        if (r < 0) return null
        val margin = max(4, max(r - l, b - t2) * 3 / 100)
        val box = Box(max(0, l - margin), max(0, t2 - margin), min(w, r + 1 + margin), min(h, b + 1 + margin))
        return InkMap(alpha, gain, box)
    }

    /** Grows a mask by [r] pixels in every direction (a square neighbourhood). */
    private fun dilate(src: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
        val tmp = BooleanArray(src.size)
        for (y in 0 until h) {
            val row = y * w
            var last = -r - 1 // last set column seen
            for (x in 0 until w) {
                if (src[row + x]) last = x
                if (x - last <= r) tmp[row + x] = true
            }
            last = w + r + 1
            for (x in w - 1 downTo 0) {
                if (src[row + x]) last = x
                if (last - x <= r) tmp[row + x] = true
            }
        }
        val out = BooleanArray(src.size)
        for (x in 0 until w) {
            var last = -r - 1
            for (y in 0 until h) {
                if (tmp[y * w + x]) last = y
                if (y - last <= r) out[y * w + x] = true
            }
            last = h + r + 1
            for (y in h - 1 downTo 0) {
                if (tmp[y * w + x]) last = y
                if (last - y <= r) out[y * w + x] = true
            }
        }
        return out
    }
}
