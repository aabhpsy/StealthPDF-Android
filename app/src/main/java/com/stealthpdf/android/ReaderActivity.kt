package com.stealthpdf.android

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.TextView
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Reading view: the whole document as one smooth scroll, with pinch and double-tap zoom, Find
 * (highlights every match and steps through them) and Dark pages for reading at night. It reads
 * only; nothing here changes the file. It opens at the page you were last reading.
 *
 * Ideas borrowed from Darkline's reader (anomalyco/darkline): a continuous scroll that keeps the
 * page under your fingers still, find with every match marked, and dark pages; no code copied.
 */
class ReaderActivity : Activity() {
    private lateinit var file: File
    private var pages: PdfPages? = null
    private lateinit var view: ReaderView
    private lateinit var pageLabel: TextView
    private lateinit var findBar: LinearLayout
    private lateinit var findField: EditText
    private lateinit var findCount: TextView
    // PdfBox isn't safe to use from two threads, so all text reading runs on one thread of its own.
    private val textWorker = Executors.newSingleThreadExecutor()
    private var textDoc: PDDocument? = null       // used only on textWorker
    private val pageText = HashMap<Int, PageText>()  // used only on textWorker
    private val searchToken = AtomicInteger()
    private var hits: List<Hit> = emptyList()
    private var hitAt = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        file = File(intent.getStringExtra(EXTRA_PATH) ?: run { finish(); return })
        actionBar?.setDisplayHomeAsUpEnabled(true)
        actionBar?.title = file.nameWithoutExtension

        val root = FrameLayout(this)
        view = ReaderView(this)
        root.addView(view, FrameLayout.LayoutParams(-1, -1))

