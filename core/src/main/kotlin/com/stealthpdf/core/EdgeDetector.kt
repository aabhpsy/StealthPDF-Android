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
 * edges wins. A side whose far side still looks like the page (paper with print on it)
 * is a line printed on the page, such as a table border, not the paper's edge: such a quad
 * loses to one that reaches further, up to the photo's own border, so text is never cut off.
 * The winning sides are then fitted again on the sharper, larger picture.
 * Returns null when nothing page-like is found, so the caller can fall back to the whole
 * photo (the user can always drag the corners).
 */
object EdgeDetector {

    const val WORK_SIZE = 320
    private const val THETA_STEPS = 180
    private const val THETA_WINDOW = 12 // degrees either side of an edge's own direction
    private const val MAX_LINES = 28
    /** Edge backing given to a side that runs along the photo's own border, which shows no edge. */
    private const val BORDER_SUPPORT = 0.3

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
        val rough = found.scaled(scale).clampedTo(image.width, image.height)
        if (scale < 1.5) return rough
        return refine(image.gaussianBlur5(), rough, scale).clampedTo(image.width, image.height)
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
        // Capped so a soft paper edge (light paper on a light table) doesn't drop out just
        // because bold print on the page makes much stronger edges.
        val threshold = max(min(cut.toFloat() / (bins - 1) * maxMag, maxMag * 0.2f), 40f)

        val edge = BooleanArray(w * h)
        for (k in mag.indices) edge[k] = mag[k] >= threshold

        val lines = houghLines(edge, dir, w, h)
        // The photo's own border is a candidate side too, for a page that runs off the photo
        // or whose real edge can't be told apart from what is behind it.
        val horizontals = lines.filter { it.horizontal } + listOf(Line(90, 0.0, 0), Line(90, (h - 1).toDouble(), 0))
        val verticals = lines.filter { !it.horizontal } + listOf(Line(0, 0.0, 0), Line(0, (w - 1).toDouble(), 0))
        if (lines.count { it.horizontal } + lines.count { !it.horizontal } < 2) return null

        val support = dilate(edge, w, h)
        val paper = paperLevel(img)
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
                val sideLines = listOf(top, right, bottom, left)
                val borders = sideLines.count { it.votes == 0 }
                // Mostly photo border says nothing about where the page is; the caller falls back to the whole photo.
                if (borders >= 3) continue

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
                // Even with every side fully supported this can't beat the best so far.
                var ceiling = 0.6 + 0.4 * sqrt(areaFrac)
                repeat(borders) { ceiling *= 0.85 }
                if (ceiling <= bestScore) continue

