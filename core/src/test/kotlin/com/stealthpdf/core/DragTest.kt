package com.stealthpdf.core

import org.junit.Assert.assertEquals
import org.junit.Test

class DragTest {
    /** What the grid shows mid-drag must equal the plan after the drop, for every pair. */
    @Test fun previewMatchesDrop() {
        val n = 7
        for (from in 0 until n) for (to in 0 until n) {
            val plan = PagePlan(n)
            val shown = (0 until n).map { plan.list[plan.shownIndex(it, from, to)].source }
            plan.move(from, to)
            assertEquals("from $from to $to", plan.list.map { it.source }, shown)
        }
    }

    @Test fun oneDropIsOneUndo() {
        val plan = PagePlan(4)
        plan.move(0, 3)
        plan.undo()
        assertEquals(listOf(0, 1, 2, 3), plan.list.map { it.source })
    }

    @Test fun noDragShowsPlanAsIs() {
        val plan = PagePlan(3)
        assertEquals(listOf(0, 1, 2), (0 until 3).map { plan.shownIndex(it, -1, -1) })
    }

    @Test fun restoreTakesBackAKeptArrangement() {
        val plan = PagePlan(4)
        val ok = plan.restore(listOf(PageRef(2, 90), PageRef(0), PageRef(3, 270)))
        assertEquals(true, ok)
        assertEquals(listOf(2, 0, 3), plan.list.map { it.source })
        assertEquals(false, plan.isUnchanged)
        assertEquals(false, plan.canUndo)
    }

    @Test fun restoreRefusesPagesThatDontFit() {
        val plan = PagePlan(3)
        assertEquals(false, plan.restore(listOf(PageRef(3))))           // not in this file
        assertEquals(false, plan.restore(listOf(PageRef(0), PageRef(0)))) // used twice
        assertEquals(false, plan.restore(listOf(PageRef(1, 45))))       // odd turn
        assertEquals(false, plan.restore(emptyList()))
        assertEquals(listOf(0, 1, 2), plan.list.map { it.source })
    }
}
