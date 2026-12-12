package com.stealthpdf.core

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** An 8-bit style grayscale image held as floats (0 = black, 255 = white). */
class GrayImage(val width: Int, val height: Int, val data: FloatArray = FloatArray(width * height)) {

    init {
        require(width > 0 && height > 0 && data.size == width * height)
    }

    operator fun get(x: Int, y: Int): Float = data[y * width + x]

    /** Shrinks the image by averaging blocks so the longer side is at most [maxSide]. */
    fun downscaleTo(maxSide: Int): GrayImage {
        val longSide = max(width, height)
        if (longSide <= maxSide) return this
        val f = longSide.toDouble() / maxSide
        val nw = max(1, (width / f).toInt())
        val nh = max(1, (height / f).toInt())
        val out = FloatArray(nw * nh)
        for (y in 0 until nh) {
            val y0 = (y * height) / nh
            val y1 = max(y0 + 1, ((y + 1) * height) / nh)
            for (x in 0 until nw) {
                val x0 = (x * width) / nw
                val x1 = max(x0 + 1, ((x + 1) * width) / nw)
                var s = 0f
                for (yy in y0 until y1) {
                    val row = yy * width
                    for (xx in x0 until x1) s += data[row + xx]
                }
                out[y * nw + x] = s / ((y1 - y0) * (x1 - x0))
            }
        }
        return GrayImage(nw, nh, out)
    }

    /** 5x5 Gaussian blur (separable 1-4-6-4-1 kernel), edges clamped. */
    fun gaussianBlur5(): GrayImage {
        val k = floatArrayOf(1f, 4f, 6f, 4f, 1f)
        val tmp = FloatArray(data.size)
        val out = FloatArray(data.size)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                var s = 0f
                for (i in -2..2) {
                    val xx = (x + i).coerceIn(0, width - 1)
                    s += data[row + xx] * k[i + 2]
                }
                tmp[row + x] = s / 16f
            }
        }
        for (y in 0 until height) {
            for (x in 0 until width) {
                var s = 0f
                for (i in -2..2) {
                    val yy = (y + i).coerceIn(0, height - 1)
                    s += tmp[yy * width + x] * k[i + 2]
                }
                out[y * width + x] = s / 16f
            }
        }
        return GrayImage(width, height, out)
    }

    companion object {
        /** Builds a grayscale image from packed ARGB pixels (as Android's Bitmap.getPixels gives). */
        fun fromArgb(pixels: IntArray, width: Int, height: Int): GrayImage {
            val out = FloatArray(width * height)
            for (i in out.indices) out[i] = luma(pixels[i]).toFloat()
            return GrayImage(width, height, out)
        }

        fun luma(argb: Int): Int {
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            return (r * 77 + g * 150 + b * 29) shr 8
        }

        /** A scale factor that makes the longer side about [target] pixels when decoding. */
        fun sampleSizeFor(width: Int, height: Int, target: Int): Int {
            var s = 1
            while (max(width, height) / (s * 2) >= target) s *= 2
            return s
        }

        internal fun ceilDiv(a: Int, b: Int) = ceil(a.toDouble() / b).toInt()
        internal fun clamp255(v: Float): Int = min(255, max(0, (v + 0.5f).toInt()))
    }
}
