package com.stealthpdf.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** A point in image pixels. */
data class Pt(val x: Double, val y: Double) {
    operator fun plus(o: Pt) = Pt(x + o.x, y + o.y)
    operator fun minus(o: Pt) = Pt(x - o.x, y - o.y)
    operator fun times(f: Double) = Pt(x * f, y * f)
    fun dist(o: Pt) = hypot(x - o.x, y - o.y)
}

/**
 * The four corners of a page in an image, always kept in the order
 * top-left, top-right, bottom-right, bottom-left.
 */
data class Quad(val tl: Pt, val tr: Pt, val br: Pt, val bl: Pt) {

    val corners: List<Pt> get() = listOf(tl, tr, br, bl)

    fun scaled(f: Double) = Quad(tl * f, tr * f, br * f, bl * f)

    fun withCorner(index: Int, p: Pt): Quad = when (index) {
        0 -> copy(tl = p)
        1 -> copy(tr = p)
        2 -> copy(br = p)
        else -> copy(bl = p)
    }

    /** Area by the shoelace formula (always positive). */
    fun area(): Double {
        val c = corners
        var s = 0.0
        for (i in 0..3) {
            val a = c[i]
            val b = c[(i + 1) % 4]
            s += a.x * b.y - b.x * a.y
        }
        return abs(s) / 2.0
    }

    /** True when the four corners make a convex shape with no crossing sides. */
    fun isConvex(): Boolean {
        val c = corners
        var sign = 0
        for (i in 0..3) {
            val a = c[i]
            val b = c[(i + 1) % 4]
            val d = c[(i + 2) % 4]
            val cross = (b.x - a.x) * (d.y - b.y) - (b.y - a.y) * (d.x - b.x)
            if (abs(cross) < 1e-9) return false
            val s = if (cross > 0) 1 else -1
            if (sign == 0) sign = s else if (s != sign) return false
        }
        return true
    }

    /**
     * Size of the straightened page in pixels: the longer of each pair of opposite sides,
     * so no detail is lost.
     */
    fun outputSize(): Pair<Int, Int> {
        val w = max(tl.dist(tr), bl.dist(br))
        val h = max(tl.dist(bl), tr.dist(br))
        return Pair(max(1, w.roundToInt()), max(1, h.roundToInt()))
    }

    /** Keeps every corner inside a width x height image. */
    fun clampedTo(width: Int, height: Int): Quad {
        fun c(p: Pt) = Pt(p.x.coerceIn(0.0, width.toDouble()), p.y.coerceIn(0.0, height.toDouble()))
        return Quad(c(tl), c(tr), c(br), c(bl))
    }

    companion object {
        /** The whole image, slightly inset so the handles are easy to grab. */
        fun fullImage(width: Int, height: Int, insetFraction: Double = 0.0): Quad {
            val dx = width * insetFraction
            val dy = height * insetFraction
            return Quad(
                Pt(dx, dy), Pt(width - dx, dy),
                Pt(width - dx, height - dy), Pt(dx, height - dy)
            )
        }

        /** Puts four unordered points into top-left, top-right, bottom-right, bottom-left order. */
        fun fromUnordered(points: List<Pt>): Quad {
            require(points.size == 4)
            // Smallest x+y is top-left, largest is bottom-right; smallest y-x is top-right.
            val tl = points.minBy { it.x + it.y }
            val br = points.maxBy { it.x + it.y }
            val rest = points.filter { it !== tl && it !== br }
            if (rest.size != 2) return Quad(points[0], points[1], points[2], points[3])
            val tr = rest.minBy { it.y - it.x }
            val bl = rest.maxBy { it.y - it.x }
            return Quad(tl, tr, br, bl)
        }
    }
}
