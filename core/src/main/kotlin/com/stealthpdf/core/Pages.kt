package com.stealthpdf.core

/** One page in an edited document: which page of the source it comes from and its added turn. */
data class PageRef(val source: Int, val rotation: Int = 0) {
    fun rotated(delta: Int) = copy(rotation = ((rotation + delta) % 360 + 360) % 360)
}

/**
 * The page arrangement being edited (order, turns, removals). Nothing is written to the
 * PDF until the user saves, so every step can be undone simply by not saving.
 */
class PagePlan(pageCount: Int) {
    private val pages = MutableList(pageCount) { PageRef(it) }
    private val history = ArrayList<List<PageRef>>()

    val list: List<PageRef> get() = pages
    val size: Int get() = pages.size
    val canUndo: Boolean get() = history.isNotEmpty()

    private val originalSize = pageCount

    /** True when the plan still matches the source exactly. */
    val isUnchanged: Boolean
        get() = pages.size == originalSize &&
            pages.withIndex().all { (i, p) -> p.source == i && p.rotation == 0 }

    /**
     * Puts back an arrangement kept from an earlier visit. Refused (false) unless every page
     * comes from this file, no page is used twice and at least one page is left.
     */
    fun restore(refs: List<PageRef>): Boolean {
        if (refs.isEmpty()) return false
        if (refs.any { it.source !in 0 until originalSize || it.rotation % 90 != 0 || it.rotation !in 0..270 }) return false
        if (refs.map { it.source }.toSet().size != refs.size) return false
        pages.clear(); pages.addAll(refs); history.clear()
        return true
    }

    private fun snapshot() { history.add(pages.toList()); if (history.size > 50) history.removeAt(0) }

    fun undo() {
        if (history.isEmpty()) return
        val last = history.removeAt(history.size - 1)
        pages.clear(); pages.addAll(last)
    }

    fun move(from: Int, to: Int) {
        if (from == to || from !in pages.indices || to !in pages.indices) return
        snapshot()
        val p = pages.removeAt(from)
        pages.add(to, p)
    }

    /**
     * While one page is being dragged from [from] to [to], the page shown at [pos] is the
     * plan's page at the returned index. Dropping it then needs one [move], so one undo step.
     */
    fun shownIndex(pos: Int, from: Int, to: Int): Int = when {
        from < 0 || from == to -> pos
        pos == to -> from
        from < to && pos in from until to -> pos + 1
        from > to && pos in (to + 1)..from -> pos - 1
        else -> pos
    }

    fun rotate(indices: Collection<Int>, delta: Int) {
        val valid = indices.filter { it in pages.indices }
        if (valid.isEmpty()) return
        snapshot()
        for (i in valid) pages[i] = pages[i].rotated(delta)
    }

    /** Removes pages; refuses to remove every page (a PDF needs at least one). */
    fun delete(indices: Collection<Int>): Boolean {
        val valid = indices.filter { it in pages.indices }.toSortedSet()
        if (valid.isEmpty() || valid.size >= pages.size) return false
        snapshot()
        for (i in valid.reversed()) pages.removeAt(i)
        return true
    }

    fun reverse() {
        if (pages.size < 2) return
        snapshot()
        pages.reverse()
    }

    /** Puts the pages back in their original order, keeping any turns. */
    fun sortByOriginalOrder() {
        snapshot()
        pages.sortBy { it.source }
    }
}

object PageRanges {
    /**
     * Parses text like "1-3, 5, 8-" into 0-based page indices (in the order written, no
     * repeats). "8-" means page 8 to the end. Returns null when the text is not valid.
     */
    fun parse(text: String, pageCount: Int): List<Int>? {
        val out = LinkedHashSet<Int>()
        val parts = text.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        for (part in parts) {
            val dash = part.indexOf('-')
            if (dash < 0) {
                val n = part.toIntOrNull() ?: return null
                if (n !in 1..pageCount) return null
                out.add(n - 1)
            } else {
                val a = part.substring(0, dash).trim()
                val b = part.substring(dash + 1).trim()
                val start = if (a.isEmpty()) 1 else a.toIntOrNull() ?: return null
                val end = if (b.isEmpty()) pageCount else b.toIntOrNull() ?: return null
                if (start !in 1..pageCount || end !in 1..pageCount) return null
                val range = if (start <= end) start..end else start downTo end
                for (n in range) out.add(n - 1)
            }
        }
        return out.toList()
    }

    /** Splits a document into chunks of [every] pages: 0-based index lists. */
    fun chunks(pageCount: Int, every: Int): List<List<Int>> {
        require(every > 0)
        return (0 until pageCount).chunked(every)
    }
}

/** How hard to squeeze images when compressing. */
enum class CompressLevel(val label: String, val maxDpi: Int, val jpegQuality: Int) {
    LIGHT("Light (best quality)", 200, 82),
    BALANCED("Balanced", 150, 68),
    STRONG("Strong (smallest file)", 110, 50);

    companion object {
        /** Under this saving, the original is kept and the user is told it is already compact. */
        const val MIN_SAVING = 0.03

        fun worthKeeping(originalBytes: Long, newBytes: Long): Boolean =
            newBytes > 0 && newBytes < originalBytes * (1 - MIN_SAVING)

        /**
         * Pixel size an image should be shrunk to, given how large it is drawn on the page
         * (in PDF points, 72 per inch). Returns null when it is already small enough.
         */
        fun targetPixels(pixelW: Int, pixelH: Int, drawnWPt: Double, drawnHPt: Double, maxDpi: Int): Pair<Int, Int>? {
            if (drawnWPt <= 0 || drawnHPt <= 0) return null
            val maxW = drawnWPt / 72.0 * maxDpi
            val maxH = drawnHPt / 72.0 * maxDpi
            val f = minOf(maxW / pixelW, maxH / pixelH)
            if (f >= 0.9) return null // within 10%: re-encoding would only lose quality
            return Pair(maxOf(1, (pixelW * f).toInt()), maxOf(1, (pixelH * f).toInt()))
        }
    }
}

/** Formats a byte count the way people read it ("1.4 MB"). */
fun humanSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format("%.0f KB", bytes / 1024.0)
    else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
}
