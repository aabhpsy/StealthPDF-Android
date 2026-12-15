package com.stealthpdf.android

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.stealthpdf.core.Quad
import com.stealthpdf.core.ScanFilter
import java.io.File

/**
 * Review of freshly scanned pages: fix the corners, pick a look (color, gray, black and
 * white), turn pages, drop bad shots, then save everything as one PDF.
 */
class ReviewActivity : Activity() {

    private class PageState(val photo: File) {
        var quad: Quad? = null
        var rotation = 0
        var filter = ScanFilter.AUTO
    }

    private val pages = ArrayList<PageState>()
    /** Every photo this screen was given, removed pages included, so all of them are tidied up. */
    private val originals = ArrayList<File>()
    private val heldDirs = HashSet<File>()
    private var index = 0
    private var target: File? = null
    private var preview: Bitmap? = null
    private var showResult = false
    private var lastFilter = ScanFilter.AUTO
    private var loadToken = 0
    /** True while a page is loading, so corner moves on the previous page aren't saved to it. */
    private var loadingPage = false

    private lateinit var crop: CropView
    private lateinit var result: ImageView
    private lateinit var spinner: ProgressBar
    private lateinit var modeBtn: Button
    private lateinit var counter: TextView
    private val filterButtons = HashMap<ScanFilter, Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        routeBack()
        val paths = intent.getStringArrayExtra(EXTRA_IMAGES) ?: emptyArray()
        target = intent.getStringExtra(EXTRA_TARGET)?.let { File(it) }?.takeIf { it.exists() }
        for (p in paths) File(p).takeIf { it.exists() }?.let { pages.add(PageState(it)) }
        if (pages.isEmpty()) { finish(); return }
        originals.addAll(pages.map { it.photo })
        savedInstanceState?.let { restore(it) }
        if (pages.isEmpty()) { finish(); return }
        // While this screen is open its scan folders aren't offered as unsaved drafts.
        for (o in originals) o.parentFile?.takeIf { it.name.startsWith(ScanDrafts.PREFIX) }?.let { heldDirs.add(it) }
        heldDirs.forEach { ScanDrafts.hold(it) }

        actionBar?.setDisplayHomeAsUpEnabled(true)
        val root = vbox { setBackgroundColor(0xFF111416.toInt()) }

