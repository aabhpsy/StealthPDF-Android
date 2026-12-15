package com.stealthpdf.android

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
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
import android.view.Menu
import android.view.Gravity
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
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
        /** A mark with a size; [w],[h] are fractions of the page's width and height. */
        sealed class Boxed(page: Int, x: Float, y: Float, var w: Float, var h: Float) : EditMark(page, x, y)
        class Sig(page: Int, x: Float, y: Float, w: Float, h: Float, val file: File) : Boxed(page, x, y, w, h)
        /** A rubber stamp: bordered words, with today's date unless [date] is null. */
        class Stamp(page: Int, x: Float, y: Float, w: Float, h: Float, var label: String, var color: Int, var date: String?) : Boxed(page, x, y, w, h)
        /** A line already on the page, retyped. [paper] is the page colour behind it. An empty [text] removes the line. */
        class Replace(page: Int, val run: PdfText.Run, var text: String, val paper: Int, x: Float, y: Float) : EditMark(page, x, y)
    }

    private lateinit var file: File
    private var pdf: PdfPages? = null
    private var form: PdfOps.FormInfo? = null
    private var page = 0
    private val values = LinkedHashMap<String, String>()
    private val marks = ArrayList<EditMark>()
    private var selected: EditMark? = null
        set(v) { field = v; showSelection() }
    private val sigCache = HashMap<File, Bitmap>()

    private lateinit var canvasView: PageCanvas
    private lateinit var editBtn: TextView
    private var pendingSig: File? = null
    private var editMode = false
    private val runs = HashMap<Int, List<PdfText.Run>>()
    private val runsFailed = HashSet<Int>()
    private lateinit var pageLabel: TextView
    private lateinit var hint: TextView
    private lateinit var doneBtn: View

    private val dirty get() = values.isNotEmpty() || marks.isNotEmpty()
    /** True when Android rebuilt this screen (after stopping the app), so kept changes come back without asking. */
    private var rebuilt = false
    /** While the person is still deciding about kept changes, they aren't thrown away. */
    private var keptPending = false
    /** The exact version of the file this screen opened, so a kept draft always matches it. */
    private var draftStamp = ""
    /** True while changes are being written into the file. */
    private var saving = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        routeBack()
        val f = intent.getStringExtra(DocumentActivity.EXTRA_PATH)?.let { File(it) }
        if (f == null || !f.exists() || f.canonicalFile.parentFile != DocStore.dir(this).canonicalFile) { finish(); return }
        file = f
        page = intent.getIntExtra(EXTRA_PAGE, 0)
        rebuilt = savedInstanceState != null
        actionBar?.setDisplayHomeAsUpEnabled(true)
        actionBar?.title = "Fill & sign"

        val root = vbox { setBackgroundColor(Ui.surface(context)) }
        val nav = hbox(6) {
            gravity = Gravity.CENTER
            addWrap(pill("", icon = R.drawable.ic_chevron_left) { go(page - 1) }.apply { contentDescription = "Previous page" }, 4)
            pageLabel = label("", 14f).apply { gravity = Gravity.CENTER; minWidth = dp(110) }
            addWrap(pageLabel, 4)
            addWrap(pill("", icon = R.drawable.ic_chevron_right) { go(page + 1) }.apply { contentDescription = "Next page" }, 4)
        }
        root.addFill(nav)
        canvasView = PageCanvas()
        root.addWeighted(canvasView)
        val hintRow = hbox(8) {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(2))
            hint = label(HINT, 13f, color = Ui.subtext(context)).apply { gravity = Gravity.CENTER }
            addWeighted(hint)
            // Finishes placing or moving text, a signature or a stamp.
            doneBtn = pill("Done", filled = true, icon = R.drawable.ic_check) { selected = null; canvasView.invalidate() }
                .apply { visibility = View.GONE; contentDescription = "Done with this item" }
            addWrap(doneBtn, 2)
        }
        root.addFill(hintRow)
        val bottom = hbox(10) {
            setBackgroundColor(Ui.card(context))
            addWeighted(toolButton(R.drawable.ic_text_fields, "Add text") { addText() }.narrow(), 1f, 2)
            editBtn = toolButton(R.drawable.ic_edit, "Edit text") { toggleEditText() }.narrow()
            addWeighted(editBtn, 1f, 2)
            addWeighted(toolButton(R.drawable.ic_signature, "Sign") { sign() }.narrow(), 1f, 2)
            addWeighted(toolButton(R.drawable.ic_approval, "Stamp") { stamp() }.narrow(), 1f, 2)
            addWeighted(pill("Save", filled = true, icon = R.drawable.ic_save) { save() }, 1.2f, 4)
        }
        root.addFill(bottom)
        setContentView(root)
        // This screen pans for the keyboard itself.
        fitSystemBars(ime = false)
        load()
        tipOnce("fill_sign", R.drawable.ic_signature, "Fill and sign", listOf(
            R.drawable.ic_touch_app to "Tap a shaded box to fill it in.",
            R.drawable.ic_text_fields to "Add text puts new words anywhere. Edit text changes words already on the page.",
            R.drawable.ic_signature to "Sign with your finger, or from a photo of your signature on paper.",
            R.drawable.ic_approval to "Stamp adds Approved, Paid, Draft and more, or your own words, with today's date.",
            R.drawable.ic_swipe to "Drag text, a signature or a stamp to move it. Pinch to zoom.",
            R.drawable.ic_check to "Tap Done when it's in the right place.",
            R.drawable.ic_chevron_right to "Swipe left or right on the page to change pages.",
        ))
        if (Tips.seen(this, "fill_sign")) tipOnce("fill_sign_done_swipe", R.drawable.ic_check, "Two small changes", listOf(
            R.drawable.ic_check to "After you add or move text, a signature or a stamp, tap Done when it's right.",
            R.drawable.ic_chevron_right to "Swipe left or right on the page to change pages.",
        )) else Tips.mark(this, "fill_sign_done_swipe")
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Help")
        return true
    }

    override fun onPause() {
        super.onPause()
        // What was typed, signed or stamped is kept until it's saved or discarded.
        if (!::file.isInitialized || pdf == null || saving) return
        if (keptPending && !isFinishing) return
        if (isFinishing || !dirty) EditDrafts.clearFill(this, file)
        else EditDrafts.saveFill(this, file, draftStamp, draftJson())
    }

    override fun onDestroy() {
        pdf?.close()
        sigCache.values.forEach { it.recycle() }
        // Placed signatures are private copies; once the page is saved or dropped they go.
        if (isFinishing) marks.filterIsInstance<EditMark.Sig>().forEach { runCatching { it.file.delete() } }
        super.onDestroy()
    }

    private fun load() {
        val versionStamp = EditDrafts.stampOf(file)
        background({
            if (PdfOps.security(file) == PdfOps.Security.PASSWORD) throw IllegalStateException("This file needs its password first.")
            Pair(PdfPages(file), PdfOps.readForm(file))
        }) { r ->
            r.onSuccess { (pages, info) ->
                pdf = pages; form = info
                draftStamp = versionStamp
                page = page.coerceIn(0, pages.count - 1)
                if (info.hasXfa) info("About this form", "This form was made in a special format that some apps can't fill reliably. If a box doesn't take your typing, use Add text instead.")
                showPage()
                offerKept()
            }.onFailure { info("Couldn't open", it.friendly()); finish() }
        }
    }

    /** Shows Done and how to move or resize while something is picked, the usual hint otherwise. */
    private fun showSelection() {
        if (!::doneBtn.isInitialized) return
        val m = selected
        doneBtn.visibility = if (m != null) View.VISIBLE else View.GONE
        val t = when (m) {
            null -> if ((pdf?.count ?: 0) > 1) "$HINT Swipe sideways to change pages." else HINT
            is EditMark.Boxed -> "Drag to move, drag the round corner to resize. Tap it for options."
            else -> "Drag to move. Tap it for options."
        }
        // Called on every drag step, so only touch the label when the words change.
        if (hint.text.toString() != t) hint.text = t
    }

    private fun go(p: Int) {
        val n = pdf?.count ?: return
        if (p !in 0 until n) return
        page = p; selected = null
        showPage()
        if (editMode) loadRuns()
    }

    private fun showPage() {
        val pages = pdf ?: return
        pageLabel.text = "Page ${page + 1} of ${pages.count}"
        showSelection()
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
        val items = ArrayList<SheetItem>()
        saved.forEachIndexed { i, f -> items.add(SheetItem(R.drawable.ic_ink_pen, "Signature ${i + 1}") { placeSignature(f) }) }
        items.add(SheetItem(R.drawable.ic_draw, "Draw a new signature") { SignatureStore.draw(this) { placeSignature(it) } })
        items.add(SheetItem(R.drawable.ic_photo_camera, "Photo of a signature on paper") { importSignature(SignatureImportActivity.SOURCE_CAMERA) })
        items.add(SheetItem(R.drawable.ic_photo_library, "Signature picture from your phone") { importSignature(SignatureImportActivity.SOURCE_PICTURE) })
        if (saved.isNotEmpty()) items.add(SheetItem(R.drawable.ic_delete, "Delete saved signatures", danger = true) {
            confirm("Delete saved signatures?", "They are removed from this phone. Signatures already in PDFs stay.", "Delete") {
                SignatureStore.clear(this); toast("Saved signatures deleted.")
            }
        })
        actionSheet("Sign", items)
    }

    private fun importSignature(source: String) {
        startActivityForResult(Intent(this, SignatureImportActivity::class.java).putExtra(SignatureImportActivity.EXTRA_SOURCE, source), REQ_SIG)
    }

    @Deprecated("Framework API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SIG || resultCode != RESULT_OK) return
        // Only a file in the saved-signatures folder is placed.
        val f = data?.getStringExtra(SignatureImportActivity.EXTRA_SAVED)?.let { File(it) } ?: return
        if (!f.exists() || f.canonicalFile.parentFile != SignatureStore.dir(this).canonicalFile) return
        pendingSig = f
    }

    override fun onResume() {
        super.onResume()
        // Placed once the page is showing, so it lands in view.
        pendingSig?.let { f -> pendingSig = null; canvasView.post { placeSignature(f) } }
    }

    /** Each placed signature uses its own copy, so deleting saved signatures can't drop it. */
    private fun placeSignature(saved: File) {
        val f = File(EditDrafts.sigDir(this), "placed_sig_${System.nanoTime()}.png")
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

    private fun stamp() {
        val items = StampArt.PRESETS.map { p ->
            SheetItem(R.drawable.ic_approval, p.label.lowercase().replaceFirstChar { it.uppercase() }) { placeStamp(p.label, p.color) }
        } + SheetItem(R.drawable.ic_edit, "Your own words") {
            ask("Stamp words", "", hint = "For example: Checked by Aabhash", ok = "Add") { typed ->
                val t = typed.replace('\n', ' ').trim().let { StampArt.clip(it) }
                if (t.isNotEmpty()) placeStamp(t.uppercase(), StampArt.RED)
            }
        }
        actionSheet("Stamp", items, note = "Today's date is added. Tap a placed stamp to change it.")
    }

    private fun stampSize(m: EditMark.Stamp, width: Float) {
        val (pw, ph) = pageSize(m.page)
        m.w = width
        m.h = width * pw / ph / StampArt.aspect(m.label, m.date)
    }

    private fun placeStamp(label: String, color: Int) {
        val (cx, cy) = canvasView.visibleCenter()
        val m = EditMark.Stamp(page, 0f, 0f, 0f, 0f, label, color, StampArt.today())
        stampSize(m, if (label.length > 10) 0.42f else 0.3f)
        m.x = (cx - m.w / 2).coerceIn(0f, max(0f, 1f - m.w)); m.y = (cy - m.h / 2).coerceIn(0f, max(0f, 1f - m.h))
        marks.add(m); selected = m
        canvasView.invalidate()
    }

    private fun markOptions(m: EditMark) {
        when (m) {
            is EditMark.Text -> {
                val redraw = { canvasView.invalidate() }
                actionSheet("Text", listOf(
                    SheetItem(R.drawable.ic_edit, "Change text") { ask("Change text", m.text, ok = "Done") { if (it.isNotBlank()) m.text = it.trim(); redraw() } },
                    SheetItem(R.drawable.ic_add, "Bigger") { m.sizePt = min(48f, m.sizePt + 2f); redraw() },
                    SheetItem(R.drawable.ic_text_fields, "Smaller") { m.sizePt = max(6f, m.sizePt - 2f); redraw() },
                    SheetItem(R.drawable.ic_contrast, "Black") { m.color = Color.BLACK; redraw() },
                    SheetItem(R.drawable.ic_ink_pen, "Blue") { m.color = 0xFF1A3FA0.toInt(); redraw() },
                    SheetItem(R.drawable.ic_ink_pen, "Red") { m.color = 0xFFB3261E.toInt(); redraw() },
                    SheetItem(R.drawable.ic_delete, "Remove", danger = true) { marks.remove(m); selected = null; redraw() },
                ))
            }
            is EditMark.Replace -> actionSheet("Changed text", listOf(
                SheetItem(R.drawable.ic_edit, "Change again") {
                    ask("Change text", m.text, hint = if (m.run.cover) "Leave empty to cover this line" else "Leave empty to remove this line", ok = "Done") { m.text = it.replace('\n', ' ').trimEnd(); canvasView.invalidate() }
                },
                SheetItem(R.drawable.ic_undo, "Undo this change") { marks.remove(m); selected = null; canvasView.invalidate() },
            ), note = "Was: ${m.run.text}")
            is EditMark.Stamp -> {
                val redraw = {
                    stampSize(m, m.w)
                    m.y = m.y.coerceIn(0f, max(0f, 1f - m.h)) // a taller stamp stays on the page
                    canvasView.invalidate()
                }
                actionSheet("Stamp", listOf(
                    SheetItem(R.drawable.ic_edit, "Change words") {
                        ask("Stamp words", m.label, ok = "Done") { t ->
                            val v = t.replace('\n', ' ').trim().let { StampArt.clip(it) }
                            if (v.isNotEmpty()) { m.label = v.uppercase(); redraw() }
                        }
                    },
                    if (m.date != null) SheetItem(R.drawable.ic_close, "Remove the date") { m.date = null; redraw() }
                    else SheetItem(R.drawable.ic_add, "Add today's date") { m.date = StampArt.today(); redraw() },
                    SheetItem(R.drawable.ic_contrast, "Green") { m.color = StampArt.GREEN; redraw() },
                    SheetItem(R.drawable.ic_contrast, "Blue") { m.color = StampArt.BLUE; redraw() },
                    SheetItem(R.drawable.ic_contrast, "Red") { m.color = StampArt.RED; redraw() },
                    SheetItem(R.drawable.ic_contrast, "Gray") { m.color = StampArt.GRAY; redraw() },
                    SheetItem(R.drawable.ic_delete, "Remove", danger = true) { marks.remove(m); selected = null; canvasView.invalidate() },
                ), note = "Drag the round handle to resize.")
            }
            is EditMark.Sig -> actionSheet("Signature", listOf(
                SheetItem(R.drawable.ic_delete, "Remove", danger = true) { marks.remove(m); runCatching { m.file.delete() }; selected = null; canvasView.invalidate() },
            ))
        }
    }

    // ---------- Changing text already on the page ----------

    private fun toggleEditText() {
        if (editMode) { setEditMode(false); return }
        setEditMode(true)
        loadRuns()
    }

    private fun setEditMode(on: Boolean) {
        editMode = on
        editBtn.text = if (on) "Done" else "Edit text"
        editBtn.isSelected = on
        selected = null
        canvasView.invalidate()
    }

    private fun loadRuns() {
        val p = page
        if (runs.containsKey(p)) { afterRuns(p); return }
        background({ PdfOps.open(file).use { d -> PdfText.runs(d, p).map { it.forScreen() } } }) { r ->
            runs[p] = r.getOrElse { emptyList() }
            if (r.isFailure) runsFailed.add(p)
            if (p == page && editMode) afterRuns(p)
        }
    }

    private fun afterRuns(p: Int) {
        canvasView.invalidate()
        if (p in runsFailed) { toast("The text on this page couldn't be read for editing. Add text still works."); return }
        if (runs[p].isNullOrEmpty()) {
            toast("No typed text found on this page. If it's a scan, use Add text instead.")
            return
        }
        tipOnce("edit_text", R.drawable.ic_edit, "Edit text", listOf(
            R.drawable.ic_touch_app to "Tap an outlined line to change its words. Leave it empty to remove the line.",
            R.drawable.ic_text_fields to "The page's own font is used when it has every letter you type. If not, the closest standard font is used.",
            R.drawable.ic_save to "Nothing changes in the file until you save.",
        ))
    }

    private fun editRun(r: PdfText.Run, paper: Int) {
        val (pw, ph) = pageSize()
        if (r.cover) toast("This line is part of the page's picture or a fixed drawing. Your words go on top and the old ones are covered, not removed from the file.")
        ask("Change text", r.text, hint = if (r.cover) "Leave empty to cover this line" else "Leave empty to remove this line", ok = "Done") { typed ->
            val t = typed.replace('\n', ' ').trimEnd()
            if (t == r.text) return@ask
            val m = EditMark.Replace(page, r, t, paper, r.box[0] / pw, r.box[1] / ph)
            marks.add(m); selected = null
            canvasView.invalidate()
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
                is EditMark.Stamp -> PdfOps.Mark.Stamp(m.page, m.x * pw, m.y * ph, m.w * pw, m.h * ph, m.label, m.date, m.color)
                is EditMark.Replace -> PdfOps.Mark.Replace(m.page, PdfText.Change(m.run.index, m.run.text, m.run.box, m.text), m.paper)
            }
        }
        val vals = HashMap(values)
        saving = true
        busy("Saving…", { PdfOps.applyFillSign(file, out, vals, lock) }) { r ->
            saving = false
            r.onSuccess { problems ->
                EditDrafts.clearFill(this, file)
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
        if (item.itemId == 1) HelpActivity.open(this, "sign")
        return true
    }

    // ---------- Kept changes ----------

    private fun draftJson(): JSONObject {
        val v = JSONObject()
        for ((k, x) in values) v.put(k, x)
        val a = JSONArray()
        for (m in marks) {
            val o = JSONObject().put("page", m.page).put("x", m.x.toDouble()).put("y", m.y.toDouble())
            when (m) {
                is EditMark.Text -> o.put("t", "text").put("text", m.text).put("size", m.sizePt.toDouble()).put("color", m.color)
                is EditMark.Sig -> o.put("t", "sig").put("sig", m.file.name).put("w", m.w.toDouble()).put("h", m.h.toDouble())
                is EditMark.Stamp -> o.put("t", "stamp").put("label", m.label).put("color", m.color).put("date", m.date ?: JSONObject.NULL)
                    .put("w", m.w.toDouble()).put("h", m.h.toDouble())
                is EditMark.Replace -> o.put("t", "replace").put("index", m.run.index).put("old", m.run.text).put("text", m.text).put("paper", m.paper)
            }
            a.put(o)
        }
        return JSONObject().put("page", page).put("values", v).put("marks", a)
    }

    /** Offers back changes left unsaved last time (or brings them back at once after Android stopped the app). */
    private fun offerKept() {
        val j = EditDrafts.loadFill(this, file) ?: return
        keptPending = true
        if (rebuilt) { restoreKept(j, quiet = true); return }
        AlertDialog.Builder(this)
            .setTitle("Pick up where you left off?")
            .setMessage("You have changes to this document from earlier that weren't saved: what you typed, signed or stamped.")
            .setPositiveButton("Bring them back") { _, _ -> restoreKept(j, quiet = false) }
            .setNegativeButton("Discard") { _, _ -> keptPending = false; EditDrafts.clearFill(this, file) }
            .setCancelable(false)
            .show()
    }

    private fun restoreKept(j: JSONObject, quiet: Boolean) {
        val count = pdf?.count ?: return
        val list = j.optJSONArray("marks") ?: JSONArray()
        val items = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
        val need = items.filter { it.optString("t") == "replace" }.map { it.optInt("page", -1) }.filter { it in 0 until count && !runs.containsKey(it) }.toSet()
        background({
            // Retyped lines are matched to the page's text again, so they still point at the right words.
            if (need.isEmpty()) emptyMap() else PdfOps.open(file).use { d ->
                need.associateWith { p -> runCatching { PdfText.runs(d, p).map { it.forScreen() } }.getOrDefault(emptyList()) }
            }
        }) { r ->
            keptPending = false
            if (isFinishing || isDestroyed) return@background
            r.getOrNull()?.forEach { (p, l) -> runs[p] = l }
            j.optJSONObject("values")?.let { v -> v.keys().forEach { k -> values[k] = v.optString(k) } }
            var lost = 0
            for (o in items) {
                val p = o.optInt("page", -1)
                val x = o.optDouble("x", 0.0).toFloat()
                val y = o.optDouble("y", 0.0).toFloat()
                val w = o.optDouble("w", 0.3).toFloat()
                val h = o.optDouble("h", 0.1).toFloat()
                if (p !in 0 until count) { lost++; continue }
                val m: EditMark? = when (o.optString("t")) {
                    "text" -> EditMark.Text(p, x, y, o.optString("text"), o.optDouble("size", 12.0).toFloat(), o.optInt("color", Color.BLACK))
                    "sig" -> EditDrafts.signature(this, o.optString("sig"))?.let { EditMark.Sig(p, x, y, w, h, it) }
                    "stamp" -> EditMark.Stamp(p, x, y, w, h, o.optString("label"), o.optInt("color", Color.RED), if (o.isNull("date")) null else o.optString("date"))
                    "replace" -> runs[p]?.firstOrNull { it.index == o.optInt("index", -1) && it.text == o.optString("old") }
                        ?.let { run -> EditMark.Replace(p, run, o.optString("text"), o.optInt("paper", Color.WHITE), x, y) }
                    else -> null
                }
                if (m == null) lost++ else marks.add(m)
            }
            val back = j.optInt("page", page)
            if (back != page && back in 0 until count) go(back) else canvasView.invalidate()
            when {
                lost > 0 -> info("Some changes couldn't come back", "$lost of your earlier changes no longer fit this document and were left out.")
                !quiet -> toast("Your changes are back. Tap Save to keep them in the file.")
            }
        }
    }

    @Deprecated("Framework API")
    override fun onBackPressed() = leave()

    private fun leave() {
        // Kept changes are still coming back; leaving now would throw them away.
        if (keptPending) { toast("Bringing your changes back…"); return }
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
        private val runFill = Paint().apply { color = (Ui.ACCENT and 0x00FFFFFF) or 0x1A000000 }
        private val runEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (Ui.ACCENT and 0x00FFFFFF) or 0x99000000.toInt(); style = Paint.Style.STROKE; strokeWidth = dp(1).toFloat()
        }
        private val coverPaint = Paint()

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

        private val swipe = PageSwipe(this,
            canGo = { d -> page + d in 0 until (pdf?.count ?: 0) },
            turn = { d -> setPage(null); go(page + d) })

        fun setPage(b: Bitmap?) {
            bmp = b; zoom = 1f; tx = 0f; ty = 0f
            if (b == null) pageRect.setEmpty()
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

        private fun sigBounds(m: EditMark.Boxed) = RectF(sx(m.x), sy(m.y), sx(m.x + m.w), sy(m.y + m.h))

        private fun runRect(r: PdfText.Run): RectF {
            val k = pxPerPt()
            return RectF(pageRect.left + r.box[0] * k, pageRect.top + r.box[1] * k, pageRect.left + r.box[2] * k, pageRect.top + r.box[3] * k)
        }

        private fun replacePaint(m: EditMark.Replace): TextPaint {
            textPaint.textSize = m.run.size * pxPerPt()
            textPaint.color = 0xFF000000.toInt() or m.run.rgb
            textPaint.typeface = typefaceFor(m.run.fontLabel)
            return textPaint
        }

        private fun replaceBounds(m: EditMark.Replace): RectF {
            val r = runRect(m.run)
            val w = replacePaint(m).measureText(m.text)
            textPaint.typeface = null
            return RectF(r.left, r.top, max(r.right, r.left + w), r.bottom)
        }

        private fun boundsOf(m: EditMark) = when (m) {
            is EditMark.Text -> textBounds(m)
            is EditMark.Boxed -> sigBounds(m)
            is EditMark.Replace -> replaceBounds(m)
        }

        /** The page colour around a line, from the picture of the page. */
        fun paperAround(r: PdfText.Run): Int {
            val b = bmp ?: return Color.WHITE
            val sx = b.width / pageRect.width(); val sy = b.height / pageRect.height()
            val rr = runRect(r)
            val pad = 2f
            val pts = listOf(
                rr.left - pad to rr.top - pad, rr.centerX() to rr.top - pad, rr.right + pad to rr.top - pad,
                rr.left - pad to rr.bottom + pad, rr.centerX() to rr.bottom + pad, rr.right + pad to rr.bottom + pad,
                rr.left - pad to rr.centerY(), rr.right + pad to rr.centerY(),
            )
            val colors = pts.mapNotNull { (x, y) ->
                val px = ((x - pageRect.left) * sx).toInt(); val py = ((y - pageRect.top) * sy).toInt()
                if (px in 0 until b.width && py in 0 until b.height) b.getPixel(px, py) else null
            }
            if (colors.isEmpty()) return Color.WHITE
            return colors.sortedBy { Color.red(it) * 3 + Color.green(it) * 6 + Color.blue(it) }[colors.size / 2] or 0xFF000000.toInt()
        }

        fun runAt(x: Float, y: Float): PdfText.Run? {
            val list = runs[page] ?: return null
            val slop = dp(4).toFloat()
            val changed = marks.filterIsInstance<EditMark.Replace>().filter { it.page == page }.map { it.run.index }.toSet()
            return list.lastOrNull { it.index !in changed && runRect(it).apply { inset(-slop, -slop) }.contains(x, y) }
        }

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

            if (editMode) {
                val changed = marks.filterIsInstance<EditMark.Replace>().filter { it.page == page }.map { it.run.index }.toSet()
                for (r in runs[page].orEmpty()) {
                    if (r.index in changed) continue
                    val rr = runRect(r)
                    canvas.drawRect(rr, runFill); canvas.drawRect(rr, runEdge)
                }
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
                    is EditMark.Stamp -> StampArt.draw(canvas, sigBounds(m), m.label, m.date, m.color)
                    is EditMark.Replace -> {
                        // A preview: the old words covered in the page colour, the new ones on the same line.
                        val old = runRect(m.run).apply { inset(-1f, -1f) }
                        coverPaint.color = m.paper
                        canvas.drawRect(old, coverPaint)
                        if (m.text.isNotEmpty()) {
                            val tp = replacePaint(m)
                            canvas.drawText(m.text, old.left + 1f, pageRect.top + m.run.baseY * pxPerPt(), tp)
                            tp.typeface = null
                        }
                    }
                }
                if (m === selected) {
                    val r = boundsOf(m).apply { inset(-dp(4).toFloat(), -dp(4).toFloat()) }
                    canvas.drawRect(r, selPaint)
                    if (m is EditMark.Boxed) canvas.drawCircle(r.right, r.bottom, dp(9).toFloat(), handlePaint)
                }
            }
        }

        private fun markAt(x: Float, y: Float): EditMark? {
            val slop = dp(8).toFloat()
            return marks.lastOrNull { it.page == page && boundsOf(it).apply { inset(-slop, -slop) }.contains(x, y) }
        }

        private fun tap(x: Float, y: Float) {
            markAt(x, y)?.let { m ->
                if (m === selected || m is EditMark.Replace) markOptions(m) else { selected = m; invalidate() }
                return
            }
            if (editMode) {
                runAt(x, y)?.let { r -> selected = null; invalidate(); editRun(r, paperAround(r)); return }
            }
            if (selected != null) { selected = null; invalidate(); return }
            val fx = (x - pageRect.left) / pageRect.width(); val fy = (y - pageRect.top) / pageRect.height()
            fieldsHere().lastOrNull { fx >= it.box[0] && fx <= it.box[2] && fy >= it.box[1] && fy <= it.box[3] }?.let { editField(it) }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            // A sideways swipe turns the page, unless the page is zoomed in or something is being moved.
            val mayTurn = zoom <= 1.01f && dragging == null && !scaler.isInProgress && e.pointerCount == 1
            if (swipe.onTouch(e, mayTurn)) {
                if (e.actionMasked == MotionEvent.ACTION_MOVE) {
                    // Keep the tap detector from reading this as a tap or long press.
                    val c = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                    taps.onTouchEvent(c); c.recycle()
                }
                return true
            }
            // No page on screen yet (it's loading): nothing to tap or move.
            if (bmp == null || pageRect.isEmpty) return true
            scaler.onTouchEvent(e)
            taps.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = e.x; lastY = e.y; moved = false
                    val sel = selected
                    resizing = false
                    dragging = null
                    if (sel is EditMark.Boxed && sel.page == page) {
                        val r = sigBounds(sel)
                        if (abs(e.x - r.right) < dp(28) && abs(e.y - r.bottom) < dp(28)) { resizing = true; dragging = sel }
                    }
                    if (dragging == null) dragging = markAt(e.x, e.y)?.takeIf { it !is EditMark.Replace }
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
                        if (resizing && m is EditMark.Boxed) {
                            val ratio = m.h / m.w
                            m.w = (m.w + fdx).coerceIn(0.05f, max(0.05f, 1f - m.x))
                            m.w = min(m.w, max(0.05f, (1f - m.y) / ratio))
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

    /** Five tools share one row on a narrow phone. */
    private fun TextView.narrow() = apply { minWidth = 0; minimumWidth = 0; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(2), paddingTop, dp(2), paddingBottom) }

    /** A screen font that looks like the page's font, for the preview. */
    private fun typefaceFor(name: String): android.graphics.Typeface {
        val n = name.lowercase()
        val family = when {
            Regex("courier|mono|consol|typewriter").containsMatchIn(n) -> android.graphics.Typeface.MONOSPACE
            Regex("times|serif|georgia|cambria|garamond|book|minion|palatino|roman|baskerville|caslon").containsMatchIn(n.replace("sans", "")) -> android.graphics.Typeface.SERIF
            else -> android.graphics.Typeface.SANS_SERIF
        }
        val bold = Regex("bold|black|heavy|semibold|demi").containsMatchIn(n)
        val italic = Regex("italic|oblique").containsMatchIn(n)
        val style = when { bold && italic -> android.graphics.Typeface.BOLD_ITALIC; bold -> android.graphics.Typeface.BOLD; italic -> android.graphics.Typeface.ITALIC; else -> android.graphics.Typeface.NORMAL }
        return android.graphics.Typeface.create(family, style)
    }

    companion object {
        private const val HINT = "Tap a box to fill it."
        const val EXTRA_PAGE = "page"
        private const val REQ_SIG = 4301
    }
}
