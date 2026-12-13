package com.stealthpdf.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

class SignatureCleanTest {
    private val w = 600
    private val h = 400

    /** Off-white paper under uneven lamp light, a wavy pen stroke, and some dust. */
    private fun photo(withInk: Boolean = true, ink: Int = 0x2A3550): IntArray {
        val rnd = Random(7)
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val light = 0.70f + 0.25f * x / w + 0.05f * y / h
            val noise = rnd.nextInt(-6, 7)
            val r = ((236 * light) + noise).toInt().coerceIn(0, 255)
            val g = ((230 * light) + noise).toInt().coerceIn(0, 255)
            val b = ((214 * light) + noise).toInt().coerceIn(0, 255)
            px[y * w + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        if (withInk) {
            for (x in 150 until 450) {
                val cy = 200 + (40 * sin(x / 18.0)).toInt()
                for (dy in -2..2) for (dx in 0..1) px[(cy + dy) * w + x + dx] = (0xFF shl 24) or ink
            }
        }
        // Single dark specks far from the signature.
        for ((sx, sy) in listOf(20 to 20, 580 to 30, 30 to 380)) px[sy * w + sx] = 0xFF101010.toInt()
        return px
    }

    @Test fun cropsToTheSignatureAndClearsThePaper() {
        val box = SignatureClean.inkBox(photo(), w, h)
        assertNotNull(box)
        box!!
        assertTrue("left $box", box.left in 120..150)
        assertTrue("right $box", box.right in 451..480)
        assertTrue("top $box", box.top in 130..160)
        assertTrue("bottom $box", box.bottom in 240..275)

        val img = SignatureClean.clean(photo(), w, h, SignatureClean.Ink.ORIGINAL)!!
        assertEquals(box.width, img.width)
        // Paper in the corners is fully see-through; the stroke is solid.
        assertEquals(0, img.pixels[0] ushr 24)
        assertEquals(0, img.pixels[img.pixels.size - 1] ushr 24)
        val solid = img.pixels.count { (it ushr 24) == 255 }
        assertTrue("solid $solid", solid > 1500)
    }

    @Test fun chosenInkColourIsUsed() {
        val img = SignatureClean.clean(photo(), w, h, SignatureClean.Ink.BLUE)!!
        val inked = img.pixels.filter { (it ushr 24) > 200 }
        assertTrue(inked.isNotEmpty())
        assertTrue(inked.all { (it and 0xFFFFFF) == 0x1A3FA0 })
    }

    @Test fun blankPaperHasNoSignature() {
        assertNull(SignatureClean.inkBox(photo(withInk = false), w, h))
        assertNull(SignatureClean.clean(photo(withInk = false), w, h, SignatureClean.Ink.BLACK))
    }
}