        pageLabel = label("", 13f, bold = true, color = android.graphics.Color.WHITE).apply {
            background = roundRect(0xAA17393A.toInt(), dp(12).toFloat())
            setPadding(dp(12), dp(4), dp(12), dp(4))
            alpha = 0f
        }
        root.addView(pageLabel, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(20) })

        findField = EditText(this).apply {
            hint = "Find in document"
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = roundRect(Ui.card(context), dp(10).toFloat(), Ui.line(context), dp(1))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnEditorActionListener { _, id, ev ->
                if (id == EditorInfo.IME_ACTION_SEARCH || (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev?.action == KeyEvent.ACTION_DOWN)) { if (hits.isEmpty()) runFind() else step(1); true } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { clearHits() }
            })
        }
        findCount = label("", 13f, color = Ui.subtext(this)).apply { minWidth = dp(64); gravity = Gravity.CENTER }
        fun iconBtn(icon: Int, desc: String, go: () -> Unit) = ImageButton(this).apply {
            setImageResource(icon); contentDescription = desc; background = null
            setColorFilter(Ui.text(context)); minimumWidth = dp(48); minimumHeight = dp(48)
            setOnClickListener { go() }
        }
        findBar = hbox(8) {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Ui.card(context))
            addWeighted(findField)
            addWrap(findCount)
            addWrap(iconBtn(R.drawable.ic_chevron_left, "Previous match") { step(-1) })
            addWrap(iconBtn(R.drawable.ic_chevron_right, "Next match") { step(1) })
            addWrap(iconBtn(R.drawable.ic_close, "Close find") { closeFind() })
            visibility = View.GONE
        }
        root.addView(findBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        setContentView(root)
        fitSystemBars()
        routeBack()

        view.dark = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_DARK, false)
        val startPage = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(pageKey(), 0)
        Ui.worker.execute {
            val r = runCatching {
                val p = PdfPages(file)
                try { Pair(p, (0 until p.count).map { p.size(it) }) } catch (e: Exception) { p.close(); throw e }
            }
            Ui.main.post {
                if (isFinishing || isDestroyed) {
                    // Closed before the pages were ready: don't leave the file open.
                    r.getOrNull()?.first?.let { p -> Ui.worker.execute { runCatching { p.close() } } }
                    return@post
                }
                r.onSuccess { (p, sizes) ->
                    pages = p
                    view.setDocument(p, sizes, startPage)
                }.onFailure {
                    AlertDialog.Builder(this).setTitle("Couldn't open this PDF").setMessage(it.friendly())
                        .setPositiveButton("OK") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (pages != null) getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(pageKey(), view.currentPage()).apply()
    }

    override fun onDestroy() {
        super.onDestroy()
        searchToken.incrementAndGet()
        view.release()
        val p = pages
        pages = null
        Ui.worker.execute { runCatching { p?.close() } }
        // After any search still running, on the same thread, so the document is never closed under it.
        textWorker.execute { runCatching { textDoc?.close() }; textDoc = null; pageText.clear() }
        textWorker.shutdown()
    }

    @Deprecated("Framework API")
    override fun onBackPressed() {
        if (findBar.visibility == View.VISIBLE) closeFind() else finish()
    }

    // The whole path, so two files with the same name in different folders remember their own page.
    private fun pageKey() = "page_" + file.absolutePath.hashCode()

    // ---------- Menu ----------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Find").withIcon(this, R.drawable.ic_text_fields)
        menu.add(0, 2, 0, "Dark pages").apply { isCheckable = true; isChecked = view.dark }
        menu.add(0, 3, 0, "Go to page")
        menu.add(0, 4, 0, "Help")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> finish()
            1 -> openFind()
            2 -> {
                view.dark = !view.dark
                item.isChecked = view.dark
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_DARK, view.dark).apply()
                toast(if (view.dark) "Dark pages on. The file itself is unchanged." else "Dark pages off.")
            }
            3 -> ask("Go to page", "", hint = "1 to ${view.pageCount}", numeric = true, ok = "Go") { s ->
                val n = s.trim().toIntOrNull()
                if (n == null || n < 1 || n > view.pageCount) toast("Type a page number from 1 to ${view.pageCount}.")
                else view.scrollToPage(n - 1)
            }
            4 -> HelpActivity.open(this)
        }
        return true
    }

    // ---------- Find ----------

    /** A page's text and, for each character, its box in page points (4 floats; NaN for added spaces). */
    private class PageText(val text: String, val boxes: FloatArray) {
        fun box(i: Int): RectF? = if (i < 0 || 4 * i + 3 >= boxes.size || boxes[4 * i].isNaN()) null
            else RectF(boxes[4 * i], boxes[4 * i + 1], boxes[4 * i + 2], boxes[4 * i + 3])
    }
    private class Hit(val page: Int, val rects: List<RectF>)

    private fun openFind() {
        findBar.visibility = View.VISIBLE
        findField.requestFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(findField, 0)
    }

    private fun closeFind() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(findField.windowToken, 0)
        findBar.visibility = View.GONE
        clearHits()
    }

    private fun clearHits() {
        searchToken.incrementAndGet()
        hits = emptyList(); hitAt = -1
        findCount.text = ""
        view.setHits(emptyMap(), null)
    }

    private fun runFind() {
        val query = findField.text.toString().trim()
        if (query.isEmpty() || pages == null) return
        val token = searchToken.incrementAndGet()
        val count = view.pageCount
        findCount.text = "…"
        textWorker.execute {
            val r = runCatching {
                val found = ArrayList<Hit>()
                val doc = textDoc ?: PdfOps.open(file).also { textDoc = it }
                for (i in 0 until count) {
                    if (searchToken.get() != token) break
                    val pt = pageText[i] ?: readPage(doc, i).also { pageText[i] = it }
                    // Matched on the page's own text, ignoring case, so positions stay those of its letters.
                    var at = pt.text.indexOf(query, 0, ignoreCase = true)
                    while (at >= 0) {
                        val rects = mergeLine((at until at + query.length).mapNotNull { pt.box(it) })
                        if (rects.isNotEmpty()) found.add(Hit(i, rects))
                        at = pt.text.indexOf(query, at + query.length, ignoreCase = true)
                    }
                    if (i % 10 == 9) { val shown = found.size; Ui.main.post { if (searchToken.get() == token) findCount.text = "$shown…" } }
                }
                found
            }
            Ui.main.post { if (!isDestroyed) foundDone(token, r) }
        }
    }

    private fun foundDone(token: Int, r: Result<List<Hit>>) {
        run {
            if (searchToken.get() != token) return
            r.onFailure { findCount.text = ""; info("Couldn't search this PDF", it.friendly()) }
            r.onSuccess { found ->
                hits = found
                if (found.isEmpty()) { findCount.text = "0"; toast("No matches. Scanned pages need Make text searchable first."); return@onSuccess }
                // Start at the first match on or after the page being read.
                val here = view.currentPage()
                hitAt = found.indexOfFirst { it.page >= here }.let { if (it < 0) 0 else it }
                showHit()
            }
        }
    }

    private fun step(dir: Int) {
        if (hits.isEmpty()) { runFind(); return }
        hitAt = (hitAt + dir + hits.size) % hits.size
        showHit()
    }

    private fun showHit() {
        val h = hits.getOrNull(hitAt) ?: return
        findCount.text = "${hitAt + 1} of ${hits.size}"
        view.setHits(hits.groupBy({ it.page }, { it.rects }).mapValues { e -> e.value.flatten() }, h)
        view.reveal(h.page, h.rects.first())
    }

    // One rectangle per line of a match, in page points (top-left origin, as displayed).
    private fun mergeLine(boxes: List<RectF>): List<RectF> {
        val out = ArrayList<RectF>()
        for (b in boxes) {
            val last = out.lastOrNull()
            if (last != null && b.top < last.bottom && b.bottom > last.top) last.union(b) else out.add(RectF(b))
        }
        return out
    }

    private fun readPage(doc: PDDocument, index: Int): PageText {
        val sb = StringBuilder()
        var boxes = FloatArray(1024)
        var n = 0
        fun add(ch: Char, l: Float, t: Float, r: Float, b: Float) {
            if (4 * n + 4 > boxes.size) boxes = boxes.copyOf(boxes.size * 2)
            sb.append(ch); boxes[4 * n] = l; boxes[4 * n + 1] = t; boxes[4 * n + 2] = r; boxes[4 * n + 3] = b; n++
        }
        val stripper = object : PDFTextStripper() {
            override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                for (p in textPositions ?: return) {
                    val u = p.unicode ?: continue
                    for (ch in u) add(ch, p.x, p.y - p.heightDir, p.x + p.widthDirAdj, p.y)
                }
            }
            override fun writeWordSeparator() { add(' ', Float.NaN, Float.NaN, Float.NaN, Float.NaN) }
            override fun writeLineSeparator() { add(' ', Float.NaN, Float.NaN, Float.NaN, Float.NaN) }
        }
        stripper.sortByPosition = true
        stripper.startPage = index + 1
        stripper.endPage = index + 1
        stripper.getText(doc)
        return PageText(sb.toString(), boxes.copyOf(4 * n))
    }

    fun showPageLabel(page: Int, count: Int) {
        pageLabel.text = "${page + 1} / $count"
        pageLabel.animate().cancel()
        pageLabel.alpha = 1f
        pageLabel.animate().alpha(0f).setStartDelay(900).setDuration(400).start()
    }

    companion object {
        const val EXTRA_PATH = "path"
        private const val PREFS = "reader"
        private const val KEY_DARK = "dark"
        fun open(a: Activity, f: File) {
            a.startActivity(Intent(a, ReaderActivity::class.java).putExtra(EXTRA_PATH, f.path))
        }
    }

    // ---------- The scrolling, zooming page view ----------

    private inner class ReaderView(ctx: Context) : View(ctx) {
        private var doc: PdfPages? = null
        private var sizes: List<Pair<Int, Int>> = emptyList()
        private val gap = dp(10).toFloat()
        private val margin = dp(8).toFloat()
        private var tops = FloatArray(0)    // page tops at zoom 1, in view pixels
        private var heights = FloatArray(0)
        private var total = 0f
        private var baseW = 0f
        private var zoom = 1f
        private var sx = 0f                 // scroll offsets in zoomed pixels
        private var sy = 0f
        private var pendingPage = 0
        private val sharp = HashMap<Int, Bitmap>()     // the best picture of each page on screen
        private val sharpWidth = HashMap<Int, Int>()
        private val wanted = HashSet<String>()
        @Volatile private var generation = 0          // bumped on every zoom change; older render jobs give up
        private var lastVisible = IntRange.EMPTY
        private var hitRects: Map<Int, List<RectF>> = emptyMap()
        private var current: Hit? = null
        private val scroller = OverScroller(ctx)
        private val pagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val paper = Paint()
        private val hitPaint = Paint().apply { color = 0x664FC3F7; isAntiAlias = true }
        private val currentPaint = Paint().apply { color = 0x99FFB300.toInt(); isAntiAlias = true }
        val pageCount get() = sizes.size

        var dark = false
            set(v) {
                field = v
                // Lightness turned around with the hue kept (invert, then turn the hue half way),
                // squeezed so paper is dark grey and ink a soft light grey.
                pagePaint.colorFilter = if (v) ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                    -1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f,
                )).apply {
                    postConcat(ColorMatrix(floatArrayOf(
                        -0.574f, 1.430f, 0.144f, 0f, 0f,
                        0.426f, 0.430f, 0.144f, 0f, 0f,
                        0.426f, 1.430f, -0.856f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f,
                    )))
                    postConcat(ColorMatrix(floatArrayOf(
                        0.75f, 0f, 0f, 0f, 30f, 0f, 0.75f, 0f, 0f, 30f, 0f, 0f, 0.75f, 0f, 30f, 0f, 0f, 0f, 1f, 0f,
                    )))
                }) else null
                paper.color = if (v) 0xFF1E1E20.toInt() else android.graphics.Color.WHITE
                setBackgroundColor(if (v) 0xFF111214.toInt() else Ui.surface(context))
                invalidate()
            }

        private val scale = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                zoomAround(zoom * d.scaleFactor, d.focusX, d.focusY)
                return true
            }
            override fun onScaleEnd(d: ScaleGestureDetector) = refreshSharp()
        })

        private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean { scroller.forceFinished(true); return true }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                scrollTo(sx + dx, sy + dy); return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                scroller.fling(sx.toInt(), sy.toInt(), -vx.toInt(), -vy.toInt(), 0, maxX().toInt(), 0, maxY().toInt())
                postInvalidateOnAnimation(); return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                zoomAround(if (zoom < 1.5f) 2.5f else 1f, e.x, e.y); refreshSharp(); return true
            }
        })

        fun setDocument(p: PdfPages, s: List<Pair<Int, Int>>, startPage: Int) {
            doc = p; sizes = s; pendingPage = startPage.coerceIn(0, max(0, s.size - 1))
            layoutPages(); requestLayout(); invalidate()
        }

        fun release() { sharp.clear(); sharpWidth.clear(); doc = null }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            val keep = if (tops.isNotEmpty()) currentPage() else pendingPage
            layoutPages()
            if (tops.isNotEmpty()) scrollToPage(keep)
        }

        private fun layoutPages() {
            if (width == 0 || sizes.isEmpty()) return
            baseW = width - 2 * margin
            tops = FloatArray(sizes.size); heights = FloatArray(sizes.size)
            var y = gap
            for (i in sizes.indices) {
                val (pw, ph) = sizes[i]
                tops[i] = y
                heights[i] = baseW * ph / max(1, pw)
                y += heights[i] + gap
            }
            total = y
            sharp.clear(); sharpWidth.clear()
            if (pendingPage > 0) { scrollToPage(pendingPage); pendingPage = 0 }
            refreshSharp()
        }

        private fun maxX() = max(0f, width * zoom - width)
        private fun maxY() = max(0f, total * zoom - height)

        private fun scrollTo(x: Float, y: Float) {
            sx = x.coerceIn(0f, maxX()); sy = y.coerceIn(0f, maxY())
            invalidate()
            if (pageCount > 0) showPageLabel(currentPage(), pageCount)
            // A page coming into view gets its sharp picture without waiting for the scroll to end.
            val vis = visible()
            if (vis != lastVisible) { lastVisible = vis; refreshSharp() }
        }

        private fun zoomAround(z: Float, fx: Float, fy: Float) {
            val nz = z.coerceIn(1f, 5f)
            if (nz != zoom) generation++
            // Keep the point under the fingers still.
            val cx = (sx + fx) / zoom; val cy = (sy + fy) / zoom
            zoom = nz
            scrollTo(cx * zoom - fx, cy * zoom - fy)
        }

        fun currentPage(): Int {
            if (tops.isEmpty()) return pendingPage
            val mid = (sy + height / 3f) / zoom
            var i = 0
            while (i + 1 < tops.size && tops[i + 1] <= mid) i++
            return i
        }

        fun scrollToPage(i: Int) {
            if (tops.isEmpty()) { pendingPage = i; return }
            scrollTo(sx, (tops[i.coerceIn(0, tops.size - 1)] - gap) * zoom)
            refreshSharp()
        }

        /** Scrolls so [r] (page points) on page [i] is in view, a little below the top. */
        fun reveal(i: Int, r: RectF) {
            if (tops.isEmpty()) return
            val k = baseW / max(1, sizes[i].first)
            val y = (tops[i] + r.top * k) * zoom
            val x = (margin + r.left * k) * zoom
            val nx = if (x < sx || x > sx + width * 0.8f) x - width / 3f else sx
            scrollTo(nx, y - height / 3f)
            refreshSharp()
        }

        fun setHits(byPage: Map<Int, List<RectF>>, now: Hit?) { hitRects = byPage; current = now; invalidate() }

        override fun computeScroll() {
            if (scroller.computeScrollOffset()) {
                scrollTo(scroller.currX.toFloat(), scroller.currY.toFloat())
                postInvalidateOnAnimation()
                if (scroller.isFinished) refreshSharp()
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            scale.onTouchEvent(e)
            if (!scale.isInProgress) gestures.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_UP && scroller.isFinished) refreshSharp()
            return true
        }

        private fun visible(): IntRange {
            if (tops.isEmpty()) return IntRange.EMPTY
            val top = sy / zoom; val bottom = (sy + height) / zoom
            var a = 0
            while (a < tops.size && tops[a] + heights[a] < top) a++
            var b = a
            while (b + 1 < tops.size && tops[b + 1] < bottom) b++
            return a..min(b, tops.size - 1)
        }

        // Draws the pages on screen at the zoom they're shown at (capped, to keep memory in check),
        // in the background; until then the page shows its last picture, scaled.
        private fun refreshSharp() {
            val p = doc ?: return
            val vis = visible()
            if (vis.isEmpty()) return
            sharp.keys.filter { it !in vis }.forEach { sharp.remove(it); sharpWidth.remove(it) }
            val gen = generation
            for (i in vis) {
                val target = targetWidth(i)
                if ((sharpWidth[i] ?: 0) == target) continue
                val key = "$i/$target"
                if (!wanted.add(key)) continue
                Ui.worker.execute {
                    val bmp = if (gen != generation) null else runCatching { p.render(i, target) }.getOrNull()
                    Ui.main.post {
                        wanted.remove(key)
                        if (bmp != null && doc === p && i in visible() && targetWidth(i) == target) {
                            sharp[i] = bmp; sharpWidth[i] = target; invalidate()
                        }
                    }
                }
            }
        }

        // The width to draw page [i] at for the current zoom, capped by pixel count so a tall page
        // never makes a bitmap too big to draw.
        private fun targetWidth(i: Int): Int {
            val (pw, ph) = sizes[i]
            val byPixels = sqrt(MAX_RENDER_PIXELS * pw.toDouble() / max(1, ph)).toInt()
            return max(1, min((baseW * zoom).roundToInt(), byPixels))
        }

        override fun onDraw(c: Canvas) {
            val p = doc ?: return
            c.save()
            c.translate(-sx, -sy)
            c.scale(zoom, zoom)
            for (i in visible()) {
                val dst = RectF(margin, tops[i], margin + baseW, tops[i] + heights[i])
                c.drawRect(dst, paper)
                val bmp = sharp[i] ?: p.cached(i, min(baseW.roundToInt(), targetWidth(i)))
                if (bmp != null && !bmp.isRecycled) c.drawBitmap(bmp, null, dst, pagePaint)
                val k = baseW / max(1, sizes[i].first)
                hitRects[i]?.forEach { r ->
                    val isNow = current?.page == i && current?.rects?.any { it == r } == true
                    c.drawRect(margin + r.left * k, tops[i] + r.top * k, margin + r.right * k, tops[i] + r.bottom * k,
                        if (isNow) currentPaint else hitPaint)
                }
            }
            c.restore()
        }
    }
}

private const val MAX_RENDER_PIXELS = 12_000_000.0
