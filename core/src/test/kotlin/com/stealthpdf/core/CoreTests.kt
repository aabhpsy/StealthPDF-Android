package com.stealthpdf.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class EdgeDetectorTest {

    /** Paints a bright paper quad with dark "text" on a darker, noisy table. */
    private fun scene(w: Int, h: Int, quad: Quad, paper: Int = 225, table: Int = 70, seed: Int = 1): GrayImage {
        val rnd = Random(seed)
        val img = GrayImage(w, h)
        for (y in 0 until h) for (x in 0 until w) {
            val inside = inside(quad, x + 0.5, y + 0.5)
            var v = if (inside) paper.toFloat() else table.toFloat()
            // Gentle light falloff and noise.
            v += (x.toFloat() / w - 0.5f) * 20f + rnd.nextInt(-12, 13)
            img.data[y * w + x] = v.coerceIn(0f, 255f)
        }
        // Text lines inside the page.
        val c = Pt((quad.tl.x + quad.br.x) / 2, (quad.tl.y + quad.br.y) / 2)
        for (line in -6..6) {
            val y = (c.y + line * h * 0.035).toInt()
            for (x in (c.x - w * 0.18).toInt()..(c.x + w * 0.18).toInt()) {
                for (t in 0..2) if (y + t in 0 until h && x in 0 until w && inside(quad, x + 0.5, y + t + 0.5)) img.data[(y + t) * w + x] = 40f
            }
        }
        return img
    }

    private fun inside(q: Quad, x: Double, y: Double): Boolean {
        val c = q.corners
        var sign = 0
        for (i in 0..3) {
            val a = c[i]; val b = c[(i + 1) % 4]
            val cross = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
            val s = if (cross >= 0) 1 else -1
            if (sign == 0) sign = s else if (s != sign) return false
        }
        return true
    }

    private fun assertNear(expected: Quad, actual: Quad, tol: Double) {
        expected.corners.zip(actual.corners).forEachIndexed { i, (e, a) ->
            assertTrue("corner $i expected $e got $a", e.dist(a) <= tol)
        }
    }

    @Test fun findsTiltedPage() {
        val truth = Quad(Pt(180.0, 90.0), Pt(820.0, 140.0), Pt(760.0, 1050.0), Pt(130.0, 990.0))
        val found = EdgeDetector.detect(scene(960, 1200, truth))
        assertNotNull(found)
        assertNear(truth, found!!, 16.0)
    }

    @Test fun findsPerspectivePage() {
        // Wider at the bottom, as when the phone is held at an angle.
        val truth = Quad(Pt(300.0, 200.0), Pt(1100.0, 210.0), Pt(1350.0, 1500.0), Pt(80.0, 1480.0))
        val found = EdgeDetector.detect(scene(1440, 1800, truth, seed = 7))
        assertNotNull(found)
        assertNear(truth, found!!, 22.0)
    }

    @Test fun darkPageOnLightTable() {
        val truth = Quad(Pt(100.0, 120.0), Pt(500.0, 100.0), Pt(520.0, 700.0), Pt(90.0, 690.0))
        val found = EdgeDetector.detect(scene(640, 800, truth, paper = 90, table = 210, seed = 3))
        assertNotNull(found)
        assertNear(truth, found!!, 12.0)
    }

    /**
     * A statement-like page: a strong table frame and a dark header band printed inside the
     * paper, a title and punched holes in the margins outside the table.
     */
    private fun statement(w: Int, h: Int, paperQ: Quad, table: Quad, background: Int, seed: Int): GrayImage {
        val img = scene(w, h, paperQ, paper = 228, table = background, seed = seed)
        fun mark(x: Int, y: Int, v: Float) { if (x in 0 until w && y in 0 until h) img.data[y * w + x] = v }
        // Thick table frame and a dark band across its top.
        for (y in 0 until h) for (x in 0 until w) {
            if (!inside(table, x + 0.5, y + 0.5)) continue
            val nearEdge = !inside(table, x - 4.5, y + 0.5) || !inside(table, x + 5.5, y + 0.5) ||
                !inside(table, x + 0.5, y - 4.5) || !inside(table, x + 0.5, y + 5.5)
            val band = y < table.tl.y + h * 0.04
            if (nearEdge || band) img.data[y * w + x] = 60f
        }
        // A title above the table and holes down both margins, all on the paper.
        for (y in (paperQ.tl.y + h * 0.03).toInt()..(table.tl.y - h * 0.03).toInt()) for (x in (w * 0.45).toInt()..(table.tr.x - 2).toInt())
            if ((x / 9) % 2 == 0 && (y / 5) % 3 == 0) mark(x, y, 50f)
        for (k in 0 until 18) {
            val cy = (paperQ.tl.y + (k + 0.5) * (paperQ.bl.y - paperQ.tl.y) / 18).toInt()
            for (side in listOf(paperQ.tl.x + (table.tl.x - paperQ.tl.x) / 2, paperQ.tr.x - (paperQ.tr.x - table.tr.x) / 2)) {
                for (dy in -6..6) for (dx in -6..6) if (dx * dx + dy * dy <= 30) mark(side.toInt() + dx, cy + dy, 70f)
            }
        }
        return img
    }

    @Test fun findsPaperEdgeNotTheTableInside() {
        val paper = Quad(Pt(120.0, 100.0), Pt(860.0, 120.0), Pt(850.0, 1110.0), Pt(110.0, 1090.0))
        val table = Quad(Pt(200.0, 260.0), Pt(780.0, 270.0), Pt(775.0, 1010.0), Pt(195.0, 1000.0))
        val found = EdgeDetector.detect(statement(960, 1200, paper, table, background = 150, seed = 11))
        assertNotNull(found)
        assertNear(paper, found!!, 16.0)
    }

    @Test fun neverCutsAPageThatRunsOffThePhoto() {
        // The paper's right edge is outside the photo; the table's right border must not be taken for it.
        val paper = Quad(Pt(100.0, 90.0), Pt(1100.0, 100.0), Pt(1100.0, 1130.0), Pt(90.0, 1120.0))
        val table = Quad(Pt(190.0, 260.0), Pt(860.0, 265.0), Pt(860.0, 1040.0), Pt(185.0, 1035.0))
        val found = EdgeDetector.detect(statement(960, 1200, paper, table, background = 120, seed = 12))
        assertNotNull(found)
        assertTrue("right side kept the margin: ${found!!.tr}, ${found.br}", found.tr.x > 930 && found.br.x > 930)
        assertTrue("left edge found: ${found.tl}", abs(found.tl.x - 100.0) < 16 && abs(found.bl.x - 90.0) < 16)
    }


    @Test fun keepsAPageThatFillsThePhoto() {
        // Paper fills the whole photo, with two printed rules across it and lines of text:
        // the rules must not be taken for page edges.
        val w = 640; val h = 800
        val img = scene(w, h, Quad(Pt(-40.0, -40.0), Pt(680.0, -40.0), Pt(680.0, 840.0), Pt(-40.0, 840.0)), seed = 14)
        for (y in 0 until h) for (x in 0 until w) {
            if (y in 300..303 || y in 560..563) img.data[y * w + x] = 40f
            if ((y % 26) in 10..13 && x in 60..580 && (x / 8) % 5 != 0) img.data[y * w + x] = 50f
        }
        val found = EdgeDetector.detect(img)
        if (found != null) assertTrue("kept nearly the whole page: ${found.area()}", found.area() >= 0.85 * w * h)
    }

    @Test fun findsPaperOnLightWoodGrain() {
        // A light wooden desk whose grain is about as bright as faint print.
        val w = 960; val h = 1200
        val paper = Quad(Pt(150.0, 120.0), Pt(820.0, 140.0), Pt(810.0, 1080.0), Pt(140.0, 1060.0))
        val img = scene(w, h, paper, paper = 232, table = 190, seed = 15)
        for (y in 0 until h) for (x in 0 until w) {
            if (inside(paper, x + 0.5, y + 0.5)) continue
            val streak = ((y + (kotlin.math.sin(x * 0.011) * 25).toInt()) * 2654435761L ushr 7) % 11
            val grain = 18.0 * kotlin.math.sin(y * 0.21 + kotlin.math.sin(x * 0.013) * 3.0) + (streak - 5) * 3.5
            img.data[y * w + x] = (190.0 + grain).toFloat()
        }
        val found = EdgeDetector.detect(img)
        assertNotNull(found)
        assertNear(paper, found!!, 16.0)
    }

    @Test fun keepsADarkHeaderBandAtThePageEdge() {
        // A letterhead printed right along the top edge belongs to the page.
        val w = 960; val h = 1200
        val paper = Quad(Pt(150.0, 120.0), Pt(820.0, 140.0), Pt(810.0, 1080.0), Pt(140.0, 1060.0))
        val img = scene(w, h, paper, paper = 230, table = 90, seed = 16)
        for (y in 0 until h) for (x in 0 until w) {
            if (inside(paper, x + 0.5, y + 0.5) && !inside(paper, x + 0.5, y - 60.5)) img.data[y * w + x] = 120f
        }
        val found = EdgeDetector.detect(img)
        assertNotNull(found)
        assertNear(paper, found!!, 16.0)
    }

    @Test fun findsPaperInUnevenLight() {
        // Light falls off across the photo, so the far side of the page is much dimmer.
        val w = 960; val h = 1200
        val paper = Quad(Pt(150.0, 120.0), Pt(820.0, 140.0), Pt(810.0, 1080.0), Pt(140.0, 1060.0))
        val img = scene(w, h, paper, paper = 232, table = 80, seed = 17)
        for (y in 0 until h) for (x in 0 until w) img.data[y * w + x] *= (1f - 0.35f * x / w)
        val found = EdgeDetector.detect(img)
        assertNotNull(found)
        assertNear(paper, found!!, 16.0)
    }

    @Test fun findsPaperOnALightTable() {
        val paper = Quad(Pt(110.0, 95.0), Pt(530.0, 110.0), Pt(520.0, 700.0), Pt(100.0, 690.0))
        val table = Quad(Pt(170.0, 220.0), Pt(470.0, 228.0), Pt(465.0, 640.0), Pt(165.0, 635.0))
        val found = EdgeDetector.detect(statement(640, 800, paper, table, background = 185, seed = 13))
        assertNotNull(found)
        assertNear(paper, found!!, 12.0)
    }


    @Test fun flatImageHasNoPage() {
        val rnd = Random(5)
        val img = GrayImage(400, 500, FloatArray(400 * 500) { 128f + rnd.nextInt(-3, 4) })
        assertNull(EdgeDetector.detect(img))
    }
}

