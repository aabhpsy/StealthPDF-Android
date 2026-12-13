package com.stealthpdf.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AutoFilterTest {
    private val w = 400
    private val h = 520

    private fun argb(r: Int, g: Int, b: Int) =
        (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    /**
     * Yellowish lamp light with a shadow to the right, and lines of dark text with one-pixel
     * colour fringes, drawn [s] times bigger than [w] x [h].
     */
    private fun textPage(seed: Int = 3, s: Int = 1): IntArray {
        val rnd = Random(seed)
        val ww = w * s
        val px = IntArray(ww * h * s)
        for (y in 0 until h * s) for (x in 0 until ww) {
            val light = 1f - (x / s) * 0.0009f
            var r = 225f * light; var g = 210f * light; var b = 170f * light
            val ty = (y / s) % 24
            val inLine = (x / s) in 30..370
            if (ty in 8..11 && inLine && ((x / s) / 7) % 5 != 0) { r *= 0.25f; g *= 0.25f; b *= 0.25f }
            // A camera's colour fringe, one pixel tall, above and below each text line.
            val yy = y % (24 * s)
            if ((yy == 8 * s - 1 || yy == 12 * s) && inLine) { r *= 0.6f; g *= 0.7f; b *= 0.85f }
            val n = rnd.nextInt(-6, 7)
            px[y * ww + x] = argb((r + n).toInt(), (g + n).toInt(), (b + n).toInt())
        }
        return px
    }

    @Test fun printedPageUnderLampLightGoesBlackAndWhite() {
        val px = textPage()
        assertEquals(ScanFilter.BLACK_WHITE, Enhance.apply(px, w, h, ScanFilter.AUTO))
        assertTrue(px.all { it == -1 || it == (0xFF shl 24) })
    }

    @Test fun blueStampKeepsColour() {
        val px = textPage()
        // A blue round stamp, about 1% of the page.
        for (y in 0 until h) for (x in 0 until w) {
            val dx = x - 300; val dy = y - 440
            val d = dx * dx + dy * dy
            if (d in 900..1600) px[y * w + x] = argb(40, 70, 170)
        }
        assertEquals(ScanFilter.AUTO_COLOR, Enhance.apply(px, w, h, ScanFilter.AUTO))
    }

    @Test fun grayPhotoOnPageGoesGray() {
        val px = textPage()
        // A black-and-white photo filling the lower half: smooth mid-tones, under the same lamp.
        for (y in 260 until 500) for (x in 40 until 360) {
            val v = 90 + ((x + y) % 100)
            px[y * w + x] = argb(v, v * 210 / 225, v * 170 / 225)
        }
        assertEquals(ScanFilter.GRAYSCALE, Enhance.apply(px, w, h, ScanFilter.AUTO))
    }

    @Test fun previewAndFullSizeAgree() {
        // The same page at preview size and at full size.
        val a = Enhance.apply(textPage(s = 3), w * 3, h * 3, ScanFilter.AUTO)
        val b = Enhance.apply(textPage(s = 7), w * 7, h * 7, ScanFilter.AUTO)
        assertEquals(ScanFilter.BLACK_WHITE, a)
        assertEquals(a, b)
    }

    @Test fun sharpenDeepensEdgesOnly() {
        val ww = 20; val hh = 20
        val px = IntArray(ww * hh) { i -> if (i % ww < 10) argb(80, 80, 80) else argb(200, 200, 200) }
        val flat = px[5 * ww + 2]
        Enhance.sharpen(px, ww, hh)
        assertEquals(flat, px[5 * ww + 2])
        assertTrue(((px[5 * ww + 9] shr 16) and 0xFF) < 80)
        assertTrue(((px[5 * ww + 10] shr 16) and 0xFF) > 200)
    }
}
