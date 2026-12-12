package com.stealthpdf.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds the edges of a sheet of paper in a photo, without OpenCV.
 *
 * The photo is shrunk to about [WORK_SIZE] pixels, blurred, and its edges found with a
 * Sobel filter. A Hough transform (steered by each edge's direction) collects the strongest
 * straight lines; every pair of roughly horizontal lines is combined with every pair of
 * roughly vertical lines, and the four-sided shape whose sides are best backed by real
 * edges wins. Returns null when nothing page-like is found, so the caller can fall back
 * to the whole photo (the user can always drag the corners).
 */
object EdgeDetector {

    const val WORK_SIZE = 320
    private const val THETA_STEPS = 180
    private const val THETA_WINDOW = 12 // degrees either side of an edge's own direction
    private const val MAX_LINES = 20

    private val cosT = DoubleArray(THETA_STEPS) { cos(it * PI / THETA_STEPS) }
    private val sinT = DoubleArray(THETA_STEPS) { sin(it * PI / THETA_STEPS) }

    /** A straight line x*cos(theta) + y*sin(theta) = rho, theta in whole degrees 0..179. */
    internal data class Line(val theta: Int, val rho: Double, val votes: Int) {
        val horizontal: Boolean get() = theta in 45 until 135
        fun yAt(x: Double) = (rho - x * cosT[theta]) / sinT[theta]
        fun xAt(y: Double) = (rho - y * sinT[theta]) / cosT[theta]
    }

    /** Detects the page in [image]; the answer is in [image]'s own pixel coordinates. */
    fun detect(image: GrayImage): Quad? {
        val small = image.downscaleTo(WORK_SIZE)
        val scale = image.width.toDouble() / small.width
        val found = detectSmall(small.gaussianBlur5()) ?: return null
        return found.scaled(scale).clampedTo(image.width, image.height)
    }

    internal fun detectSmall(img: GrayImage): Quad? {
        val w = img.width
        val h = img.height
        if (w < 16 || h < 16) return null

        // Sobel gradients.
        val mag = FloatArray(w * h)
        val dir = FloatArray(w * h)
        var maxMag = 0f
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val a = img[x - 1, y - 1]; val b = img[x, y - 1]; val c = img[x + 1, y - 1]
                val d = img[x - 1, y];                             val f = img[x + 1, y]
                val g = img[x - 1, y + 1]; val hh = img[x, y + 1]; val i = img[x + 1, y + 1]
                val gx = (c + 2 * f + i) - (a + 2 * d + g)
                val gy = (g + 2 * hh + i) - (a + 2 * b + c)
                val m = sqrt(gx * gx + gy * gy)
                mag[y * w + x] = m
                dir[y * w + x] = atan2(gy, gx)
                if (m > maxMag) maxMag = m
            }
        }
        if (maxMag < 1f) return null

        // Keep the strongest ~12% of edge pixels (but never faint noise).
        val bins = 1024
        val hist = IntArray(bins)
        for (m in mag) hist[min(bins - 1, (m / maxMag * (bins - 1)).toInt())]++
        val keep = (w * h * 0.12).toInt()
        var acc = 0
        var cut = bins - 1
        while (cut > 0 && acc + hist[cut] < keep) { acc += hist[cut]; cut-- }
        val threshold = max(cut.toFloat() / (bins - 1) * maxMag, 40f)

        val edge = BooleanArray(w * h)
        for (k in mag.indices) edge[k] = mag[k] >= threshold

        val lines = houghLines(edge, dir, w, h)
        val horizontals = lines.filter { it.horizontal }
        val verticals = lines.filter { !it.horizontal }
        if (horizontals.size < 2 || verticals.size < 2) return null

        val support = dilate(edge, w, h)
        var best: Quad? = null
        var bestScore = 0.0
        val imgArea = w.toDouble() * h

        for (i in horizontals.indices) for (j in i + 1 until horizontals.size) {
            var top = horizontals[i]
            var bottom = horizontals[j]
            if (top.yAt(w / 2.0) > bottom.yAt(w / 2.0)) { val t = top; top = bottom; bottom = t }
            if (bottom.yAt(w / 2.0) - top.yAt(w / 2.0) < h * 0.2) continue
            for (k in verticals.indices) for (l in k + 1 until verticals.size) {
                var left = verticals[k]
                var right = verticals[l]
                if (left.xAt(h / 2.0) > right.xAt(h / 2.0)) { val t = left; left = right; right = t }
                if (right.xAt(h / 2.0) - left.xAt(h / 2.0) < w * 0.2) continue

                val tl = intersect(top, left) ?: continue
                val tr = intersect(top, right) ?: continue
                val br = intersect(bottom, right) ?: continue
                val bl = intersect(bottom, left) ?: continue
                val q = Quad(tl, tr, br, bl)
                if (q.corners.any { it.x < -0.08 * w || it.x > 1.08 * w || it.y < -0.08 * h || it.y > 1.08 * h }) continue
                if (!q.isConvex()) continue
                val areaFrac = q.area() / imgArea
                if (areaFrac < 0.12) continue
                if (!anglesReasonable(q)) continue

                val sides = listOf(tl to tr, tr to br, br to bl, bl to tl)
                var weighted = 0.0
                var perimeter = 0.0
                var weakest = 1.0
                for ((p, q2) in sides) {
                    val s = sideSupport(p, q2, support, w, h)
                    val len = p.dist(q2)
                    weighted += s * len
                    perimeter += len
                    weakest = min(weakest, s)
                }
                val mean = weighted / perimeter
                if (weakest < 0.25 || mean < 0.45) continue
                val score = mean * (0.6 + 0.4 * sqrt(areaFrac))
                if (score > bestScore) { bestScore = score; best = q }
            }
        }
        return best?.clampedTo(w, h)
    }

    internal fun houghLines(edge: BooleanArray, dir: FloatArray, w: Int, h: Int): List<Line> {
        val rhoMax = sqrt((w * w + h * h).toDouble()).toInt() + 1
        val rhoSize = 2 * rhoMax + 1
        val acc = IntArray(THETA_STEPS * rhoSize)
        for (y in 0 until h) for (x in 0 until w) {
            val k = y * w + x
            if (!edge[k]) continue
            // The gradient points across the edge, which is the line's normal direction.
            var deg = Math.toDegrees(dir[k].toDouble()).roundToInt()
            deg = ((deg % 180) + 180) % 180
            for (dt in -THETA_WINDOW..THETA_WINDOW) {
                val t = ((deg + dt) % 180 + 180) % 180
                val r = (x * cosT[t] + y * sinT[t]).roundToInt() + rhoMax
                acc[t * rhoSize + r]++
            }
        }

        val lines = ArrayList<Line>()
        val minVotes = max(20, min(w, h) / 6)
        var first = 0
        while (lines.size < MAX_LINES) {
            var bestIdx = -1
            var bestVal = 0
            for (idx in acc.indices) if (acc[idx] > bestVal) { bestVal = acc[idx]; bestIdx = idx }
            if (bestIdx < 0 || bestVal < minVotes) break
            if (first == 0) first = bestVal
            if (bestVal < first * 0.12) break
            val t = bestIdx / rhoSize
            val r = bestIdx % rhoSize - rhoMax
            lines.add(Line(t, r.toDouble(), bestVal))
            suppress(acc, t, r, rhoMax, rhoSize)
        }
        return lines
    }

    private fun suppress(acc: IntArray, t: Int, r: Int, rhoMax: Int, rhoSize: Int) {
        val dT = 8
        val dR = 10
        for (dt in -dT..dT) {
            var tt = t + dt
            var rr = r
            // Wrap around: theta just below 0 is theta+180 with the sign of rho flipped.
            if (tt < 0) { tt += 180; rr = -r }
            if (tt >= 180) { tt -= 180; rr = -r }
            for (dr in -dR..dR) {
                val ri = rr + dr + rhoMax
                if (ri in 0 until rhoSize) acc[tt * rhoSize + ri] = 0
            }
        }
    }

    private fun intersect(a: Line, b: Line): Pt? {
        val a1 = cosT[a.theta]; val b1 = sinT[a.theta]
        val a2 = cosT[b.theta]; val b2 = sinT[b.theta]
        val det = a1 * b2 - a2 * b1
        if (abs(det) < 1e-6) return null
        return Pt((a.rho * b2 - b.rho * b1) / det, (a1 * b.rho - a2 * a.rho) / det)
    }

    private fun anglesReasonable(q: Quad): Boolean {
        val c = q.corners
        for (i in 0..3) {
            val p = c[i]
            val a = c[(i + 3) % 4] - p
            val b = c[(i + 1) % 4] - p
            val cosA = (a.x * b.x + a.y * b.y) / (sqrt(a.x * a.x + a.y * a.y) * sqrt(b.x * b.x + b.y * b.y))
            // Interior angle must stay between about 50 and 130 degrees.
            if (abs(cosA) > 0.64) return false
        }
        return true
    }

    private fun sideSupport(p: Pt, q: Pt, support: BooleanArray, w: Int, h: Int): Double {
        val n = max(12, p.dist(q).toInt())
        var hit = 0
        var counted = 0
        for (s in 0 until n) {
            val t = 0.05 + 0.9 * s / (n - 1)
            val x = (p.x + (q.x - p.x) * t).roundToInt()
            val y = (p.y + (q.y - p.y) * t).roundToInt()
            // A side running along the very border of the photo can't show an edge there;
            // count those samples as neutral rather than missing.
            if (x <= 1 || y <= 1 || x >= w - 2 || y >= h - 2) continue
            counted++
            if (support[y * w + x]) hit++
        }
        if (counted < n / 3) return 0.5
        return hit.toDouble() / counted
    }

    private fun dilate(edge: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = BooleanArray(edge.size)
        for (y in 0 until h) for (x in 0 until w) {
            if (!edge[y * w + x]) continue
            for (dy in -1..1) for (dx in -1..1) {
                val xx = x + dx
                val yy = y + dy
                if (xx in 0 until w && yy in 0 until h) out[yy * w + xx] = true
            }
        }
        return out
    }
}
