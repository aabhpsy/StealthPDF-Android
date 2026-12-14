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
    private var resumed = false

    private lateinit var list: ListView
    private lateinit var empty: View
    private lateinit var mergeBar: LinearLayout
    private lateinit var mergeLabel: TextView
    private lateinit var keepCard: LinearLayout
    private lateinit var keepTitle: TextView
    private lateinit var keepBody: TextView
    private lateinit var keepLater: android.widget.Button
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
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ill_empty)
                floatGently()
            }, LinearLayout.LayoutParams(dp(220), dp(165)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            addFill(label("No documents yet", 20f, bold = true).apply { gravity = Gravity.CENTER }, 8)
            addFill(label("Tap Scan to photograph paper, or Import to bring in PDFs and photos. Everything stays on this phone.", 15f, color = Ui.subtext(context)).apply { gravity = Gravity.CENTER })
            // After reinstalling, documents copied to a phone folder can come straight back.
            addView(pill("Bring back documents from a folder", icon = R.drawable.ic_download) { chooseFolder() },
                LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(20) })
        }
        keepCard = vbox(14) {
            background = roundRect(Ui.card(context), dp(14).toFloat(), Ui.ACCENT, dp(1))
            keepTitle = label("", 16f, bold = true)
            addFill(hbox {
                gravity = Gravity.CENTER_VERTICAL
                addView(ImageView(context).apply { setImageResource(R.drawable.ill_keep) }, LinearLayout.LayoutParams(dp(64), dp(48)).apply { marginEnd = dp(10) })
                addWeighted(keepTitle)
            })
            keepBody = label("", 14f, color = Ui.subtext(context)).apply { setPadding(0, dp(6), 0, dp(10)) }
            addFill(keepBody)
            addFill(hbox {
                gravity = Gravity.END
                keepLater = pill("Not now") { keepLater() }
                addWrap(keepLater, 4)
                addWrap(pill("Choose folder", filled = true, icon = R.drawable.ic_save) { chooseFolder() }, 4)
            })
            visibility = View.GONE
        }
        root.addView(keepCard, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(8), dp(12), 0) })
        frame.addView(list, FrameLayout.LayoutParams(-1, -1))
        frame.addView(empty, FrameLayout.LayoutParams(-1, -1))
        root.addWeighted(frame)

        mergeBar = hbox(10) {
            setBackgroundColor(Ui.card(context))
            mergeLabel = label("Tap files in the order to merge them")
            addWeighted(mergeLabel)
            addWrap(pill("Cancel", icon = R.drawable.ic_close) { endSelect() }, 4)
            addWrap(pill("Merge", filled = true, icon = R.drawable.ic_merge) { mergeSelected() }, 4)
            visibility = View.GONE
        }
        root.addFill(mergeBar)

        val bottom = hbox(12) {
            setBackgroundColor(Ui.card(context))
            addWeighted(pill("Import", icon = R.drawable.ic_upload_file) { startActivityForResult(Imports.pickIntent(), Imports.REQ_PICK) }, 1f, 4)
            addWeighted(pill("Scan", filled = true, icon = R.drawable.ic_document_scanner) { startActivity(Intent(context, CameraActivity::class.java)) }, 1.4f, 4)
        }
        root.addFill(bottom)
        root.smoothChanges()
        setContentView(root)
        fitSystemBars()
        list.riseIn()
        // The short tour, the very first time the app opens.
        if (savedInstanceState == null && intent?.action == Intent.ACTION_MAIN && !WelcomeActivity.done(this))
            startActivity(Intent(this, WelcomeActivity::class.java))
        // After the system restarts the app, the incoming files were already imported.
        if (savedInstanceState == null) handleIncoming(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncoming(intent)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        refresh()
        offerDraft()
        PhoneCopy.syncSoon(this)
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    /**
     * If the app closed before scanned pages were saved, offer to finish them. Asked once per
     * visit to the app; "Later" keeps the pages for another time.
     */
    private fun offerDraft() {
        // Only when opened from the home screen: a share or "Open with" visit runs in another
        // app's task, where a scan screen of ours may still be waiting to come back.
        if (draftAsked || intent?.action != Intent.ACTION_MAIN || !WelcomeActivity.done(this)) return
        draftAsked = true
        showDraft()
    }

    private fun showDraft() {
        background({ ScanDrafts.find(this) }) { r ->
            val all = r.getOrNull().orEmpty()
            val d = all.firstOrNull() ?: return@background
            if (!resumed) { draftAsked = false; return@background }
            val n = d.photos.size
            val where = d.target?.let { " for \"${File(it).nameWithoutExtension}\"" } ?: ""
            val more = all.size - 1
            android.app.AlertDialog.Builder(this)
                .setTitle("Finish your last scan?")
                .setMessage((if (n == 1) "You scanned 1 page$where" else "You scanned $n pages$where") + " but didn't save yet. " +
                    "It's kept safe until you save or discard it." +
                    (if (more > 0) "\n\nYou have $more more unsaved scan${if (more == 1) "" else "s"}." else ""))
                .setPositiveButton("Finish") { _, _ ->
                    if (d.dir.exists()) ReviewActivity.start(this, d.photos.filter { it.exists() }, d.target)
                }
                .setNegativeButton("Discard") { _, _ ->
                    confirm("Discard this scan?", "The ${if (n == 1) "page" else "$n pages"} you scanned will be deleted.", "Discard") {
                        ScanDrafts.discard(this, d.photos)
                        if (more > 0) showDraft()
                    }
                }
                .setNeutralButton("Later", null)
                .show()
        }
    }

    private fun refresh() {
        docs = DocStore.list(this, sort)
        selected.retainAll(docs.toSet())
        adapter.notifyDataSetChanged()
        empty.visibility = if (docs.isEmpty()) View.VISIBLE else View.GONE
        updateMergeLabel()
        updateKeepCard()
        if (docs.isNotEmpty() && WelcomeActivity.done(this)) tipOnce("main", R.drawable.ic_description, "Your documents", listOf(
            R.drawable.ic_touch_app to "Tap a document to open it, arrange its pages, fill it in or sign it.",
            R.drawable.ic_more_vert to "Tap the three dots, or press and hold, to share, rename, compress or delete.",
            R.drawable.ic_merge to "The merge button at the top joins files in the order you tap them.",
            R.drawable.ic_help to "Help, in the top menu, explains every feature and has a search box.",
        ))
    }

    // ---------- Copies on the phone ----------

    /** Asks to keep copies in a phone folder, or says the folder needs choosing again. */
    private fun updateKeepCard() {
        if (!::keepCard.isInitialized) return
        val problem = PhoneCopy.hasProblem(this)
        val offer = !PhoneCopy.isOn(this) && docs.isNotEmpty() && !PhoneCopy.snoozed(this) && WelcomeActivity.done(this)
        keepCard.visibility = if (problem || offer) View.VISIBLE else View.GONE
        if (problem) {
            keepTitle.text = "Your copy folder can't be reached"
            keepBody.text = "It may have been moved or deleted. Choose a folder again to keep copying your documents."
            keepLater.text = "Stop copying"
        } else {
            keepTitle.text = "Keep a copy on your phone"
            keepBody.text = "Documents here are deleted if StealthPDF is uninstalled. Choose a folder, such as Documents, and every document is copied into a StealthPDF folder there and kept up to date."
            keepLater.text = "Not now"
        }
    }

    private fun keepLater() {
        if (PhoneCopy.hasProblem(this)) stopCopying() else { PhoneCopy.snooze(this); updateKeepCard() }
    }

    private fun chooseFolder() {
        runCatching { startActivityForResult(PhoneCopy.pickIntent(), PhoneCopy.REQ_FOLDER) }
            .onFailure { info("No folder picker", "This phone has no screen for choosing a folder, so copies can't be kept for now.") }
    }

    private fun stopCopying() {
        confirm("Stop copying?", "New and changed documents won't be copied to ${PhoneCopy.folderName(this)} any more. Copies already there stay.", "Stop") {
            PhoneCopy.stop(this); updateKeepCard()
        }
    }

    private fun copySheet() {
        if (!PhoneCopy.isOn(this)) { chooseFolder(); return }
        actionSheet("Copies on your phone", listOf(
            SheetItem(R.drawable.ic_save, "Copy now") {
                busy("Copying…", { PhoneCopy.syncNow(this) }) { r ->
                    val problem = r.getOrNull()
                    if (problem == null && r.isSuccess) toast("All documents are copied.") else info("Copying didn't finish", problem ?: "The folder couldn't be written.")
                    updateKeepCard()
                }
            },
            SheetItem(R.drawable.ic_download, "Choose another folder") { chooseFolder() },
            SheetItem(R.drawable.ic_close, "Stop copying", danger = true) { stopCopying() },
        ), note = "Every document is copied to \"${PhoneCopy.folderName(this)}\" and kept up to date, so it stays on the phone even if StealthPDF is removed. Other apps that can see your files can see that folder.")
    }

    private fun folderChosen(uri: Uri) {
        busy("Opening the folder…", { PhoneCopy.adopt(this, uri) }) { r ->
            val found = r.getOrElse { info("Couldn't use that folder", "Android didn't let StealthPDF keep using it. Try a folder in Documents or Downloads."); return@busy }
            val name = PhoneCopy.folderName(this)
            if (found.isEmpty()) {
                toast("Copying your documents to $name.")
                PhoneCopy.syncSoon(this); updateKeepCard()
                return@busy
            }
            AlertDialog.Builder(this)
                .setTitle("Bring these documents in?")
                .setMessage("$name has ${found.size} PDF${if (found.size == 1) "" else "s"} that ${if (found.size == 1) "isn't" else "aren't"} in StealthPDF yet, for example \"${found.first().name.removeSuffix(".pdf")}\".")
                .setPositiveButton("Bring in") { _, _ ->
                    busy("Bringing documents in…", { PhoneCopy.bringIn(this, found) }) { b ->
                        val n = b.getOrDefault(0)
                        toast(if (n == 1) "1 document is back." else "$n documents are back.")
                        refresh(); PhoneCopy.syncSoon(this)
                    }
                }
                .setNegativeButton("Not now") { _, _ -> PhoneCopy.syncSoon(this); updateKeepCard() }
                .setCancelable(false)
                .show()
        }
    }

    // ---------- Menus ----------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 2, 0, "Merge files").withIcon(this, R.drawable.ic_merge)
        menu.add(0, 6, 0, "Help").withIcon(this, R.drawable.ic_help)
        menu.add(0, 1, 1, "Sort")
        menu.add(0, 7, 2, "Copies on your phone")
        menu.add(0, 4, 3, "Show the tour")
        menu.add(0, 5, 4, "Show tips again")
        menu.add(0, 3, 5, "About")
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
            4 -> startActivity(Intent(this, WelcomeActivity::class.java))
            5 -> { Tips.resetAll(this); toast("Tips will show again on each screen."); refresh() }
            6 -> HelpActivity.open(this)
            7 -> copySheet()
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
        actionSheet(f.nameWithoutExtension, listOf(
            SheetItem(R.drawable.ic_picture_as_pdf, "Open") { DocumentActivity.open(this, f) },
            SheetItem(R.drawable.ic_share, "Share") { ShareProvider.share(this, listOf(f)) },
            SheetItem(R.drawable.ic_download, "Save to phone") { pendingExport = f; startActivityForResult(Imports.exportIntent(f.name), Imports.REQ_EXPORT) },
            SheetItem(R.drawable.ic_edit, "Rename") {
                ask("Rename", f.nameWithoutExtension, ok = "Rename") { n ->
                    if (DocStore.rename(this, f, n) == null) toast("A file with that name already exists.")
                    refresh()
                }
            },
            SheetItem(R.drawable.ic_compress, "Make smaller (compress)") { compressDialog(this, f) { refresh() } },
            SheetItem(R.drawable.ic_file_copy, "Duplicate") { busy("Copying…", { val t = DocStore.newFile(this, f.nameWithoutExtension + " copy"); f.copyTo(t); t }) { refresh() } },
            SheetItem(R.drawable.ic_delete, "Delete", danger = true) {
                val also = if (PhoneCopy.isOn(this)) " and its copy in ${PhoneCopy.folderName(this)}" else ""
                confirm("Delete \"${f.nameWithoutExtension}\"?", "This removes it$also from StealthPDF. Copies you shared or saved elsewhere stay.", "Delete") {
                    DocStore.delete(this, f); refresh()
                }
            },
        ))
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
            PhoneCopy.REQ_FOLDER -> data?.data?.let { folderChosen(it) }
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
                addView(android.widget.ImageButton(context).apply {
                    tag = "more"
                    setImageResource(R.drawable.ic_more_vert)
                    imageTintList = android.content.res.ColorStateList.valueOf(Ui.subtext(context))
                    background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33808080), null, null)
                    contentDescription = "More for this document"
                    isFocusable = false // keeps the row itself tappable
                }, LinearLayout.LayoutParams(dp(44), dp(44)))
            }
            val f = docs[position]
            row.setPadding(dp(10), dp(10), dp(10), dp(10))
            (row.findViewWithTag<TextView>("name")).text = f.nameWithoutExtension
            (row.findViewWithTag<TextView>("meta")).text =
                humanSize(f.length()) + "  ·  " + DateUtils.getRelativeTimeSpanString(f.lastModified())
            val check = row.findViewWithTag<CheckBox>("check")
            check.visibility = if (selecting) View.VISIBLE else View.GONE
            check.isChecked = f in selected
            val more = row.findViewWithTag<View>("more")
            more.visibility = if (selecting) View.GONE else View.VISIBLE
            more.setOnClickListener { docMenu(f) }
            val thumb = row.findViewWithTag<ImageView>("thumb")
            val key = f.path + f.lastModified()
            // Rebinding the same file keeps its picture, so refreshes don't flicker.
            if (thumb.getTag(R.id.thumb_key) != key || thumb.drawable == null) {
                thumb.setTag(R.id.thumb_key, key)
                thumb.setImageBitmap(null)
                Ui.worker.execute {
                    val b: Bitmap? = PdfPages.thumbnail(f, cacheDir, dp(54) * 2)
                    Ui.main.post { if (thumb.getTag(R.id.thumb_key) == key) { thumb.setImageBitmap(b); thumb.fadeIn() } }
                }
            }
            return row.also { it.layoutParams = android.widget.AbsListView.LayoutParams(-1, -2) }
        }
    }

    companion object {
        /** Unsaved scans are offered once each time the app starts, not on every return. */
        private var draftAsked = false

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
