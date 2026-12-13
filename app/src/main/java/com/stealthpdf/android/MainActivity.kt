package com.stealthpdf.android

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.stealthpdf.core.CompressLevel
import com.stealthpdf.core.humanSize
import java.io.File

/** The library: every PDF kept in the app, newest first, with scan and import at hand. */
class MainActivity : Activity() {

    private var sort = DocStore.Sort.NEWEST
    private var docs: List<File> = emptyList()
    private val selected = LinkedHashSet<File>() // keeps the order tapped, used for merging
    private var selecting = false
    private var pendingExport: File? = null

    private lateinit var list: ListView
    private lateinit var empty: View
    private lateinit var mergeBar: LinearLayout
    private lateinit var mergeLabel: TextView
    private val adapter = DocAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sort = runCatching { DocStore.Sort.valueOf(getPreferences(MODE_PRIVATE).getString("sort", "NEWEST")!!) }
            .getOrDefault(DocStore.Sort.NEWEST)
        actionBar?.title = "StealthPDF"

        val root = vbox { setBackgroundColor(Ui.surface(context)) }
        val frame = FrameLayout(this)
        list = ListView(this).apply {
            divider = null
            dividerHeight = 0
            clipToPadding = false
            setPadding(dp(12), dp(8), dp(12), dp(8))
            adapter = this@MainActivity.adapter
            onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ -> onDocTap(docs[pos]) }
            onItemLongClickListener = AdapterView.OnItemLongClickListener { _, _, pos, _ -> docMenu(docs[pos]); true }
        }
        empty = vbox(32) {
            gravity = Gravity.CENTER
            addWrap(ImageView(context).apply { setImageResource(R.drawable.ic_logo) ; layoutParams = LinearLayout.LayoutParams(dp(96), dp(96)) })
            addFill(label("No documents yet", 20f, bold = true).apply { gravity = Gravity.CENTER }, 8)
            addFill(label("Scan paper with your camera, or bring in PDFs and photos. Everything stays on this phone.", 15f, color = Ui.subtext(context)).apply { gravity = Gravity.CENTER })
        }
        frame.addView(list, FrameLayout.LayoutParams(-1, -1))
        frame.addView(empty, FrameLayout.LayoutParams(-1, -1))
        root.addWeighted(frame)

        mergeBar = hbox(10) {
            setBackgroundColor(Ui.card(context))
            mergeLabel = label("Tap files in the order to merge them")
            addWeighted(mergeLabel)
            addWrap(pill("Cancel") { endSelect() }, 4)
            addWrap(pill("Merge", filled = true) { mergeSelected() }, 4)
            visibility = View.GONE
        }
        root.addFill(mergeBar)

        val bottom = hbox(12) {
            setBackgroundColor(Ui.card(context))
            addWeighted(pill("Import") { startActivityForResult(Imports.pickIntent(), Imports.REQ_PICK) }, 1f, 4)
            addWeighted(pill("Scan", filled = true) { startActivity(Intent(context, CameraActivity::class.java)) }, 1.4f, 4)
        }
        root.addFill(bottom)
        setContentView(root)
        fitSystemBars()
        // After the system restarts the app, the incoming files were already imported.
        if (savedInstanceState == null) handleIncoming(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncoming(intent)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        docs = DocStore.list(this, sort)
        selected.retainAll(docs.toSet())
        adapter.notifyDataSetChanged()
        empty.visibility = if (docs.isEmpty()) View.VISIBLE else View.GONE
        updateMergeLabel()
    }

    // ---------- Menus ----------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Sort")
        menu.add(0, 2, 0, "Merge files")
        menu.add(0, 3, 0, "About")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> choose("Sort by", DocStore.Sort.values().map { it.label }) {
                sort = DocStore.Sort.values()[it]
                getPreferences(MODE_PRIVATE).edit().putString("sort", sort.name).apply()
                refresh()
            }
            2 -> startSelect()
            3 -> startActivity(Intent(this, AboutActivity::class.java))
        }
        return true
    }

    private fun onDocTap(f: File) {
        if (selecting) {
            if (!selected.remove(f)) selected.add(f)
            adapter.notifyDataSetChanged()
            updateMergeLabel()
        } else {
            DocumentActivity.open(this, f)
        }
    }

    private fun docMenu(f: File) {
        val actions = listOf("Open", "Share", "Save to phone", "Rename", "Compress", "Duplicate", "Delete")
        choose(f.nameWithoutExtension, actions) { which ->
            when (which) {
                0 -> DocumentActivity.open(this, f)
                1 -> ShareProvider.share(this, listOf(f))
                2 -> { pendingExport = f; startActivityForResult(Imports.exportIntent(f.name), Imports.REQ_EXPORT) }
                3 -> ask("Rename", f.nameWithoutExtension, ok = "Rename") { n ->
                    if (DocStore.rename(this, f, n) == null) toast("A file with that name already exists.")
                    refresh()
                }
                4 -> compressDialog(this, f) { refresh() }
                5 -> busy("Copying…", { val t = DocStore.newFile(this, f.nameWithoutExtension + " copy"); f.copyTo(t); t }) { refresh() }
                6 -> confirm("Delete \"${f.nameWithoutExtension}\"?", "This removes it and its previews from StealthPDF. Copies you shared or saved elsewhere stay.", "Delete") {
                    f.delete(); DocStore.forgetCaches(this, f); refresh()
                }
            }
        }
    }

    // ---------- Merge ----------

    private fun startSelect() {
        if (docs.size < 2) { toast("You need at least two files to merge."); return }
        selecting = true
        selected.clear()
        mergeBar.visibility = View.VISIBLE
        adapter.notifyDataSetChanged()
        updateMergeLabel()
    }

    private fun endSelect() {
        selecting = false
        selected.clear()
        mergeBar.visibility = View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun updateMergeLabel() {
        if (!::mergeLabel.isInitialized) return
        mergeLabel.text = if (selected.isEmpty()) "Tap files in the order to merge them" else "${selected.size} chosen, in the order tapped"
    }

    private fun mergeSelected() {
        val files = selected.toList()
        if (files.size < 2) { toast("Choose at least two files."); return }
        ask("Name the merged file", files.first().nameWithoutExtension + " merged", ok = "Merge") { name ->
            busy("Merging…", {
                val locked = files.firstOrNull { PdfOps.security(it) == PdfOps.Security.PASSWORD }
                if (locked != null) throw IllegalStateException("Remove the password from \"${locked.nameWithoutExtension}\" first.")
                val out = DocStore.newFile(this, name)
                try { PdfOps.merge(files, out) } catch (e: Exception) { out.delete(); throw e }
                out
            }) { r ->
                r.onSuccess { endSelect(); refresh(); DocumentActivity.open(this, it) }
                    .onFailure { info("Couldn't merge", it.friendly()) }
            }
        }
    }

    // ---------- Bringing files in ----------

    private fun handleIncoming(i: Intent?) {
        if (i == null) return
        // Reopened from recent apps: the files were already imported the first time.
        if (i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (i.action != Intent.ACTION_VIEW && i.action != Intent.ACTION_SEND && i.action != Intent.ACTION_SEND_MULTIPLE) return
        val uris = Imports.urisFrom(i)
        i.action = null // don't import again on rotation
        if (uris.isNotEmpty()) importUris(uris)
    }

    @Deprecated("Framework API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            Imports.REQ_PICK -> importUris(Imports.urisFrom(data))
            Imports.REQ_EXPORT -> {
                val f = pendingExport ?: return
                val uri = data?.data ?: return
                exportTo(this, f, uri)
            }
        }
    }

    private fun importUris(uris: List<Uri>) {
        busy("Bringing files in…", { Imports.copyIn(this, uris) }) { r ->
            val inc = r.getOrElse { info("Couldn't import", it.friendly()); return@busy }
            inc.leftOutNote()?.let { toast(it) }
            val imported = ArrayList<File>()
            importPdfs(inc.pdfs.toMutableList(), imported) {
                refresh()
                if (inc.images.isNotEmpty()) ReviewActivity.start(this, inc.images, null)
                else if (imported.size == 1) DocumentActivity.open(this, imported[0])
            }
        }
    }

    /** Adds PDFs one by one, asking for a password where a file needs one. */
    private fun importPdfs(queue: MutableList<Pair<File, String>>, imported: MutableList<File>, done: () -> Unit) {
        if (queue.isEmpty()) { done(); return }
        val (tmp, name) = queue.removeAt(0)
        val next = { importPdfs(queue, imported, done) }
        background({ PdfOps.security(tmp) }) { r ->
            when (r.getOrNull()) {
                null -> { toast("\"$name\" couldn't be read as a PDF."); next() }
                PdfOps.Security.PASSWORD -> askPasswordAndUnlock(tmp, name, imported, next)
                else -> {
                    val target = DocStore.newFile(this, name)
                    if (!tmp.renameTo(target)) tmp.copyTo(target)
                    imported.add(target)
                    next()
                }
            }
        }
    }

    private fun askPasswordAndUnlock(tmp: File, name: String, imported: MutableList<File>, next: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("\"${DocStore.cleanName(name)}\" has a password")
            .setMessage("Enter it to keep an unlocked copy here. The original file on your phone isn't changed.")
            .setPositiveButton("Enter password") { _, _ ->
                ask("Password", password = true, ok = "Unlock") { pw ->
                    busy("Unlocking…", {
                        if (!PdfOps.passwordWorks(tmp, pw)) null
                        else DocStore.newFile(this, name).also { PdfOps.removeSecurity(tmp, pw, it) }
                    }) { r ->
                        val out = r.getOrNull()
                        if (out != null) { imported.add(out); next() }
                        else { toast("That password didn't work."); askPasswordAndUnlock(tmp, name, imported, next) }
                    }
                }
            }
            .setNegativeButton("Skip") { _, _ -> next() }
            .setCancelable(false)
            .show()
    }

    // ---------- List rows ----------

    private inner class DocAdapter : BaseAdapter() {
        override fun getCount() = docs.size
        override fun getItem(position: Int) = docs[position]
        override fun getItemId(position: Int) = docs[position].hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val ctx = this@MainActivity
            val row = (convertView as? LinearLayout) ?: ctx.hbox(10) {
                background = roundRect(Ui.card(context), dp(14).toFloat())
                layoutParams = android.widget.AbsListView.LayoutParams(-1, -2)
                val thumb = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = roundRect(Ui.line(context), dp(6).toFloat())
                    tag = "thumb"
                }
                addView(thumb, LinearLayout.LayoutParams(dp(54), dp(72)).apply { marginEnd = dp(12) })
                val texts = vbox {
                    addFill(label("", 16f, bold = true).apply { tag = "name"; maxLines = 2 })
                    addFill(label("", 13f, color = Ui.subtext(context)).apply { tag = "meta" })
                }
                addWeighted(texts)
                addWrap(CheckBox(context).apply { tag = "check"; isClickable = false; isFocusable = false })
            }
            val f = docs[position]
            row.setPadding(dp(10), dp(10), dp(10), dp(10))
            (row.findViewWithTag<TextView>("name")).text = f.nameWithoutExtension
            (row.findViewWithTag<TextView>("meta")).text =
                humanSize(f.length()) + "  ·  " + DateUtils.getRelativeTimeSpanString(f.lastModified())
            val check = row.findViewWithTag<CheckBox>("check")
            check.visibility = if (selecting) View.VISIBLE else View.GONE
            check.isChecked = f in selected
            val thumb = row.findViewWithTag<ImageView>("thumb")
            val key = f.path + f.lastModified()
            thumb.setTag(R.id.thumb_key, key)
            thumb.setImageBitmap(null)
            Ui.worker.execute {
                val b: Bitmap? = PdfPages.thumbnail(f, cacheDir, dp(54) * 2)
                Ui.main.post { if (thumb.getTag(R.id.thumb_key) == key) thumb.setImageBitmap(b) }
            }
            return row.also { it.layoutParams = android.widget.AbsListView.LayoutParams(-1, -2) }
        }
    }

    companion object {
        /** Copies a PDF to a place the user picked with the system "Save" screen. */
        fun exportTo(a: Activity, f: File, uri: Uri) {
            a.busy("Saving…", {
                a.contentResolver.openOutputStream(uri, "wt")?.use { o -> f.inputStream().use { it.copyTo(o) } }
                    ?: throw IllegalStateException("The location couldn't be written")
            }) { r ->
                r.onSuccess { a.toast("Saved.") }.onFailure { a.info("Couldn't save", it.friendly()) }
            }
        }

        fun compressDialog(a: Activity, f: File, done: (File?) -> Unit) {
            a.choose("Compress \"${f.nameWithoutExtension}\"", CompressLevel.values().map { it.label }) { which ->
                val level = CompressLevel.values()[which]
                a.busy("Compressing…", {
                    val out = DocStore.newFile(a, f.nameWithoutExtension + " (small)")
                    val res = PdfOps.compress(f, out, level)
                    Pair(res, out)
                }) { r ->
                    r.onSuccess { (res, out) ->
                        if (res.kept) {
                            a.info("Smaller copy saved", "${humanSize(res.before)} → ${humanSize(res.after)}\n\nSaved as \"${out.nameWithoutExtension}\". The original is unchanged.")
                            done(out)
                        } else {
                            a.info("Already compact", "This file couldn't be made meaningfully smaller at that level, so nothing new was saved." +
                                if (level != CompressLevel.STRONG) " You can try Strong for a smaller file." else "")
                            done(null)
                        }
                    }.onFailure { a.info("Couldn't compress", it.friendly()) }
                }
            }
        }
    }
}
