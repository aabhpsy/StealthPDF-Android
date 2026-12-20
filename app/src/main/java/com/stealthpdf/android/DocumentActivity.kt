package com.stealthpdf.android

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.stealthpdf.core.PagePlan
import com.stealthpdf.core.PageRanges
import java.io.File

/**
 * One document's pages: turn, move, delete, copy pages out, split, add more pages, and
 * reach Fill & sign, compress and share. Page changes are saved only when you tap Save.
 */
class DocumentActivity : Activity() {

    private lateinit var file: File
    private var pdf: PdfPages? = null
    private var loadedStamp = 0L
    private var plan = PagePlan(0)
    /** The exact version of the file the pages on screen came from. */
    private var draftStamp = ""
    /** True while page changes are being written, so no draft is kept from a half-saved state. */
    private var saving = false
    private val selected = sortedSetOf<Int>()
    private var security = PdfOps.Security.NONE

    private lateinit var grid: GridView
    private lateinit var saveBar: LinearLayout
    private lateinit var banner: LinearLayout
    private lateinit var textCue: LinearLayout
    private lateinit var selInfo: TextView
    private val adapter = PageAdapter()
    private var cellWidth = 0
    private var pendingAction = 0
    private var firstShow = true
    private val needsChoice = ArrayList<View>()
    private lateinit var undoBtn: View

    // Dragging a page: where it started, where it is now, and the last finger position.
    private var dragFrom = -1
    private var dragTo = -1
    private var dragY = 0f
    private var dragX = 0f
    private var edgeScroll = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        routeBack()
        val path = intent.getStringExtra(EXTRA_PATH)
        val f = path?.let { File(it) }
        // Only files inside the app's own library can be opened here.
        if (f == null || !f.exists() || f.canonicalFile.parentFile != DocStore.dir(this).canonicalFile) { finish(); return }
        file = f
        actionBar?.setDisplayHomeAsUpEnabled(true)