                val sides = listOf(tl to tr, tr to br, br to bl, bl to tl)
                var weighted = 0.0
                var perimeter = 0.0
                var weakest = 1.0
                for ((n, pair) in sides.withIndex()) {
                    val (p, q2) = pair
                    val s = if (sideLines[n].votes == 0) BORDER_SUPPORT else sideSupport(p, q2, support, w, h)
                    val len = p.dist(q2)
                    weighted += s * len
                    perimeter += len
                    weakest = min(weakest, s)
                }
                val mean = weighted / perimeter
                if (weakest < 0.25 || mean < 0.45) continue
                var score = mean * (0.6 + 0.4 * sqrt(areaFrac))
                // Real edges are preferred to the photo's border when both fit.
                repeat(borders) { score *= 0.85 }
                if (score <= bestScore) continue
                // Only now look past each side (costlier). A side that cuts through the page rules
                // the shape out: with nothing better, the caller keeps the whole photo, which
                // is better than cutting part of the page off.
                val brightPage = medianInside(q, img) >= paper - max(18f, paper * 0.12f)
                val cuts = sides.withIndex().any { (n, pair) ->
                    sideLines[n].votes != 0 && (pageContinuesPast(pair.first, pair.second, q, img, paper, brightPage) ||
                        brightPage && notPaperInside(pair.first, pair.second, q, img, paper))
                }
                if (cuts) continue
                bestScore = score; best = q
            }
        }
        return best?.clampedTo(w, h)
    }

    /**
     * True when the band just inside the side [p]-[q] of [quad] is mostly not paper and looks
     * like what's outside, so the side runs through the desk (wood grain) rather than along
     * the page's edge.
     */
    internal fun notPaperInside(p: Pt, q: Pt, quad: Quad, img: GrayImage, paper: Float): Boolean {
        val cx = quad.corners.sumOf { it.x } / 4
        val cy = quad.corners.sumOf { it.y } / 4
        val len = p.dist(q)
        if (len < 1.0) return false
        var nx = -(q.y - p.y) / len
        var ny = (q.x - p.x) / len
        if (nx * ((p.x + q.x) / 2 - cx) + ny * ((p.y + q.y) / 2 - cy) < 0) { nx = -nx; ny = -ny }
        val near = min(12.0, max(8.0, 0.06 * min(img.width, img.height)))
        val brightCut = paper - max(18f, paper * 0.12f)
        var valid = 0
        var bright = 0
        var inSum = 0.0
        var outN = 0
        var outSum = 0.0
        for (s in 0 until 28) {
            val t = 0.08 + 0.84 * s / 27
            val bx = p.x + (q.x - p.x) * t
            val by = p.y + (q.y - p.y) * t
            var d = 2.0
            while (d <= near) {
                val x = (bx - nx * d).roundToInt()
                val y = (by - ny * d).roundToInt()
                if (x in 0 until img.width && y in 0 until img.height) {
                    valid++
                    val v = img[x, y]
                    inSum += v
                    if (v >= brightCut) bright++
                }
                val ox = (bx + nx * d).roundToInt()
                val oy = (by + ny * d).roundToInt()
                if (ox in 0 until img.width && oy in 0 until img.height) { outN++; outSum += img[ox, oy] }
                d += 1.5
            }
        }
        // Only when it's the same surface on both sides: a band printed along the page's own
        // edge, or a page in dim light, still differs from the desk beyond it.
        return valid > 0 && outN > 0 && bright < valid * 0.35 && abs(inSum / valid - outSum / outN) < 20
    }

    /** How bright clean paper is in this photo: a high percentile of all its pixels. */
    internal fun paperLevel(img: GrayImage): Float {
        val hist = IntArray(256)
        for (v in img.data) hist[v.toInt().coerceIn(0, 255)]++
        var acc = 0
        val want = (img.data.size * 0.1).toInt()
        for (v in 255 downTo 0) { acc += hist[v]; if (acc >= want) return v.toFloat() }
        return 255f
    }

    /**
     * True when the strip just outside the side [p]-[q] of [quad] still looks like the page,
     * so cropping there would cut part of it off. Two signs: the strip is paper-bright with
     * print in it, or both sides of the side are clean paper (a line printed on the page, not
     * the step from paper to what's behind it). Bright surroundings with no print and a
     * different look from the page, such as a light table, don't count.
     */
    internal fun pageContinuesPast(p: Pt, q: Pt, quad: Quad, img: GrayImage, paper: Float, brightPage: Boolean = true): Boolean {
        val w = img.width
        val h = img.height
        val cx = quad.corners.sumOf { it.x } / 4
        val cy = quad.corners.sumOf { it.y } / 4
        val len = p.dist(q)
        if (len < 1.0) return false
        var nx = -(q.y - p.y) / len
        var ny = (q.x - p.x) / len
        val mx = (p.x + q.x) / 2
        val my = (p.y + q.y) / 2
        if (nx * (mx - cx) + ny * (my - cy) < 0) { nx = -nx; ny = -ny }
        val far = max(8.0, 0.06 * min(w, h))
        val near = min(far, 12.0)
        val brightCut = paper - max(18f, paper * 0.12f)
        val inkCut = brightCut - 20f
        var total = 0
        var valid = 0
        var bright = 0
        var ink = 0
        var outSum = 0.0
        var outNear = 0
        var inValid = 0
        var inBright = 0
        var inSum = 0.0
        val steps = 28
        for (s in 0 until steps) {
            val t = 0.08 + 0.84 * s / (steps - 1)
            val bx = p.x + (q.x - p.x) * t
            val by = p.y + (q.y - p.y) * t
            var d = 3.0
            while (d <= far) {
                total++
                val x = (bx + nx * d).roundToInt()
                val y = (by + ny * d).roundToInt()
                if (x in 0 until w && y in 0 until h) {
                    valid++
                    val v = img[x, y]
                    if (v >= brightCut) bright++ else if (v <= inkCut) ink++
                    if (d <= near) { outSum += v; outNear++ }
                }
                if (d <= near) {
                    val ix = (bx - nx * d).roundToInt()
                    val iy = (by - ny * d).roundToInt()
                    if (ix in 0 until w && iy in 0 until h) {
                        inValid++
                        val v = img[ix, iy]
                        inSum += v
                        if (v >= brightCut) inBright++
                    }
                }
                d += 1.5
            }
        }
        if (valid < total * 0.3) return false
        // Paper with print on it carries on past this side.
        if (bright > valid * 0.5 && ink > valid * 0.02) return true
        if (inValid == 0 || outNear == 0) return false
        // Dense print can be half ink. A real paper edge has a clean margin just inside it,
        // which also keeps grainy light wood beyond the edge from counting as print.
        if (bright > valid * 0.3 && ink > valid * 0.02 && inBright < inValid * 0.9) return true
        // Clean paper on both sides: a printed line, not the paper's edge.
        if (bright > valid * 0.85 && inBright > inValid * 0.6) return true
        // On a light page, its own edge is never darker on the inside: that's a printed band.
        return brightPage && bright > valid * 0.8 && inSum / inValid < outSum / outNear - 25
    }

    /** Median brightness inside [q], from a coarse grid of samples. */
    internal fun medianInside(q: Quad, img: GrayImage): Float {
        val vals = ArrayList<Float>(256)
        for (i in 1..15) for (j in 1..15) {
            val u = i / 16.0
            val v = j / 16.0
            val top = q.tl + (q.tr - q.tl) * u
            val bot = q.bl + (q.br - q.bl) * u
            val pt = top + (bot - top) * v
            val x = pt.x.roundToInt()
            val y = pt.y.roundToInt()
            if (x in 0 until img.width && y in 0 until img.height) vals.add(img[x, y])
        }
        if (vals.isEmpty()) return 0f
        vals.sort()
        return vals[vals.size / 2]
    }

    /**
     * Fits each side again on the larger picture, on the strongest edge within a few pixels
     * of where the small picture put it, so the crop sits right on the paper's edge.
     * Sides along the photo's border, and sides that can't be fitted cleanly, stay as they were.
     */
    internal fun refine(img: GrayImage, q: Quad, scale: Double): Quad {
        val w = img.width
        val h = img.height
        val c = q.corners
        val reach = (scale * 1.5 + 1).roundToInt().coerceAtLeast(2)
        val fitted = ArrayList<DoubleArray?>()
        for (i in 0..3) {
            val p = c[i]
            val e = c[(i + 1) % 4]
            val len = p.dist(e)
            // A side on the photo's border (from the small copy, so up to [scale] pixels in) stays put.
            val tol = scale + 2
            val onBorder = (abs(p.x - e.x) < 2 && (p.x < tol || p.x > w - 1 - tol)) || (abs(p.y - e.y) < 2 && (p.y < tol || p.y > h - 1 - tol))
            if (len < 20 || onBorder) { fitted.add(null); continue }
            val nx = -(e.y - p.y) / len
            val ny = (e.x - p.x) / len
            val xs = ArrayList<Double>()
            val ys = ArrayList<Double>()
            val n = 48
            for (s in 0 until n) {
                val t = 0.1 + 0.8 * s / (n - 1)
                val bx = p.x + (e.x - p.x) * t
                val by = p.y + (e.y - p.y) * t
                var bestD = 0.0
                var bestG = 0f
                for (d in -reach..reach) {
                    val x = (bx + nx * d).roundToInt()
                    val y = (by + ny * d).roundToInt()
                    if (x !in 1 until w - 1 || y !in 1 until h - 1) continue
                    val gx = (img[x + 1, y] - img[x - 1, y]) / 2f
                    val gy = (img[x, y + 1] - img[x, y - 1]) / 2f
                    val g = abs(gx * nx.toFloat() + gy * ny.toFloat())
                    if (g > bestG) { bestG = g; bestD = d.toDouble() }
                }
                if (bestG < 6f) continue
                xs.add(bx + nx * bestD); ys.add(by + ny * bestD)
            }
            fitted.add(fitLine(xs, ys, p, e))
        }
        fun lineOf(i: Int): DoubleArray {
            fitted[i]?.let { return it }
            val p = c[i]
            val e = c[(i + 1) % 4]
            return doubleArrayOf(p.x, p.y, e.x - p.x, e.y - p.y)
        }
        val out = ArrayList<Pt>()
        for (i in 0..3) {
            // Corner i sits where side i-1 (ending at it) meets side i (starting at it).
            val a = lineOf((i + 3) % 4)
            val b = lineOf(i)
            val hit = crossing(a, b) ?: return q
            if (hit.dist(c[i]) > reach * 3.0) return q
            out.add(hit)
        }
        val r = Quad(out[0], out[1], out[2], out[3])
        return if (r.isConvex()) r else q
    }

    /** Least-squares line through the points as (x, y, dx, dy); null when the fit isn't trustworthy. */
    private fun fitLine(xs: List<Double>, ys: List<Double>, p: Pt, e: Pt): DoubleArray? {
        var keepX = xs
        var keepY = ys
        repeat(2) {
            if (keepX.size < 16) return null
            val mx = keepX.average()
            val my = keepY.average()
            var sxx = 0.0; var syy = 0.0; var sxy = 0.0
            for (k in keepX.indices) {
                val dx = keepX[k] - mx; val dy = keepY[k] - my
                sxx += dx * dx; syy += dy * dy; sxy += dx * dy
            }
            val ang = 0.5 * atan2(2 * sxy, sxx - syy)
            val dx = cos(ang); val dy = sin(ang)
            // Drop points far from the line (a corner of a table, a hole, a smudge) and fit again.
            val dist = keepX.indices.map { abs(-(keepX[it] - mx) * dy + (keepY[it] - my) * dx) }
            if (it == 1) {
                val ex = e.x - p.x; val ey = e.y - p.y
                val el = sqrt(ex * ex + ey * ey)
                val turn = abs(dx * ey / el - dy * ex / el)
                // More than about 3 degrees away from the first guess means the fit found something else.
                if (turn > 0.05) return null
                return doubleArrayOf(mx, my, dx, dy)
            }
            val cut = max(1.5, dist.sorted()[dist.size / 2] * 2.5)
            val nx2 = ArrayList<Double>(); val ny2 = ArrayList<Double>()
            for (k in keepX.indices) if (dist[k] <= cut) { nx2.add(keepX[k]); ny2.add(keepY[k]) }
            keepX = nx2; keepY = ny2
        }
        return null
    }

    private fun crossing(a: DoubleArray, b: DoubleArray): Pt? {
        val det = a[2] * b[3] - a[3] * b[2]
        if (abs(det) < 1e-9) return null
        val t = ((b[0] - a[0]) * b[3] - (b[1] - a[1]) * b[2]) / det
        return Pt(a[0] + a[2] * t, a[1] + a[3] * t)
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
