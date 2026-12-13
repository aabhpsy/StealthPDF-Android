package com.stealthpdf.android

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/** The steps around "Make text searchable": choosing languages, reading, and the result. */
object OcrScreen {

    const val REQ_LANGUAGE = 4103

    private const val DOWNLOAD_PAGE = "https://github.com/tesseract-ocr/tessdata_fast"
    private const val MAX_COPY_CHARS = 100_000

    /** Opens the language choice, then reads the PDF. [onSaved] runs after the file changed. */
    fun start(act: Activity, file: File, restricted: Boolean, preselect: String? = null, onSaved: () -> Unit) {
        if (!Ocr.isSupported) {
            act.info("Not on this device", "The text reader is built for ARM phones and tablets, and this device isn't one.")
            return
        }
        if (Ocr.isRunning) {
            act.info("Still reading", "Text is still being read from a PDF. Wait for it to finish, then try again.")
            return
        }
        act.busy("Getting the text reader ready…", { Ocr.prepare(act.applicationContext) }) { r ->
            r.onSuccess { chooseLanguages(act, file, restricted, preselect, onSaved) }
                .onFailure { act.info("Couldn't start the text reader", it.friendly()) }
        }
    }

    private fun chooseLanguages(act: Activity, file: File, restricted: Boolean, preselect: String?, onSaved: () -> Unit) {
        val installed = Ocr.installed(act)
        val ticked = LinkedHashSet(Ocr.chosen(act))
        if (preselect != null && preselect in installed) ticked.add(preselect)
        var dialog: AlertDialog? = null

        val list = act.vbox(0)
        val content = act.vbox(20) {
            addFill(act.label("Finds the words on scanned pages and puts them under the page as hidden text. " +
                "The pages look the same, but you can search, select and copy the words in any PDF app.", 14f, color = Ui.subtext(context)))
            addFill(act.label("Languages on these pages", 15f, bold = true).apply { setPadding(0, act.dp(16), 0, act.dp(4)) })
            addFill(list)
            addFill(act.label("Choose only the languages you need. Each extra one makes reading slower.", 13f, color = Ui.subtext(context)).apply { setPadding(0, act.dp(6), 0, 0) })
            addView(act.pill("Add a language", icon = R.drawable.ic_add) {
                dialog?.dismiss()
                explainAdding(act)
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = act.dp(12) })
        }
        for (code in installed) {
            val row = act.hbox {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = act.dp(48)
                val box = CheckBox(context).apply {
                    text = Ocr.displayName(code) + if (Ocr.isBuiltIn(code)) "  ·  built in" else ""
                    textSize = 16f
                    setTextColor(Ui.text(context))
                    isChecked = code in ticked
                    setOnCheckedChangeListener { _, on -> if (on) ticked.add(code) else ticked.remove(code) }
                }
                addWeighted(box)
                if (!Ocr.isBuiltIn(code)) {
                    addWrap(TextView(context).apply {
                        text = "Remove"
                        textSize = 14f
                        setTextColor(0xFFD14343.toInt())
                        setPadding(act.dp(12), act.dp(10), act.dp(4), act.dp(10))
                        setOnClickListener {
                            act.confirm("Remove ${Ocr.displayName(code)}?", "You can add it again later from its file.", "Remove") {
                                Ocr.remove(act, code)
                                dialog?.dismiss()
                                chooseLanguages(act, file, restricted, null, onSaved)
                            }
                        }
                    })
                }
            }
            list.addFill(row)
        }

        val d = AlertDialog.Builder(act)
            .setTitle("Make text searchable")
            .setView(ScrollView(act).apply { addView(content) })
            .setPositiveButton("Read text", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog = d
        d.show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val langs = installed.filter { it in ticked }
            if (langs.isEmpty()) { act.toast("Choose at least one language."); return@setOnClickListener }
            Ocr.setChosen(act, langs)
            d.dismiss()
            run(act, file, langs, restricted, onSaved)
        }
    }

