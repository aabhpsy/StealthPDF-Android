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

    @Test fun loneDotsGoAndPinholesFill() {
        val w = 12; val h = 12
        val ink = BooleanArray(w * h)
        ink[2 * w + 2] = true                      // a lone dot
        ink[8 * w + 2] = true; ink[8 * w + 3] = true  // a lone pair
        for (y in 4..8) for (x in 6..10) ink[y * w + x] = true  // a solid stroke...
        ink[6 * w + 8] = false                     // ...with a pinhole
        Enhance.despeckle(ink, w, h)
        assertTrue(!ink[2 * w + 2])
        assertTrue(!ink[8 * w + 2] && !ink[8 * w + 3])
        assertTrue(ink[6 * w + 8])
        assertTrue(ink[4 * w + 6] && ink[8 * w + 10])
    }

    @Test fun faintInkTouchingALetterIsKept() {
        val w = 10; val h = 3
        val norm = IntArray(w * h) { 248 }
        val ink = BooleanArray(w * h)
        ink[1 * w + 2] = true; ink[1 * w + 4] = true
        norm[1 * w + 3] = 160   // faint, between ink: kept
        norm[1 * w + 8] = 160   // faint, alone: stays paper
        Enhance.rescueFaintInk(ink, norm, w, h, 170)
        assertTrue(ink[1 * w + 3])
        assertTrue(!ink[1 * w + 8])
    }

    @Test fun sharpeningLeavesPaperGrainAlone() {
        val w = 3200; val h = 40
        val rnd = Random(5)
        val px = IntArray(w * h) { val v = 238 + rnd.nextInt(-1, 2); argb(v, v, v) }
        val before = px.copyOf()
        Enhance.sharpen(px, w, h)
        assertTrue(px.contentEquals(before))
    }

    @Test fun sharpeningDeepensAThickStroke() {
        val w = 3200; val h = 60
        // A soft-edged stroke 6 pixels wide, as a camera sees a letter on a large page.
        fun v(x: Int) = when (x % 40) { in 0..13 -> 240; 14 -> 190; in 15..20 -> 80; 21 -> 190; else -> 240 }
        val px = IntArray(w * h) { i -> val c = v(i % w); argb(c, c, c) }
        Enhance.sharpen(px, w, h)
        val mid = 30 * w + 40 * 10
        assertTrue(((px[mid + 15] shr 8) and 0xFF) < 80)   // stroke edge gets darker
        assertTrue(((px[mid + 13] shr 8) and 0xFF) >= 240) // paper beside it stays light
    }

    /** Paper with gray, worn print (like a dot-matrix bank statement) and a blue logo. */
    private fun fadedPrint(): IntArray {
        val rnd = Random(21)
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var v = 232
            val ty = y % 22
            if (ty in 8..10 && x in 30..370 && (x / 6) % 4 != 0) v = 160
            val n = rnd.nextInt(-4, 5)
            px[y * w + x] = if (y in 10..40 && x in 20..80) argb(40, 70, 170) else argb(v + n, v + n, v + n)
        }
        return px
    }

    private fun lum(p: Int) = GrayImage.luma(p)

    @Test fun fadedPrintGetsDarkerAndPaperStaysWhite() {
        val plain = fadedPrint()
        val printAt = (75 * w) + 200 // a pixel of print, away from the logo
        val paperAt = (15 * w) + 200
        val before = lum(plain[printAt])
        Enhance.apply(plain, w, h, ScanFilter.AUTO_COLOR)
        assertTrue("print darkened: was $before, now ${lum(plain[printAt])}", lum(plain[printAt]) < 120)
        assertTrue("paper stays white: ${lum(plain[paperAt])}", lum(plain[paperAt]) >= 245)
        val logo = plain[25 * w + 50]
        val r = (logo shr 16) and 0xFF; val b = logo and 0xFF
        assertTrue("logo keeps a bright blue: $r, $b", b > 150 && b > r + 90)
    }

    @Test fun picturesKeepTheirTones() {
        // A detailed photo fills the page: nothing is deepened.
        val rnd = Random(5)
        val px = IntArray(w * h) { val v = rnd.nextInt(60, 200); argb(v, v, v) }
        assertEquals(0f, Enhance.textBoost(px, Enhance.background(px, w, h)), 0.01f)
    }
}
