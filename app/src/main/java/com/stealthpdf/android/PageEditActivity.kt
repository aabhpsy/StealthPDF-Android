package com.stealthpdf.android

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.text.TextPaint
import android.view.GestureDetector
import android.view.Gravity
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.TextView
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Fill & sign: fill the PDF's own form fields, type text anywhere, and place a saved
 * signature. Nothing changes in the file until Save.
 */
class PageEditActivity : Activity() {

    /** Positions are fractions of the displayed page (0..1, top-left origin). */
    sealed class EditMark(var page: Int, var x: Float, var y: Float) {
        /** [x],[y] is the top-left of the text box; [sizePt] is the font size in points. */
        class Text(page: Int, x: Float, y: Float, var text: String, var sizePt: Float, var color: Int) : EditMark(page, x, y)
        /** [w],[h] are fractions of the page's width and height. */
        class Sig(page: Int, x: Float, y: Float, var w: Float, var h: Float, val file: File) : EditMark(page, x, y)
    }

    private lateinit var file: File
    private var pdf: PdfPages? = null
    private var form: PdfOps.FormInfo? = null
    private var page = 0
    private val values = LinkedHashMap<String, String>()
    private val marks = ArrayList<EditMark>()
    private var selected: EditMark? = null
    private val sigCache = HashMap<File, Bitmap>()

    private lateinit var canvasView: PageCanvas
    private lateinit var pageLabel: TextView

    private val dirty get() = values.isNotEmpty() || marks.isNotEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val f = intent.getStringExtra(DocumentActivity.EXTRA_PATH)?.let { File(it) }
        if (f == null || !f.exists() || f.canonicalFile.parentFile != DocStore.dir(this).canonicalFile) { finish(); return }
        file = f
        page = intent.getIntExtra(EXTRA_PAGE, 0)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        actionBar?.title = "Fill & sign"