    private fun explainAdding(act: Activity) {
        AlertDialog.Builder(act)
            .setTitle("Add a language")
            .setMessage("Pick a Tesseract language file from your phone. These files end in .traineddata, " +
                "like hin.traineddata for Hindi or ben.traineddata for Bengali.\n\n" +
                "You can download them free from the Tesseract project's tessdata_fast collection, " +
                "which has the small, quick ones. StealthPDF itself never goes online.")
            .setPositiveButton("Pick file") { _, _ ->
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                act.startActivityForResult(pick, REQ_LANGUAGE)
            }
            .setNeutralButton("Open download page") { _, _ ->
                try {
                    act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_PAGE)))
                } catch (e: ActivityNotFoundException) {
                    act.info("No browser found", "Open $DOWNLOAD_PAGE on any device to get language files.")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Called with the file the user picked after "Add a language". */
    fun onLanguagePicked(act: Activity, uri: Uri, file: File, restricted: Boolean, onSaved: () -> Unit) {
        if (!Ocr.isSupported || Ocr.isRunning) { start(act, file, restricted, null, onSaved); return }
        act.busy("Checking the language file…", { Ocr.importLanguage(act.applicationContext, uri) }) { r ->
            r.onSuccess { code ->
                act.toast("${Ocr.displayName(code)} added.")
                chooseLanguages(act, file, restricted, code, onSaved)
            }.onFailure { act.info("Couldn't add that language", it.friendly()) }
        }
    }

    private fun run(act: Activity, file: File, langs: List<String>, restricted: Boolean, onSaved: () -> Unit) {
        val cancel = Ocr.Cancel()
        val status = act.label("Getting ready…", 15f)
        val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        val box = act.vbox(20) {
            addFill(status)
            addFill(bar, 12)
            addFill(act.label("This takes a few seconds for each page.", 13f, color = Ui.subtext(context)), 4)
        }
        val dlg = AlertDialog.Builder(act).setTitle("Reading text").setView(box)
            .setCancelable(false).setNegativeButton("Stop", null).create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { b ->
            cancel.request()
            status.text = "Stopping…"
            b.isEnabled = false
        }
        act.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val ctx = act.applicationContext
        Thread {
            var lastPost = 0L
            val r = runCatching {
                Ocr.makeSearchable(ctx, file, langs, cancel) { done, page, total ->
                    val now = SystemClock.uptimeMillis()
                    if (now - lastPost >= 150 || done >= 1f) {
                        lastPost = now
                        Ui.main.post {
                            if (!cancel.requested) status.text = if (total == 1) "Reading the page…" else "Reading page $page of $total…"
                            bar.progress = (done * 1000).toInt()
                        }
                    }
                }
            }
            Ui.main.post {
                runCatching { dlg.dismiss() }
                if (act.isFinishing || act.isDestroyed) return@post
                act.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                showResult(act, r, restricted, onSaved)
            }
        }.apply { name = "ocr"; start() }
    }

    private fun showResult(act: Activity, r: Result<Ocr.Result>, restricted: Boolean, onSaved: () -> Unit) {
        r.onFailure {
            if (it is Ocr.CancelledException) act.toast("Stopped. The PDF wasn't changed.")
            else act.info("Couldn't read the text", it.friendly() + "\n\nThe PDF wasn't changed.")
            return
        }
        val res = r.getOrThrow()
        fun pages(n: Int) = if (n == 1) "1 page" else "$n pages"
        when {
            res.pagesRead == 0 -> act.info("Already searchable",
                "Every page in this PDF already has text you can search and copy, so nothing was changed.")
            res.wordsFound == 0 -> act.info("No words found",
                "No words were found on the scanned pages. Try a sharper scan, or check the languages you chose. The PDF wasn't changed.")
            else -> {
                onSaved()
                val msg = StringBuilder("You can now search, select and copy the words on ${pages(res.pagesRead)}. The pages look exactly the same.")
                if (res.pagesWithText > 0) msg.append("\n\n${pages(res.pagesWithText)} already had text and stayed as they were.")
                if (restricted) msg.append("\n\nSaving removed this PDF's printing and copying limits.")
                msg.append("\n\nReading can miss or mix up letters on blurry or handwritten pages, so check anything important.")
                AlertDialog.Builder(act)
                    .setTitle("Text added")
                    .setMessage(msg)
                    .setPositiveButton("Done", null)
                    .setNeutralButton("Copy text") { _, _ -> copy(act, res.text) }
                    .show()
            }
        }
    }

    private fun copy(act: Activity, text: String) {
        val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val cut = text.length > MAX_COPY_CHARS
        val ok = runCatching {
            cm.setPrimaryClip(ClipData.newPlainText("Text from PDF", if (cut) text.take(MAX_COPY_CHARS) else text))
        }.isSuccess
        // Android 13 and later show their own "copied" note.
        if (!ok) act.toast("The text couldn't be copied. Select it in the PDF instead.")
        else if (cut) act.toast("Copied the first part. The text was too long to copy all at once.")
        else if (Build.VERSION.SDK_INT < 33) act.toast("Text copied.")
    }
}