        // Swipe sideways on the page to move between pages, in both views.
        lateinit var swipe: PageSwipe
        val stage = object : FrameLayout(this) {
            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(e: MotionEvent): Boolean =
                swipe.onTouch(e, pages.size > 1) || e.actionMasked == MotionEvent.ACTION_DOWN
        }
        swipe = PageSwipe(stage, canGo = { d -> index + d in pages.indices }, turn = { d -> go(index + d) })
        crop = CropView(this).apply { onChanged = { q -> if (!loadingPage) pages[index].quad = q } }
        result = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(dp(16), dp(16), dp(16), dp(16)); visibility = View.GONE }
        spinner = ProgressBar(this).apply { visibility = View.GONE }
        stage.addView(crop, FrameLayout.LayoutParams(-1, -1))
        stage.addView(result, FrameLayout.LayoutParams(-1, -1))
        stage.addView(spinner, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        root.addWeighted(stage)

        // Filters.
        val filters = hbox(6) {
            for (f in ScanFilter.values()) {
                val b = darkPill(f.label, if (f == ScanFilter.AUTO) R.drawable.ic_auto_fix_high else 0) { setFilter(f) }
                filterButtons[f] = b
                addWrap(b, 3)
            }
        }
        root.addFill(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(filters) })

        // Page tools.
        val tools = hbox(6) {
            addWeighted(darkPill("", R.drawable.ic_chevron_left) { go(index - 1) }.apply { contentDescription = "Previous page" }, 0.6f, 3)
            modeBtn = darkPill("Done", R.drawable.ic_check) { toggleMode() }
            addWeighted(modeBtn, 1.4f, 3)
            addWeighted(darkPill("Turn", R.drawable.ic_rotate_right) { turn() }, 1f, 3)
            addWeighted(darkPill("", R.drawable.ic_chevron_right) { go(index + 1) }.apply { contentDescription = "Next page" }, 0.6f, 3)
        }
        root.addFill(tools)

        val bottom = hbox(10) {
            counter = label("", 14f, color = Color.WHITE)
            addWeighted(counter)
            addWrap(pill(if (target != null) "Add to PDF" else "Save PDF", filled = true,
                icon = if (target != null) R.drawable.ic_add else R.drawable.ic_picture_as_pdf) { save() })
        }
        root.addFill(bottom)
        setContentView(root)
        fitSystemBars()
        go(index)
        if (Tips.seen(this, "review")) {
            // People who already know this screen hear about the new Done button and swiping once.
            tipOnce("review_done_swipe", R.drawable.ic_check, "Two small changes", listOf(
                R.drawable.ic_check to "Tap Done when the corners are right to see the cleaned page.",
                R.drawable.ic_swipe to "Swipe left or right on the page to move between pages.",
            ))
        } else Tips.mark(this, "review_done_swipe")
        tipOnce("review", R.drawable.ic_auto_fix_high, "Check your pages", listOf(
            R.drawable.ic_crop_free to "Drag the round corners if the page edges are off.",
            R.drawable.ic_auto_fix_high to "Auto picks color, gray or black and white for each page. Tap another look to change it.",
            R.drawable.ic_check to "Tap Done when the corners are right to see the cleaned page. Edit corners takes you back.",
            R.drawable.ic_swipe to "Swipe left or right on the page to move between pages.",
        ))
    }

    private fun darkPill(text: String, icon: Int = 0, onClick: (View) -> Unit) = PillButton(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 14f
        setSingleLine()
        setTextColor(Color.WHITE)
        pressMotion()
        background = roundRect(0xFF2A3033.toInt(), dp(20).toFloat())
        minHeight = dp(40); minimumHeight = dp(40)
        basePad = dp(12)
        setPadding(basePad, 0, basePad, 0)
        if (icon != 0) {
            val d = context.getDrawable(icon)!!.mutate()
            d.setBounds(0, 0, dp(20), dp(20))
            setCompoundDrawablesRelative(d, null, null, null)
            compoundDrawablePadding = if (text.isEmpty()) 0 else dp(6)
            compoundDrawableTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        }
        setOnClickListener(onClick)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("index", index)
        outState.putBoolean("result", showResult)
        pages.forEachIndexed { i, p ->
            outState.putInt("rot$i", p.rotation)
            outState.putString("filter$i", p.filter.name)
            p.quad?.let { q -> outState.putDoubleArray("quad$i", q.corners.flatMap { listOf(it.x, it.y) }.toDoubleArray()) }
        }
        outState.putStringArray("photos", pages.map { it.photo.path }.toTypedArray())
        outState.putStringArray("originals", originals.map { it.path }.toTypedArray())
    }

    private fun restore(b: Bundle) {
        val photos = b.getStringArray("photos")
        if (photos != null) { pages.clear(); photos.forEach { pages.add(PageState(File(it))) } }
        b.getStringArray("originals")?.let { o -> originals.clear(); originals.addAll(o.map { File(it) }) }
        index = b.getInt("index")
        showResult = b.getBoolean("result")
        pages.forEachIndexed { i, p ->
            p.rotation = b.getInt("rot$i")
            p.filter = runCatching { ScanFilter.valueOf(b.getString("filter$i")!!) }.getOrDefault(ScanFilter.AUTO)
            b.getDoubleArray("quad$i")?.let { a ->
                p.quad = Quad(
                    com.stealthpdf.core.Pt(a[0], a[1]), com.stealthpdf.core.Pt(a[2], a[3]),
                    com.stealthpdf.core.Pt(a[4], a[5]), com.stealthpdf.core.Pt(a[6], a[7])
                )
            }
        }
        // Photos discarded while the app was closed can't be shown or saved, so drop them.
        val shown = pages.getOrNull(index)
        pages.retainAll { it.photo.exists() }
        index = pages.indexOf(shown).coerceAtLeast(0).coerceAtMost((pages.size - 1).coerceAtLeast(0))
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 3, 0, "Remove this page").withIcon(this, R.drawable.ic_delete)
        menu.add(0, 1, 1, "Use whole photo")
        menu.add(0, 2, 2, "Find edges again")
        menu.add(0, 4, 0, "Same look for all pages")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> confirmLeave()
            1 -> { val q = Quad.fullImage(1, 1, 0.0); pages[index].quad = q; crop.quad = q; refreshResult() }
            2 -> { pages[index].quad = null; go(index) }
            3 -> removePage()
            4 -> { val f = pages[index].filter; pages.forEach { it.filter = f }; toast("All pages now use ${f.label}.") }
        }
        return true
    }

    @Deprecated("Framework API")
    override fun onBackPressed() = confirmLeave()

    /** Leaving asks to save first; discarding is a separate, clearly named choice. */
    private fun confirmLeave() {
        val n = pages.size
        val t = target
        android.app.AlertDialog.Builder(this)
            .setTitle(when {
                t != null -> if (n == 1) "Add this page to \"${t.nameWithoutExtension}\"?" else "Add these $n pages to \"${t.nameWithoutExtension}\"?"
                n == 1 -> "Save this page as a PDF?"
                else -> "Save these $n pages as one PDF?"
            })
            .setMessage("If you discard them, the pages you scanned are deleted.")
            .setPositiveButton(if (t != null) "Add" else "Save") { _, _ -> save() }
            .setNegativeButton("Discard") { _, _ -> ScanDrafts.discard(this, originals); finish() }
            .setNeutralButton("Keep checking", null)
            .show()
    }

    private fun removePage() {
        if (pages.size == 1) {
            confirm("Remove the only page?", "This discards the scan.", "Discard") { ScanDrafts.discard(this, originals); finish() }
            return
        }
        pages.removeAt(index)
        go(index.coerceAtMost(pages.size - 1))
    }

    private fun go(i: Int) {
        if (i !in pages.indices) return
        index = i
        val token = ++loadToken
        val p = pages[i]
        counter.text = if (pages.size > 1) "Page ${i + 1} of ${pages.size} · one PDF" else "1 page"
        actionBar?.title = if (pages.size > 1) "Check pages" else "Check page"
        highlightFilter(p.filter)
        spinner.visibility = View.VISIBLE
        // Don't show the previous page under the new page's number while it loads.
        loadingPage = true
        crop.bitmap = null; crop.quad = null
        result.setImageDrawable(null)
        background({
            val bmp = ScanProcessor.decodeUpright(p.photo, ScanProcessor.PREVIEW_MAX)
            val q = p.quad ?: ScanProcessor.detect(bmp)
            Pair(bmp, q)
        }) { r ->
            if (token != loadToken) { r.getOrNull()?.first?.recycle(); return@background }
            spinner.visibility = View.GONE
            loadingPage = false
            r.onSuccess { (bmp, q) ->
                val old = preview
                preview = bmp
                p.quad = q
                crop.bitmap = bmp
                crop.quad = q
                // The old preview isn't recycled here: a result render may still be reading it.
                applyMode()
            }.onFailure {
                // Don't render the previous page's picture under this page's number.
                preview = null
                info("Couldn't open this picture", it.friendly())
            }
        }
    }

    private fun setFilter(f: ScanFilter) {
        pages[index].filter = f
        lastFilter = f
        // New pages pick up the last look chosen, like a scanner app.
        for (j in index + 1 until pages.size) if (pages[j].quad == null) pages[j].filter = f
        highlightFilter(f)
        if (!showResult) { showResult = true }
        applyMode()
    }

    private fun highlightFilter(f: ScanFilter) {
        for ((k, b) in filterButtons) {
            b.background = roundRect(if (k == f) Ui.ACCENT else 0xFF2A3033.toInt(), dp(20).toFloat())
        }
    }

    private fun toggleMode() { showResult = !showResult; applyMode() }

    private fun turn() {
        pages[index].rotation = (pages[index].rotation + 90) % 360
        showResult = true
        applyMode()
    }

    private fun applyMode() {
        // While the corners are being moved, the button finishes the crop and shows the page.
        modeBtn.text = if (showResult) "Edit corners" else "Done"
        modeBtn.contentDescription = if (showResult) "Edit corners" else "Done, show the cropped page"
        modeBtn.background = roundRect(if (showResult) 0xFF2A3033.toInt() else Ui.ACCENT, dp(20).toFloat())
        modeBtn.setCompoundDrawablesRelative(getDrawable(if (showResult) R.drawable.ic_crop_free else R.drawable.ic_check)!!.mutate().apply { setBounds(0, 0, dp(20), dp(20)) }, null, null, null)
        crop.visibility = if (showResult) View.GONE else View.VISIBLE
        result.visibility = if (showResult) View.VISIBLE else View.GONE
        if (showResult) refreshResult()
    }

    private fun refreshResult() {
        if (!showResult || loadingPage) return
        val src = preview ?: return
        val p = pages[index]
        val q = p.quad ?: return
        val token = ++loadToken
        spinner.visibility = View.VISIBLE
        background({ ScanProcessor.render(src, q, p.rotation, p.filter, 1400) }) { r ->
            if (token != loadToken) { r.getOrNull()?.recycle(); return@background }
            spinner.visibility = View.GONE
            r.onSuccess { bmp ->
                val old = result.tag as? Bitmap
                result.setImageBitmap(bmp)
                result.tag = bmp
                old?.recycle()
            }.onFailure { toast(it.friendly()) }
        }
    }

    private fun save() {
        val t = target
        if (t != null) { writePdf(null) ; return }
        val n = pages.size
        ask(if (n == 1) "Save your page as a PDF" else "Save all $n pages as one PDF", DocStore.scanName(), hint = "Name", ok = "Save") { name -> writePdf(name) }
    }

    private fun writePdf(name: String?) {
        val snapshot = pages.map { Triple(it.photo, it.rotation, it.filter) to it.quad }
        val dir = File(DocStore.tmpDir(this), "final_" + System.currentTimeMillis()).apply { mkdirs() }
        busy("Making your PDF…", {
            val finished = snapshot.mapIndexed { i, (info, q) ->
                val quad = q ?: run {
                    val b = ScanProcessor.decodeUpright(info.first, ScanProcessor.PREVIEW_MAX)
                    try { ScanProcessor.detect(b) } finally { b.recycle() }
                }
                ScanProcessor.finishPage(info.first, quad, info.second, info.third, dir, i)
            }
            val out = target?.also { PdfOps.appendImages(it, finished) }
                ?: DocStore.newFile(this, name ?: DocStore.scanName()).also { PdfOps.imagesToPdf(finished, it) }
            dir.deleteRecursively()
            out
        }) { r ->
            r.onSuccess { out ->
                // The photos are no longer needed once the PDF exists, removed pages included.
                ScanDrafts.discard(this, originals)
                if (target == null) DocumentActivity.open(this, out)
                finish()
            }.onFailure {
                dir.deleteRecursively()
                info("Couldn't make the PDF", it.friendly())
            }
        }
    }

    override fun onDestroy() {
        heldDirs.forEach { ScanDrafts.release(it) }
        if (::result.isInitialized) (result.tag as? Bitmap)?.recycle()
        if (::crop.isInitialized) crop.bitmap = null
        preview = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_IMAGES = "images"
        const val EXTRA_TARGET = "target"

        fun start(a: Activity, images: List<File>, target: String?) {
            a.startActivity(
                Intent(a, ReviewActivity::class.java)
                    .putExtra(EXTRA_IMAGES, images.map { it.path }.toTypedArray())
                    .putExtra(EXTRA_TARGET, target)
            )
        }
    }
}
