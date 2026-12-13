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

    /** Yellowish lamp light with a shadow to the right, and lines of dark text with colour fringes. */
    private fun textPage(seed: Int = 3): IntArray {
        val rnd = Random(seed)
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val light = 1f - x * 0.0009f
            var r = 225f * light; var g = 210f * light; var b = 170f * light
            val text = y % 24 in 8..11 && x in 30..370 && (x / 7) % 5 != 0
            if (text) { r *= 0.25f; g *= 0.25f; b *= 0.25f }
            // A camera's colour fringe at the top and bottom edge of each text line.
            if ((y % 24 == 7 || y % 24 == 12) && x in 30..370) { r *= 0.6f; g *= 0.7f; b *= 0.85f }
            val n = rnd.nextInt(-6, 7)
            px[y * w + x] = argb((r + n).toInt(), (g + n).toInt(), (b + n).toInt())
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