class GeometryTest {
    @Test fun ordersCorners() {
        val q = Quad.fromUnordered(listOf(Pt(10.0, 200.0), Pt(200.0, 10.0), Pt(0.0, 0.0), Pt(210.0, 220.0)))
        assertEquals(Pt(0.0, 0.0), q.tl)
        assertEquals(Pt(200.0, 10.0), q.tr)
        assertEquals(Pt(210.0, 220.0), q.br)
        assertEquals(Pt(10.0, 200.0), q.bl)
        assertTrue(q.isConvex())
    }

    @Test fun crossedQuadIsNotConvex() {
        val q = Quad(Pt(0.0, 0.0), Pt(100.0, 100.0), Pt(100.0, 0.0), Pt(0.0, 100.0))
        assertFalse(q.isConvex())
    }

    @Test fun outputSizeUsesLongerSides() {
        val q = Quad(Pt(0.0, 0.0), Pt(100.0, 0.0), Pt(120.0, 200.0), Pt(-20.0, 200.0))
        val (w, h) = q.outputSize()
        assertEquals(140, w)
        assertTrue(h in 200..202)
    }
}

class EnhanceTest {
    @Test fun shadowedPageBecomesCleanBlackAndWhite() {
        val w = 300; val h = 400
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            // Paper gets darker toward the right (a shadow), with dark text rows.
            val paper = (230 - x * 0.35).toInt()
            val ink = y % 40 in 10..13 && x in 30..270
            val v = if (ink) (paper * 0.3).toInt() else paper
            px[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        Enhance.apply(px, w, h, ScanFilter.BLACK_WHITE)
        var wrongPaper = 0; var wrongInk = 0
        for (y in 0 until h) for (x in 0 until w) {
            val ink = y % 40 in 10..13 && x in 30..270
            val white = px[y * w + x] == -1
            if (ink && white) wrongInk++
            if (!ink && !white) wrongPaper++
        }
        assertTrue("paper pixels turned black: $wrongPaper", wrongPaper < w * h * 0.02)
        assertTrue("ink pixels turned white: $wrongInk", wrongInk < 300 * 40 * 0.1)
    }

    @Test fun autoColorWhitensPaper() {
        val w = 120; val h = 120
        val px = IntArray(w * h) { (0xFF shl 24) or (180 shl 16) or (170 shl 8) or 150 } // yellowish dim paper
        Enhance.apply(px, w, h, ScanFilter.AUTO_COLOR)
        val c = px[60 * w + 60]
        assertTrue(((c shr 16) and 0xFF) > 240 && (c and 0xFF) > 240)
    }

    @Test fun otsuSplitsTwoPeaks() {
        val hist = IntArray(256)
        hist[40] = 1000; hist[200] = 3000
        val t = Enhance.otsu(hist)
        assertTrue(t in 40 until 200)
    }
}

class PagesTest {
    @Test fun parsesRanges() {
        assertEquals(listOf(0, 1, 2, 4), PageRanges.parse("1-3, 5", 10))
        assertEquals(listOf(7, 8, 9), PageRanges.parse("8-", 10))
        assertEquals(listOf(2, 1, 0), PageRanges.parse("3-1", 10))
        assertNull(PageRanges.parse("0", 10))
        assertNull(PageRanges.parse("4-12", 10))
        assertNull(PageRanges.parse("abc", 10))
        assertNull(PageRanges.parse(" ", 10))
    }

    @Test fun planEditsAndUndo() {
        val p = PagePlan(4)
        assertTrue(p.isUnchanged)
        p.move(0, 3)
        assertEquals(listOf(1, 2, 3, 0), p.list.map { it.source })
        p.rotate(listOf(0), 90)
        p.rotate(listOf(0), 270)
        assertEquals(0, p.list[0].rotation)
        assertFalse(p.delete(listOf(0, 1, 2, 3)))
        assertTrue(p.delete(listOf(1)))
        assertEquals(3, p.size)
        p.undo(); p.undo(); p.undo(); p.undo()
        assertTrue(p.isUnchanged)
    }

    @Test fun compressTargets() {
        // A 3000 px wide scan drawn 8.27 in (595 pt) wide at 150 dpi should drop to ~1240 px.
        val t = CompressLevel.targetPixels(3000, 4200, 595.0, 842.0, 150)
        assertNotNull(t)
        assertTrue(t!!.first in 1230..1245)
        assertNull(CompressLevel.targetPixels(1200, 1700, 595.0, 842.0, 150))
        assertTrue(CompressLevel.worthKeeping(1000, 900))
        assertFalse(CompressLevel.worthKeeping(1000, 990))
    }
}
