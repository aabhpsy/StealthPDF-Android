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
    private val selected = sortedSetOf<Int>()
    private var security = PdfOps.Security.NONE

    private lateinit var grid: GridView
    private lateinit var saveBar: LinearLayout
    private lateinit var banner: LinearLayout
    private lateinit var selInfo: TextView
    private val adapter = PageAdapter()
    private var cellWidth = 0
    private var pendingAction = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
            addWrap(pill("Remove limits") { removeLimits() })
            visibility = View.GONE
        }
        root.addFill(banner)

        pendingAction = savedInstanceState?.getInt("pendingAction") ?: 0
        grid = GridView(this).apply {
            horizontalSpacing = dp(16)
            verticalSpacing = dp(16)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            setPadding(dp(16), dp(16), dp(16), dp(16))
            clipToPadding = false
            adapter = this@DocumentActivity.adapter
            onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ -> onPageTap(pos) }
            onItemLongClickListener = AdapterView.OnItemLongClickListener { _, _, pos, _ -> toggle(pos); true }
        }
        root.addWeighted(grid)
        fitGrid()

        selInfo = label("Tap a page to view it. Press and hold to choose pages.", 13f, color = Ui.subtext(this)).apply {
            gravity = Gravity.CENTER; setPadding(dp(12), dp(6), dp(12), dp(2))
        }
        root.addFill(selInfo)

        val tools = hbox(8) {
            addWrap(pill("Turn") { turnSelected() }, 3)
            addWrap(pill("Earlier") { moveSelected(-1) }, 3)
            addWrap(pill("Later") { moveSelected(1) }, 3)
            addWrap(pill("Delete") { deleteSelected() }, 3)
            addWrap(pill("Copy to new PDF") { extractSelected() }, 3)
            addWrap(pill("Select all") { selectAll() }, 3)
            addWrap(pill("Undo") { plan.undo(); selected.clear(); changed() }, 3)
        }
        root.addFill(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; setBackgroundColor(Ui.card(context)); addView(tools) })

        saveBar = hbox(10) {
            setBackgroundColor(Ui.card(context))
            addWeighted(label("Unsaved page changes", 14f))
            addWrap(pill("Discard") { reload(force = true) }, 4)
            addWrap(pill("Save", filled = true) { savePlan {} }, 4)
            visibility = View.GONE
        }
        root.addFill(saveBar)

        val bottom = hbox(10) {
            setBackgroundColor(Ui.card(context))
            addWeighted(pill("Fill & sign") { openEditor(selected.firstOrNull() ?: 0) }, 1f, 4)
            addWeighted(pill("Share", filled = true) { withSaved { ShareProvider.share(this@DocumentActivity, listOf(file)) } }, 1f, 4)
        }
        root.addFill(bottom)
        setContentView(root)
        fitSystemBars()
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

    override fun onDestroy() {
        pdf?.close()
        super.onDestroy()
    }

    private fun reload(force: Boolean) {
        if (!file.exists()) { finish(); return }
        val stamp = file.lastModified() xor file.length()
        if (!force && pdf != null && stamp == loadedStamp) return
        actionBar?.title = file.nameWithoutExtension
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
                banner.visibility = if (sec == PdfOps.Security.RESTRICTED) View.VISIBLE else View.GONE
                if (pages == null) {
                    info("Password needed", "This file needs its password before it can be shown. Open it again from the library to enter it.")
                    finish(); return@onSuccess
                }
                plan = PagePlan(pages.count)
                selected.clear()
                changed()
            }.onFailure { info("Couldn't open", it.friendly()); finish() }
        }
    }

    private fun changed() {
        adapter.notifyDataSetChanged()
        saveBar.visibility = if (plan.isUnchanged) View.GONE else View.VISIBLE
        selInfo.text = when {
            selected.isEmpty() -> "${plan.size} page${if (plan.size == 1) "" else "s"}. Tap to view, press and hold to choose."
            else -> "${selected.size} chosen. Tap more pages, or use the buttons below."
        }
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
        busy("Saving…", { PdfOps.applyPlan(file, refs) }) { r ->
            r.onSuccess { reload(force = true); then() }.onFailure { info("Couldn't save", it.friendly()) }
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
        menu.add(0, 1, 0, "Add pages")
        menu.add(0, 2, 0, "Split")
        menu.add(0, 3, 0, "Compress")
        menu.add(0, 4, 0, "Save to phone")
        menu.add(0, 5, 0, "Rename")
        menu.add(0, 6, 0, "Reverse page order")
        menu.add(0, 7, 0, "Remove password or limits")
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
        choose("Add pages", listOf("Scan with camera", "Photos", "Another PDF")) { which ->
            when (which) {
                0 -> startActivity(Intent(this, CameraActivity::class.java).putExtra(ReviewActivity.EXTRA_TARGET, file.path))
                1 -> { pendingAction = 1; startActivityForResult(Imports.pickIntent(imagesOnly = true), Imports.REQ_PICK) }
                2 -> {
                    pendingAction = 2
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf"), Imports.REQ_PICK)
                }
            }
        }
    }

    @Deprecated("Framework API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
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
        choose("Split \"${file.nameWithoutExtension}\"", listOf("Choose pages (like 1-3, 5)", "Every few pages", "Every page on its own")) { which ->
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
            val ref = plan.list[position]
            val chosen = position in selected
            cell.background = roundRect(Ui.card(ctx), dp(10).toFloat(), if (chosen) Ui.ACCENT else Ui.line(ctx), dp(if (chosen) 3 else 1))
            cell.findViewWithTag<TextView>("num").text = if (chosen) "✓ ${position + 1}" else "${position + 1}"
            val img = cell.findViewWithTag<ImageView>("img")
            val key = "${ref.source}/${ref.rotation}/$loadedStamp"
            img.setTag(R.id.thumb_key, key)
            img.setImageBitmap(null)
            val pages = pdf ?: return cell
            Ui.worker.execute {
                val b = runCatching { pages.render(ref.source, cellWidth, ref.rotation) }.getOrNull()
                Ui.main.post { if (img.getTag(R.id.thumb_key) == key) img.setImageBitmap(b) }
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