        val root = vbox { setBackgroundColor(Ui.surface(context)) }
        banner = hbox(12) {
            setBackgroundColor(0xFFFFF4D6.toInt())
            addWeighted(label("This PDF limits printing or copying. Saving any change removes those limits.", 14f, color = 0xFF5A4300.toInt()))
            addWrap(pill("Remove limits", icon = R.drawable.ic_lock_open) { removeLimits() })
            visibility = View.GONE
        }
        root.addFill(banner)
        // Scans have no text yet: offer to make them searchable right where it's seen.
        textCue = vbox(12) {
            background = roundRect(Ui.card(context), dp(14).toFloat(), Ui.ACCENT, dp(1))
            addFill(hbox {
                gravity = Gravity.CENTER_VERTICAL
                addView(ImageView(context).apply { setImageResource(R.drawable.ill_text) }, LinearLayout.LayoutParams(dp(56), dp(42)).apply { marginEnd = dp(10) })
                addWeighted(label("No searchable text yet. Make the words findable and copyable, offline.", 14f))
                addView(android.widget.ImageButton(context).apply {
                    setImageResource(R.drawable.ic_close)
                    imageTintList = android.content.res.ColorStateList.valueOf(Ui.subtext(context))
                    background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33808080), null, null)
                    contentDescription = "Not now"
                    setOnClickListener { hideTextCue(remember = true) }
                }, LinearLayout.LayoutParams(dp(40), dp(40)))
            })
            addView(pill("Make text searchable", filled = true, icon = R.drawable.ic_text_fields) { withSaved { startOcr() } },
                LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; topMargin = dp(8) })
            visibility = View.GONE
        }
        root.addView(textCue, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(10), dp(12), 0) })

        pendingAction = savedInstanceState?.getInt("pendingAction") ?: 0
        grid = GridView(this).apply {
            horizontalSpacing = dp(16)
            verticalSpacing = dp(16)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            setPadding(dp(16), dp(16), dp(16), dp(16))
            clipToPadding = false
            adapter = this@DocumentActivity.adapter
            onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ -> onPageTap(pos) }
            onItemLongClickListener = AdapterView.OnItemLongClickListener { _, v, pos, _ -> startDrag(v, pos); true }
            setOnDragListener { _, e -> onDrag(e) }
        }
        root.addWeighted(grid)
        fitGrid()

        selInfo = label("", 13f, color = Ui.subtext(this)).apply {
            gravity = Gravity.CENTER; setPadding(dp(12), dp(6), dp(12), dp(2))
        }
        root.addFill(selInfo)

        val tools = hbox(4) {
            fun tool(icon: Int, text: String, choice: Boolean, go: () -> Unit) =
                toolButton(icon, text) { go() }.also { addWrap(it); if (choice) needsChoice.add(it) }
            tool(R.drawable.ic_visibility, "Read", false) { withSaved { ReaderActivity.open(this@DocumentActivity, file) } }
            tool(R.drawable.ic_rotate_right, "Turn", true) { turnSelected() }
            tool(R.drawable.ic_chevron_left, "Earlier", true) { moveSelected(-1) }
            tool(R.drawable.ic_chevron_right, "Later", true) { moveSelected(1) }
            tool(R.drawable.ic_delete, "Delete", true) { deleteSelected() }
            tool(R.drawable.ic_content_copy, "Copy out", true) { extractSelected() }
            tool(R.drawable.ic_select_all, "Select all", false) { selectAll() }
            undoBtn = tool(R.drawable.ic_undo, "Undo", false) { plan.undo(); selected.clear(); changed() }
        }
        root.addFill(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; setBackgroundColor(Ui.card(context)); addView(tools) })

        saveBar = hbox(10) {
            setBackgroundColor(Ui.card(context))
            addWeighted(label("Unsaved page changes", 14f))
            addWrap(pill("Discard", icon = R.drawable.ic_close) { reload(force = true) }, 4)
            addWrap(pill("Save", filled = true, icon = R.drawable.ic_save) { savePlan {} }, 4)
            visibility = View.GONE
        }
        root.addFill(saveBar)

        val bottom = hbox(10) {
            setBackgroundColor(Ui.card(context))
            addWeighted(pill("Fill & sign", icon = R.drawable.ic_signature) { openEditor(selected.firstOrNull() ?: 0) }, 1f, 4)
            addWeighted(pill("Share", filled = true, icon = R.drawable.ic_share) { withSaved { ShareProvider.share(this@DocumentActivity, listOf(file)) } }, 1f, 4)
        }
        root.addFill(bottom)
        root.smoothChanges()
        setContentView(root)
        fitSystemBars()
        tipOnce("document", R.drawable.ic_grid_view, "Arrange your pages", listOf(
            R.drawable.ic_touch_app to "Tap a page to see it up close, fill it in or sign it.",
            R.drawable.ic_swipe to "Press and hold a page, then drag it to a new spot.",
            R.drawable.ic_select_all to "Press and hold without moving to choose pages, then turn, delete or copy them out.",
            R.drawable.ic_save to "Page changes wait for you to tap Save, and Undo steps back.",
        ))
    }

    /** Two columns on phones, four on wide screens; redone when the screen turns. */
    private fun fitGrid() {
        val cols = if (resources.configuration.screenWidthDp >= 600) 4 else 2
        cellWidth = (resources.displayMetrics.widthPixels - dp(16) * (cols + 1)) / cols
        grid.numColumns = cols
        adapter.notifyDataSetChanged()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        fitGrid()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("pendingAction", pendingAction)
    }

    override fun onResume() {
        super.onResume()
        if (::file.isInitialized) reload(force = false)
    }

    override fun onPause() {
        super.onPause()
        // Unsaved page changes are kept, so closing the app or the phone stopping it loses nothing.
        // Before the pages have loaded (or while saving) there is nothing to keep, and a draft from earlier must stay.
        if (!::file.isInitialized || !file.exists() || pdf == null || firstShow || saving) return
        if (isFinishing || plan.isUnchanged) EditDrafts.clearPlan(this, file)
        else EditDrafts.savePlan(this, file, draftStamp, plan.list.toList())
    }

    override fun onDestroy() {
        pdf?.close()
        super.onDestroy()
    }

    private fun checkText() {
        val key = "no_cue_" + file.name
        if (!Ocr.isSupported || security == PdfOps.Security.PASSWORD || getSharedPreferences("ocr", MODE_PRIVATE).getBoolean(key, false)) {
            hideTextCue(remember = false); return
        }
        val f = file
        val stamp = loadedStamp
        background({ Ocr.lacksText(f) }) { r ->
            if (f != file || stamp != loadedStamp) return@background
            if (r.getOrDefault(false)) {
                if (textCue.visibility != View.VISIBLE) { textCue.visibility = View.VISIBLE; textCue.fadeIn() }
            } else hideTextCue(remember = false)
        }
    }

    private fun hideTextCue(remember: Boolean) {
        textCue.visibility = View.GONE
        if (remember) getSharedPreferences("ocr", MODE_PRIVATE).edit().putBoolean("no_cue_" + file.name, true).apply()
    }

    private fun reload(force: Boolean) {
        if (!file.exists()) { finish(); return }
        val stamp = file.lastModified() xor file.length()
        if (!force && pdf != null && stamp == loadedStamp) return
        actionBar?.title = file.nameWithoutExtension
        val versionStamp = EditDrafts.stampOf(file)
        background({
            val sec = PdfOps.security(file)
            val pages = if (sec == PdfOps.Security.PASSWORD) null else PdfPages(file)
            Pair(sec, pages)
        }) { r ->
            r.onSuccess { (sec, pages) ->
                pdf?.close()
                pdf = pages
                security = sec
                loadedStamp = stamp
                draftStamp = versionStamp
                banner.visibility = if (sec == PdfOps.Security.RESTRICTED) View.VISIBLE else View.GONE
                if (pages == null) {
                    info("Password needed", "This file needs its password before it can be shown. Open it again from the library to enter it.")
                    finish(); return@onSuccess
                }
                plan = PagePlan(pages.count)
                selected.clear()
                if (firstShow) {
                    // Page changes left unsaved last time come back as they were.
                    val kept = EditDrafts.loadPlan(this, file)
                    if (kept != null && plan.restore(kept)) toast("Your unsaved page changes are back. Save or discard them below.")
                    else EditDrafts.clearPlan(this, file)
                }
                changed()
                checkText()
                if (firstShow) { firstShow = false; grid.riseIn() }
            }.onFailure { info("Couldn't open", it.friendly()); finish() }
        }
    }

    private fun changed() {
        adapter.notifyDataSetChanged()
        saveBar.visibility = if (plan.isUnchanged) View.GONE else View.VISIBLE
        for (v in needsChoice) v.isEnabled = selected.isNotEmpty()
        undoBtn.isEnabled = plan.canUndo
        selInfo.text = when {
            selected.isEmpty() -> "${plan.size} page${if (plan.size == 1) "" else "s"}. Tap to view. Press and hold to choose, or hold and drag to move."
            else -> "${selected.size} chosen. Tap more pages, or use the tools below."
        }
    }

    // ---------- Dragging pages into a new order ----------

    private fun startDrag(v: View, pos: Int) {
        if (dragFrom >= 0) return
        dragFrom = pos
        dragTo = pos
        val shadow = View.DragShadowBuilder(v)
        val started = v.startDragAndDrop(android.content.ClipData.newPlainText("page", ""), shadow, null, 0)
        if (!started) { dragFrom = -1; toggle(pos); return }
        adapter.notifyDataSetChanged()
    }

    private fun onDrag(e: android.view.DragEvent): Boolean {
        if (dragFrom < 0) return false
        when (e.action) {
            android.view.DragEvent.ACTION_DRAG_STARTED -> return true
            android.view.DragEvent.ACTION_DRAG_LOCATION -> {
                dragX = e.x; dragY = e.y
                retarget()
                val edge = dp(72)
                val dir = when { dragY < edge -> -1; dragY > grid.height - edge -> 1; else -> 0 }
                if (dir != edgeScroll) { edgeScroll = dir; if (dir != 0) grid.post(scroller) }
            }
            android.view.DragEvent.ACTION_DRAG_EXITED -> edgeScroll = 0
            android.view.DragEvent.ACTION_DROP -> return true
            android.view.DragEvent.ACTION_DRAG_ENDED -> finishDrag(e.result)
        }
        return true
    }

    /** Keeps scrolling while a dragged page is held near the top or bottom edge. */
    private val scroller = object : Runnable {
        override fun run() {
            if (dragFrom < 0 || edgeScroll == 0) return
            grid.scrollListBy(edgeScroll * dp(10))
            retarget()
            grid.postOnAnimation(this)
        }
    }

    private fun retarget() {
        val at = grid.pointToPosition(dragX.toInt(), dragY.toInt())
        if (at != AdapterView.INVALID_POSITION && at != dragTo) {
            dragTo = at
            adapter.notifyDataSetChanged()
        }
    }

    private fun finishDrag(dropped: Boolean) {
        val from = dragFrom
        val to = dragTo
        dragFrom = -1; dragTo = -1; edgeScroll = 0
        if (from < 0) return
        // Let go outside the pages: nothing moves.
        if (!dropped) { adapter.notifyDataSetChanged(); return }
        if (to == from) { toggle(from); return } // held without moving: choose the page
        plan.move(from, to)
        selected.clear()
        changed()
    }

    // ---------- Selection and page edits ----------

    private fun onPageTap(pos: Int) {
        if (selected.isNotEmpty()) toggle(pos) else openEditor(pos)
    }

    private fun toggle(pos: Int) {
        if (!selected.remove(pos)) selected.add(pos)
        changed()
    }

    private fun selectAll() {
        if (selected.size == plan.size) selected.clear() else { selected.clear(); selected.addAll(0 until plan.size) }
        changed()
    }

    private fun needSelection(): Boolean {
        if (selected.isEmpty()) { toast("Press and hold a page to choose it first."); return false }
        return true
    }

    private fun turnSelected() {
        if (!needSelection()) return
        plan.rotate(selected, 90)
        changed()
    }

    private fun moveSelected(dir: Int) {
        if (!needSelection()) return
        if (selected.size != 1) { toast("Choose one page to move."); return }
        val from = selected.first()
        val to = from + dir
        if (to !in 0 until plan.size) return
        plan.move(from, to)
        selected.clear(); selected.add(to)
        changed()
        grid.smoothScrollToPosition(to)
    }

    private fun deleteSelected() {
        if (!needSelection()) return
        if (selected.size >= plan.size) { toast("A PDF needs at least one page."); return }
        plan.delete(selected.toList())
        selected.clear()
        changed()
    }

    private fun extractSelected() {
        if (!needSelection()) return
        val chosenPositions = selected.toList()
        withSaved {
            // Once saved, the file's pages are in the order shown, so positions are page numbers.
            val chosen = chosenPositions
            ask("Name the new PDF", file.nameWithoutExtension + " (pages)", ok = "Create") { name ->
                busy("Copying pages…", {
                    val out = DocStore.newFile(this, name)
                    PdfOps.extract(file, chosen, out)
                    out
                }) { r -> r.onSuccess { toast("Saved \"${it.nameWithoutExtension}\" in your library.") }.onFailure { info("Couldn't copy pages", it.friendly()) } }
            }
        }
    }

    /** Writes the page plan to the file. */
    private fun savePlan(then: () -> Unit) {
        if (plan.isUnchanged) { then(); return }
        val refs = plan.list.toList()
        saving = true
        busy("Saving…", { PdfOps.applyPlan(file, refs) }) { r ->
            saving = false
            r.onSuccess {
                // The file now has these pages, so nothing on screen is unsaved any more.
                plan = PagePlan(refs.size)
                EditDrafts.clearPlan(this, file); reload(force = true); then()
            }.onFailure { info("Couldn't save", it.friendly()) }
        }
    }

    /** Runs [action] once page changes are saved (asking first). */
    private fun withSaved(requireUnchanged: Boolean = true, action: () -> Unit) {
        if (plan.isUnchanged || !requireUnchanged) { action(); return }
        confirm("Save page changes first?", "Your page changes need saving before this.", "Save") { savePlan(action) }
    }

    private fun openEditor(page: Int) {
        withSaved {
            // Once saved, the file's pages are in the order shown.
            startActivity(Intent(this, PageEditActivity::class.java).putExtra(EXTRA_PATH, file.path).putExtra(PageEditActivity.EXTRA_PAGE, page.coerceAtLeast(0)))
        }
    }

    // ---------- Menu ----------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Add pages").withIcon(this, R.drawable.ic_add)
        menu.add(0, 2, 0, "Split")
        menu.add(0, 3, 0, "Compress")
        menu.add(0, 4, 0, "Save to phone")
        menu.add(0, 5, 0, "Rename")
        menu.add(0, 6, 0, "Reverse page order")
        menu.add(0, 7, 0, "Remove password or limits")
        menu.add(0, 10, 0, "Remove hidden info")
        menu.add(0, 11, 0, "Redact (remove for good)")
        menu.add(0, 8, 0, "Make text searchable")
        menu.add(0, 9, 0, "Help")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> leave()
            1 -> withSaved { addPages() }
            2 -> withSaved { split() }
            3 -> withSaved { MainActivity.compressDialog(this, file) { out -> if (out != null) open(this, out) } }
            4 -> withSaved { startActivityForResult(Imports.exportIntent(file.name), Imports.REQ_EXPORT) }
            5 -> ask("Rename", file.nameWithoutExtension, ok = "Rename") { n ->
                val nf = DocStore.rename(this, file, n)
                if (nf == null) toast("A file with that name already exists.") else { file = nf; intent.putExtra(EXTRA_PATH, nf.path); actionBar?.title = nf.nameWithoutExtension }
            }
            6 -> { plan.reverse(); changed() }
            7 -> removeLimits()
            8 -> withSaved { startOcr() }
            9 -> HelpActivity.open(this)
            10 -> withSaved { hiddenInfo() }
            11 -> withSaved { redact() }
        }
        return true
    }

    @Deprecated("Framework API")
    override fun onBackPressed() = leave()

    private fun leave() {
        if (plan.isUnchanged) { finish(); return }
        android.app.AlertDialog.Builder(this)
            .setTitle("Save page changes?")
            .setPositiveButton("Save") { _, _ -> savePlan { finish() } }
            .setNegativeButton("Discard") { _, _ -> finish() }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun addPages() {
        actionSheet("Add pages", listOf(
            SheetItem(R.drawable.ic_photo_camera, "Scan with camera") {
                startActivity(Intent(this, CameraActivity::class.java).putExtra(ReviewActivity.EXTRA_TARGET, file.path))
            },
            SheetItem(R.drawable.ic_photo_library, "Photos") { pendingAction = 1; startActivityForResult(Imports.pickIntent(imagesOnly = true), Imports.REQ_PICK) },
            SheetItem(R.drawable.ic_picture_as_pdf, "Another PDF") {
                pendingAction = 2
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf"), Imports.REQ_PICK)
            },
        ))
    }

    @Deprecated("Framework API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        if (requestCode == OcrScreen.REQ_LANGUAGE) { data?.data?.let { OcrScreen.onLanguagePicked(this, it, file, security == PdfOps.Security.RESTRICTED) { reload(force = true) } }; return }
        if (requestCode == Imports.REQ_EXPORT) { data?.data?.let { MainActivity.exportTo(this, file, it) }; return }
        if (requestCode != Imports.REQ_PICK) return
        val uris = Imports.urisFrom(data)
        busy("Bringing files in…", { Imports.copyIn(this, uris) }) { r ->
            val inc = r.getOrNull() ?: return@busy
            inc.leftOutNote()?.let { toast(it) }
            if (pendingAction == 1 && inc.images.isNotEmpty()) {
                ReviewActivity.start(this, inc.images, file.path)
            } else if (pendingAction == 2 && inc.pdfs.isNotEmpty()) {
                val other = inc.pdfs[0].first
                busy("Adding pages…", {
                    if (PdfOps.security(other) == PdfOps.Security.PASSWORD) throw IllegalStateException("That PDF has a password. Import it into the library first to unlock it.")
                    PdfOps.appendPdf(file, other)
                }) { r2 -> r2.onSuccess { reload(force = true) }.onFailure { info("Couldn't add pages", it.friendly()) } }
            }
        }
    }

    private fun split() {
        val count = plan.size
        val pick = { which: Int ->
            when (which) {
                0 -> ask("Which pages? ($count in total)", "1-${(count / 2).coerceAtLeast(1)}", numeric = true, ok = "Create") { text ->
                    val idx = PageRanges.parse(text, count)
                    if (idx == null) { toast("Use page numbers from 1 to $count, like 1-3, 5."); return@ask }
                    runSplit(listOf(idx), text.trim())
                }
                1 -> ask("How many pages in each file?", "2", numeric = true, ok = "Split") { text ->
                    val n = text.trim().toIntOrNull()
                    if (n == null || n < 1 || n >= count) { toast("Use a number from 1 to ${count - 1}."); return@ask }
                    runSplit(PageRanges.chunks(count, n), null)
                }
                2 -> if (count < 2) toast("This PDF has only one page.") else runSplit(PageRanges.chunks(count, 1), null)
            }
        }
        actionSheet("Split \"${file.nameWithoutExtension}\"", listOf(
            SheetItem(R.drawable.ic_call_split, "Choose pages (like 1-3, 5)") { pick(0) },
            SheetItem(R.drawable.ic_grid_view, "Every few pages") { pick(1) },
            SheetItem(R.drawable.ic_description, "Every page on its own") { pick(2) },
        ), note = "The original stays as it is.")
    }

    private fun runSplit(groups: List<List<Int>>, label: String?) {
        busy("Splitting…", {
            groups.mapIndexed { i, g ->
                val suffix = label?.let { " (pages $it)" } ?: if (g.size == 1) " (page ${g[0] + 1})" else " (pages ${g.first() + 1}-${g.last() + 1})"
                val out = DocStore.newFile(this, file.nameWithoutExtension + suffix)
                PdfOps.extract(file, g, out)
                out
            }
        }) { r ->
            r.onSuccess { toast("Made ${it.size} new PDF${if (it.size == 1) "" else "s"} in your library. The original is unchanged.") }
                .onFailure { info("Couldn't split", it.friendly()) }
        }
    }

    private fun redact() = redactDialog(file) { out -> if (out != null) open(this, out) }

    private fun startOcr() = OcrScreen.start(this, file, security == PdfOps.Security.RESTRICTED) { reload(force = true) }

    private fun hiddenInfo() = hiddenInfoDialog(file) { out -> if (out != null) open(this, out) }

    private fun removeLimits() {
        if (security == PdfOps.Security.NONE) { info("Nothing to remove", "This PDF has no password and no printing or copying limits."); return }
        confirm("Remove limits?", "This saves the PDF without its printing and copying limits, so any app can print or copy from it.", "Remove") {
            busy("Removing limits…", {
                DocStore.replaceAtomically(file) { tmp -> PdfOps.removeSecurity(file, null, tmp) }
            }) { r -> r.onSuccess { reload(force = true); toast("Limits removed.") }.onFailure { info("Couldn't remove limits", it.friendly()) } }
        }
    }

    // ---------- Grid ----------

    private inner class PageAdapter : BaseAdapter() {
        override fun getCount() = plan.size
        override fun getItem(position: Int) = plan.list[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val ctx = this@DocumentActivity
            val cell = (convertView as? FrameLayout) ?: FrameLayout(ctx).apply {
                layoutParams = AbsListView.LayoutParams(-1, (cellWidth * 1.35f).toInt())
                val img = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    tag = "img"
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                }
                addView(img, FrameLayout.LayoutParams(-1, -1))
                val num = label("", 12f, bold = true, color = Color.WHITE).apply {
                    tag = "num"
                    background = roundRect(0xAA17393A.toInt(), dp(10).toFloat())
                    setPadding(dp(8), dp(2), dp(8), dp(2))
                }
                addView(num, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(8) })
            }
            val ref = plan.list[plan.shownIndex(position, dragFrom, dragTo)]
            val lifted = dragFrom >= 0 && position == dragTo
            cell.alpha = if (lifted) 0.35f else 1f
            val chosen = position in selected && dragFrom < 0
            cell.background = roundRect(Ui.card(ctx), dp(10).toFloat(), if (chosen) Ui.ACCENT else Ui.line(ctx), dp(if (chosen) 3 else 1))
            cell.findViewWithTag<TextView>("num").text = if (chosen) "✓ ${position + 1}" else "${position + 1}"
            val img = cell.findViewWithTag<ImageView>("img")
            val key = "${ref.source}/${ref.rotation}/$loadedStamp/$cellWidth"
            if (img.getTag(R.id.thumb_key) == key && img.drawable != null) return cell
            img.setTag(R.id.thumb_key, key)
            val pages = pdf ?: return cell
            // Pages already drawn show at once, so dragging pages around stays smooth.
            val ready = pages.cached(ref.source, cellWidth, ref.rotation)
            img.setImageBitmap(ready)
            if (ready != null) return cell
            Ui.worker.execute {
                val b = runCatching { pages.render(ref.source, cellWidth, ref.rotation) }.getOrNull()
                Ui.main.post { if (img.getTag(R.id.thumb_key) == key) { img.setImageBitmap(b); img.fadeIn() } }
            }
            return cell
        }
    }

    companion object {
        const val EXTRA_PATH = "path"
        fun open(a: Activity, f: File) {
            a.startActivity(Intent(a, DocumentActivity::class.java).putExtra(EXTRA_PATH, f.path))
        }
    }
}