        val root = vbox { setBackgroundColor(Ui.surface(context)) }
        val nav = hbox(6) {
            gravity = Gravity.CENTER
            addWrap(pill("‹") { go(page - 1) }, 4)
            pageLabel = label("", 14f).apply { gravity = Gravity.CENTER; minWidth = dp(110) }
            addWrap(pageLabel, 4)
            addWrap(pill("›") { go(page + 1) }, 4)
        }
        root.addFill(nav)
        canvasView = PageCanvas()
        root.addWeighted(canvasView)
        val hint = label("Tap a box to fill it. Drag text or a signature to move it, tap it for options.", 13f, color = Ui.subtext(this)).apply {
            gravity = Gravity.CENTER; setPadding(dp(12), dp(4), dp(12), dp(2))
        }
        root.addFill(hint)
        val bottom = hbox(10) {
            setBackgroundColor(Ui.card(context))
            addWeighted(pill("Add text") { addText() }, 1f, 4)
            addWeighted(pill("Sign") { sign() }, 1f, 4)
            addWeighted(pill("Save", filled = true) { save() }, 1f, 4)
        }
        root.addFill(bottom)
        setContentView(root)
        // This screen pans for the keyboard itself.
        fitSystemBars(ime = false)
        load()
    }

    override fun onDestroy() {
        pdf?.close()
        sigCache.values.forEach { it.recycle() }
        // Placed signatures are private copies; once the page is saved or dropped they go.
        if (isFinishing) marks.filterIsInstance<EditMark.Sig>().forEach { runCatching { it.file.delete() } }
        super.onDestroy()
    }

    private fun load() {
        background({
            if (PdfOps.security(file) == PdfOps.Security.PASSWORD) throw IllegalStateException("This file needs its password first.")
            Pair(PdfPages(file), PdfOps.readForm(file))
        }) { r ->
            r.onSuccess { (pages, info) ->
                pdf = pages; form = info
                page = page.coerceIn(0, pages.count - 1)
                if (info.hasXfa) info("About this form", "This form was made in a special format that some apps can't fill reliably. If a box doesn't take your typing, use Add text instead.")
                showPage()
            }.onFailure { info("Couldn't open", it.friendly()); finish() }
        }
    }

    private fun go(p: Int) {
        val n = pdf?.count ?: return
        if (p !in 0 until n) return
        page = p; selected = null
        showPage()
    }

    private fun showPage() {
        val pages = pdf ?: return
        pageLabel.text = "Page ${page + 1} of ${pages.count}"
        val want = min(2400, resources.displayMetrics.widthPixels * 2)
        val p = page
        Ui.worker.execute {
            val b = runCatching { pages.render(p, want) }.getOrNull()
            Ui.main.post { if (p == page && !isDestroyed) canvasView.setPage(b) }
        }
    }

    private fun pageSize(p: Int = page): Pair<Float, Float> =
        form?.pageSizes?.getOrNull(p) ?: pdf?.size(p)?.let { Pair(it.first.toFloat(), it.second.toFloat()) } ?: Pair(595f, 842f)

    // ---------- Fields ----------

    private fun fieldsHere() = form?.fields?.filter { it.page == page } ?: emptyList()

    private fun valueOf(f: PdfOps.FormField) = values[f.name] ?: f.value

    private fun isOn(f: PdfOps.FormField): Boolean {
        val v = valueOf(f)
        return when (f.kind) {
            PdfOps.FieldKind.CHECKBOX -> v.isNotEmpty() && v != "Off"
            PdfOps.FieldKind.RADIO -> v.isNotEmpty() && v == f.onValue
            else -> false
        }
    }

    private fun editField(f: PdfOps.FormField) {
        if (f.readOnly) { toast("This box is locked by the form."); return }
        when (f.kind) {
            PdfOps.FieldKind.CHECKBOX -> { values[f.name] = if (isOn(f)) "Off" else f.onValue.ifEmpty { "Yes" }; canvasView.invalidate() }
            PdfOps.FieldKind.RADIO -> { if (f.onValue.isNotEmpty()) { values[f.name] = f.onValue; canvasView.invalidate() } }
            PdfOps.FieldKind.CHOICE -> {
                if (f.options.isEmpty()) ask(f.label, valueOf(f)) { values[f.name] = it; canvasView.invalidate() }
                else choose(f.label, f.options) { values[f.name] = f.options[it]; canvasView.invalidate() }
            }
            PdfOps.FieldKind.TEXT -> ask(f.label, valueOf(f), multiline = f.multiline, ok = "Done") { values[f.name] = it; canvasView.invalidate() }
        }
    }

    // ---------- Text and signatures ----------

    private fun addText() {
        ask("Add text", "", hint = "Type here", ok = "Add") { text ->
            if (text.isBlank()) return@ask
            val (cx, cy) = canvasView.visibleCenter()
            val m = EditMark.Text(page, (cx - 0.15f).coerceIn(0f, 0.9f), cy.coerceIn(0f, 0.95f), text.trim(), 12f, Color.BLACK)
            marks.add(m); selected = m
            canvasView.invalidate()
        }
    }

    private fun sign() {
        val saved = SignatureStore.list(this)
        val items = saved.indices.map { "Signature ${it + 1}" } + "Draw a new signature" + (if (saved.isNotEmpty()) listOf("Delete saved signatures") else emptyList())
        choose("Sign", items) { which ->
            when {
                which < saved.size -> placeSignature(saved[which])
                which == saved.size -> SignatureStore.draw(this) { placeSignature(it) }
                else -> confirm("Delete saved signatures?", "They are removed from this phone. Signatures already in PDFs stay.", "Delete") {
                    SignatureStore.clear(this); toast("Saved signatures deleted.")
                }
            }
        }
    }

    /** Each placed signature uses its own copy, so deleting saved signatures can't drop it. */
    private fun placeSignature(saved: File) {
        val f = File(DocStore.tmpDir(this), "placed_sig_${System.nanoTime()}.png")
        runCatching { saved.copyTo(f, overwrite = true) }.onFailure { toast("Couldn't use that signature."); return }
        placeSignatureFile(f)
    }

    private fun placeSignatureFile(f: File) {
        val (pw, ph) = pageSize()
        val w = 0.35f
        val h = w * pw / ph / SignatureStore.aspect(f)
        val (cx, cy) = canvasView.visibleCenter()
        val m = EditMark.Sig(page, (cx - w / 2).coerceIn(0f, 1f - w), (cy - h / 2).coerceIn(0f, max(0f, 1f - h)), w, h, f)
        marks.add(m); selected = m
        canvasView.invalidate()
    }

    private fun markOptions(m: EditMark) {
        when (m) {
            is EditMark.Text -> choose("Text", listOf("Change text", "Bigger", "Smaller", "Black", "Blue", "Red", "Remove")) { w ->
                when (w) {
                    0 -> ask("Change text", m.text, ok = "Done") { if (it.isNotBlank()) m.text = it.trim(); canvasView.invalidate() }
                    1 -> m.sizePt = min(48f, m.sizePt + 2f)
                    2 -> m.sizePt = max(6f, m.sizePt - 2f)
                    3 -> m.color = Color.BLACK
                    4 -> m.color = 0xFF1A3FA0.toInt()
                    5 -> m.color = 0xFFB3261E.toInt()
                    6 -> { marks.remove(m); selected = null }
                }
                canvasView.invalidate()
            }
            is EditMark.Sig -> choose("Signature", listOf("Remove")) { marks.remove(m); runCatching { m.file.delete() }; selected = null; canvasView.invalidate() }
        }
    }

    // ---------- Saving ----------

    private fun save() {
        if (!dirty) { finish(); return }
        val hasFields = values.isNotEmpty()
        if (!hasFields) { write(lock = false); return }
        AlertDialog.Builder(this)
            .setTitle("Save the filled form")
            .setItems(arrayOf(
                "Finish and lock the boxes (best for sending)",
                "Keep the boxes editable"
            )) { _, which -> write(lock = which == 0) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun write(lock: Boolean) {
        val out = marks.map { m ->
            val (pw, ph) = pageSize(m.page)
            when (m) {
                // The PDF side anchors text at its baseline; ours is the box top.
                is EditMark.Text -> PdfOps.Mark.Text(m.page, m.x * pw, m.y * ph + m.sizePt * 0.9f, m.text, m.sizePt, m.color)
                is EditMark.Sig -> PdfOps.Mark.Picture(m.page, m.x * pw, m.y * ph, m.w * pw, m.h * ph, m.file)
            }
        }
        val vals = HashMap(values)
        busy("Saving…", { PdfOps.applyFillSign(file, out, vals, lock) }) { r ->
            r.onSuccess { problems ->
                // The signatures are in the PDF now, so their working copies can go.
                marks.filterIsInstance<EditMark.Sig>().forEach { runCatching { it.file.delete() } }
                values.clear(); marks.clear()
                if (problems.isEmpty()) { toast("Saved."); finish() }
                else AlertDialog.Builder(this).setTitle("Saved, with a note").setMessage(problems.distinct().joinToString("\n\n"))
                    .setPositiveButton("OK") { _, _ -> finish() }.show()
            }.onFailure { info("Couldn't save", it.friendly()) }
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) leave()
        return true
    }

    @Deprecated("Framework API")
    override fun onBackPressed() = leave()

    private fun leave() {
        if (!dirty) { finish(); return }
        AlertDialog.Builder(this).setTitle("Save your changes?")
            .setPositiveButton("Save") { _, _ -> save() }
            .setNegativeButton("Discard") { _, _ -> finish() }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun sigBitmap(f: File): Bitmap? = sigCache[f] ?: BitmapFactory.decodeFile(f.path)?.also { sigCache[f] = it }

    // ---------- The page view ----------

    /** Shows one page with pinch zoom and pan, and draws fields and marks over it. */
    inner class PageCanvas : View(this@PageEditActivity) {
        private var bmp: Bitmap? = null
        private var zoom = 1f
        private var tx = 0f
        private var ty = 0f
        private val pageRect = RectF()

        private val paperPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val fieldFill = Paint().apply { color = 0x221E8C7E }
        private val fieldEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x881E8C7E.toInt(); style = Paint.Style.STROKE; strokeWidth = dp(1).toFloat() }
        private val valueBack = Paint().apply { color = 0xEEFFFFFF.toInt() }
        private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Ui.ACCENT; style = Paint.Style.STROKE; strokeWidth = dp(2).toFloat()
            pathEffect = DashPathEffect(floatArrayOf(dp(6).toFloat(), dp(4).toFloat()), 0f)
        }
        private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.ACCENT }

        private var dragging: EditMark? = null
        private var resizing = false
        private var lastX = 0f
        private var lastY = 0f
        private var moved = false

        private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                zoomAround(zoom * d.scaleFactor, d.focusX, d.focusY); return true
            }
        })
        private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { tap(e.x, e.y); return true }
            override fun onDoubleTap(e: MotionEvent): Boolean { zoomAround(if (zoom > 1.5f) 1f else 2.5f, e.x, e.y); return true }
        })

        init { setBackgroundColor(Ui.surface(context)) }

        fun setPage(b: Bitmap?) {
            bmp = b; zoom = 1f; tx = 0f; ty = 0f
            layoutPage(); invalidate()
        }

        private fun baseScale(): Float {
            val b = bmp ?: return 1f
            val pad = dp(12) * 2f
            return min((width - pad) / b.width, (height - pad) / b.height)
        }

        private fun layoutPage() {
            val b = bmp ?: return
            val s = baseScale() * zoom
            val w = b.width * s; val h = b.height * s
            // Center when smaller than the view, otherwise keep the page covering the view.
            tx = if (w <= width) 0f else tx.coerceIn((width - w) / 2, (w - width) / 2)
            ty = if (h <= height) 0f else ty.coerceIn((height - h) / 2, (h - height) / 2)
            val l = (width - w) / 2 + tx; val t = (height - h) / 2 + ty
            pageRect.set(l, t, l + w, t + h)
        }

        private fun zoomAround(z: Float, fx: Float, fy: Float) {
            val nz = z.coerceIn(1f, 5f)
            val k = nz / zoom
            val cx = width / 2f + tx; val cy = height / 2f + ty
            tx += (fx - cx) * (1 - k); ty += (fy - cy) * (1 - k)
            zoom = nz
            layoutPage(); invalidate()
        }

        /** Center of what's on screen, as page fractions. */
        fun visibleCenter(): Pair<Float, Float> {
            if (pageRect.width() <= 0f) return Pair(0.5f, 0.5f)
            return Pair(((width / 2f - pageRect.left) / pageRect.width()).coerceIn(0.1f, 0.9f),
                ((height / 2f - pageRect.top) / pageRect.height()).coerceIn(0.1f, 0.9f))
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { layoutPage() }

        private fun sx(fx: Float) = pageRect.left + fx * pageRect.width()
        private fun sy(fy: Float) = pageRect.top + fy * pageRect.height()
        private fun pxPerPt() = pageRect.height() / pageSize().second

        private fun textBounds(m: EditMark.Text): RectF {
            textPaint.textSize = m.sizePt * pxPerPt()
            val w = textPaint.measureText(m.text)
            val l = sx(m.x); val t = sy(m.y)
            return RectF(l, t, l + w, t + textPaint.textSize * 1.15f)
        }

        private fun sigBounds(m: EditMark.Sig) = RectF(sx(m.x), sy(m.y), sx(m.x + m.w), sy(m.y + m.h))

        private fun boundsOf(m: EditMark) = when (m) { is EditMark.Text -> textBounds(m); is EditMark.Sig -> sigBounds(m) }

        override fun onDraw(canvas: Canvas) {
            val b = bmp ?: return
            canvas.drawRect(pageRect, Paint().apply { color = 0x22000000 })
            canvas.drawBitmap(b, null, pageRect, paperPaint)

            for (f in fieldsHere()) {
                val r = RectF(sx(f.box[0]), sy(f.box[1]), sx(f.box[2]), sy(f.box[3]))
                val v = valueOf(f)
                val changed = values.containsKey(f.name)
                if (!f.readOnly) canvas.drawRect(r, fieldFill)
                when (f.kind) {
                    PdfOps.FieldKind.CHECKBOX, PdfOps.FieldKind.RADIO -> if (changed) {
                        canvas.drawRect(r, valueBack)
                        if (isOn(f)) {
                            textPaint.color = Color.BLACK
                            textPaint.textSize = r.height() * 0.85f
                            val mark = if (f.kind == PdfOps.FieldKind.RADIO) "●" else "✓"
                            canvas.drawText(mark, r.centerX() - textPaint.measureText(mark) / 2, r.bottom - r.height() * 0.18f, textPaint)
                        }
                    }
                    else -> if (changed) {
                        canvas.drawRect(r, valueBack)
                        textPaint.color = Color.BLACK
                        textPaint.textSize = min(r.height() * 0.7f, 12f * pxPerPt())
                        canvas.save(); canvas.clipRect(r)
                        canvas.drawText(v.replace('\n', ' '), r.left + dp(2), r.centerY() + textPaint.textSize * 0.35f, textPaint)
                        canvas.restore()
                    }
                }
                if (!f.readOnly) canvas.drawRect(r, fieldEdge)
            }

            for (m in marks) {
                if (m.page != page) continue
                when (m) {
                    is EditMark.Text -> {
                        val r = textBounds(m)
                        textPaint.color = m.color
                        canvas.drawText(m.text, r.left, r.top + textPaint.textSize * 0.9f, textPaint)
                    }
                    is EditMark.Sig -> sigBitmap(m.file)?.let { canvas.drawBitmap(it, null, sigBounds(m), paperPaint) }
                }
                if (m === selected) {
                    val r = boundsOf(m).apply { inset(-dp(4).toFloat(), -dp(4).toFloat()) }
                    canvas.drawRect(r, selPaint)
                    if (m is EditMark.Sig) canvas.drawCircle(r.right, r.bottom, dp(9).toFloat(), handlePaint)
                }
            }
        }

        private fun markAt(x: Float, y: Float): EditMark? {
            val slop = dp(8).toFloat()
            return marks.lastOrNull { it.page == page && boundsOf(it).apply { inset(-slop, -slop) }.contains(x, y) }
        }

        private fun tap(x: Float, y: Float) {
            markAt(x, y)?.let { m ->
                if (m === selected) markOptions(m) else { selected = m; invalidate() }
                return
            }
            if (selected != null) { selected = null; invalidate(); return }
            val fx = (x - pageRect.left) / pageRect.width(); val fy = (y - pageRect.top) / pageRect.height()
            fieldsHere().lastOrNull { fx >= it.box[0] && fx <= it.box[2] && fy >= it.box[1] && fy <= it.box[3] }?.let { editField(it) }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            scaler.onTouchEvent(e)
            taps.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = e.x; lastY = e.y; moved = false
                    val sel = selected
                    resizing = false
                    dragging = null
                    if (sel is EditMark.Sig && sel.page == page) {
                        val r = sigBounds(sel)
                        if (abs(e.x - r.right) < dp(28) && abs(e.y - r.bottom) < dp(28)) { resizing = true; dragging = sel }
                    }
                    if (dragging == null) dragging = markAt(e.x, e.y)
                    if (dragging != null) parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_POINTER_DOWN -> dragging = null
                MotionEvent.ACTION_MOVE -> {
                    if (scaler.isInProgress || e.pointerCount > 1) { lastX = e.x; lastY = e.y; return true }
                    val dx = e.x - lastX; val dy = e.y - lastY
                    if (!moved && abs(e.x - lastX) + abs(e.y - lastY) < dp(4)) return true
                    moved = true
                    val m = dragging
                    if (m != null) {
                        selected = m
                        val fdx = dx / pageRect.width(); val fdy = dy / pageRect.height()
                        if (resizing && m is EditMark.Sig) {
                            val ratio = m.h / m.w
                            m.w = (m.w + fdx).coerceIn(0.05f, max(0.05f, 1f - m.x))
                            m.h = m.w * ratio
                        } else {
                            m.x = (m.x + fdx).coerceIn(-0.05f, 0.98f)
                            m.y = (m.y + fdy).coerceIn(-0.02f, 0.98f)
                        }
                    } else if (zoom > 1f) {
                        tx += dx; ty += dy; layoutPage()
                    }
                    lastX = e.x; lastY = e.y
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragging = null; resizing = false }
            }
            return true
        }
    }

    companion object {
        const val EXTRA_PAGE = "page"
    }
}
