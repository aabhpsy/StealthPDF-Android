package com.stealthpdf.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/** Every feature explained in a few lines, with a search box. Open from any main screen. */
class HelpActivity : Activity() {

    private class Topic(val key: String, val icon: Int, val title: String, val body: String, val words: String = "")

    private val topics = listOf(
        Topic("scan", R.drawable.ic_document_scanner, "Scan paper",
            "Tap Scan in the library and hold the phone above the page; the edges are found for you. Take a picture of each page, then tap Done. " +
                "Every page you take goes into one PDF. On the check screen you can drag the corners and tap Done, turn a page or change its look, swipe sideways between pages, then save.",
            "camera photo picture document scanner multi page"),
        Topic("crisp", R.drawable.ic_auto_fix_high, "Get the sharpest scans",
            "Use daylight or a bright room, hold the phone flat above the page and keep it still until the picture is taken: the camera focuses on the page first, which takes a moment. " +
                "Let the page fill most of the screen. The light button helps in a dark room. Black and white gives the crispest text.",
            "blurry clear quality focus light dark shadow readable"),
        Topic("looks", R.drawable.ic_contrast, "Page looks: Auto, Color, Gray, Black & white",
            "Auto picks a look for each page: black and white for plain text, gray when there are pictures, and colour when there's a stamp, logo or coloured ink. " +
                "You can choose a look yourself on the check screen. Original keeps the photo as it was taken.",
            "filter colour color grey gray contrast brightness enhance"),
        Topic("unsaved", R.drawable.ic_save, "Unsaved scans and changes are kept",
            "Scanned pages, page changes and what you type, sign or stamp are kept safe in the app until you save or discard them, even if the app closes or the phone restarts. " +
                "Next time, StealthPDF offers to finish them.",
            "lost draft recover restore autosave crash closed"),
        Topic("copies", R.drawable.ic_download, "Keep copies on your phone",
            "Documents in StealthPDF live inside the app, and Android deletes them if the app is uninstalled. " +
                "In the library menu, choose Copies on your phone and pick a folder, such as Documents. StealthPDF makes its own StealthPDF folder inside it and keeps a copy of every document there, up to date with renames and deletions. Your other files in that folder are never touched. " +
                "After reinstalling, choose the same folder again and StealthPDF offers to bring your documents back. Other apps that can see your files can see that folder.",
            "backup uninstall reinstall folder storage device save safe sync"),
        Topic("import", R.drawable.ic_upload_file, "Bring in PDFs and photos",
            "Tap Import to pick PDFs or photos from the phone. You can also share files to StealthPDF from another app, or open a PDF with it. " +
                "Photos go to the check screen and become a PDF. A PDF with a password asks for it, and an unlocked copy is kept.",
            "open add file gallery share"),
        Topic("arrange", R.drawable.ic_swipe, "Arrange pages",
            "Open a document. Press and hold a page, then drag it to a new spot. Press and hold without moving to choose pages, then use Turn, Earlier, Later, Delete or Copy out. " +
                "Changes wait until you tap Save, and Undo steps back.",
            "move reorder order rotate turn delete remove extract select"),
        Topic("add", R.drawable.ic_add, "Add pages to a document",
            "Open the document, then choose Add pages in the top menu to scan more, add photos or add another PDF to the end.",
            "append insert more"),
        Topic("merge", R.drawable.ic_merge, "Merge and split",
            "To join files, choose Merge files in the library, tap the files in the order you want, then tap Merge. " +
                "To split a document, open it and choose Split in the menu.",
            "combine join separate divide"),
        Topic("fill", R.drawable.ic_text_fields, "Fill in a form",
            "Open the document and tap Fill & sign. Tap a shaded box to type in it, or use Add text to put words anywhere. Drag it into place and tap Done. Swipe sideways to change pages. " +
                "Tap what you added for bigger, smaller or a colour. When you save, you can lock the boxes (best for sending) or keep them editable.",
            "type form field write"),
        Topic("edit", R.drawable.ic_edit, "Change text already on the page",
            "In Fill & sign, tap Edit text, then tap an outlined line to change its words. Leave it empty to remove the line. " +
                "The page's own font is used when it has every letter you type; otherwise the closest standard font. Text that's part of a picture is covered, not removed.",
            "edit modify correct font"),
        Topic("sign", R.drawable.ic_signature, "Sign",
            "In Fill & sign, tap Sign. Draw with your finger, or make a signature from a photo of it on paper. Saved signatures are there next time and can be removed. " +
                "Drag a signature to move it; tap it for options and drag the round handle to resize.",
            "signature autograph initials photo"),
        Topic("stamp", R.drawable.ic_approval, "Stamps",
            "In Fill & sign, tap Stamp for Approved, Paid, Received, Draft, Confidential and more, or your own words, with today's date if you like. " +
                "Drag it to move it, and tap it to change its colour or size.",
            "approved paid draft confidential date"),
        Topic("ocr", R.drawable.ic_text_fields, "Make text searchable (OCR)",
            "Scanned pages are pictures, so their words can't be searched or copied. Open the document and tap Make text searchable, or find it in the menu. " +
                "Choose the languages on the page; English and Nepali are built in. The words are read on your phone and nothing is sent anywhere. " +
                "Afterwards you can copy the text, and search works in any PDF app.",
            "ocr recognise recognize read words copy text search find nepali english devanagari"),
        Topic("languages", R.drawable.ic_add, "Add a reading language",
            "In the language list for Make text searchable, tap Add a language and pick a .traineddata file. Free files for over 100 languages are on the Tesseract tessdata_fast page, " +
                "and the language list has a button that opens it. Languages you added can be removed there too.",
            "ocr hindi traineddata tesseract download"),
        Topic("read", R.drawable.ic_visibility, "Read a document, find words, dark pages",
            "Open a document and tap Read. Scroll through all the pages, pinch or double-tap to zoom, and choose Go to page in the menu to jump. " +
                "Find marks every match and steps through them with the arrows; scanned pages need Make text searchable first. " +
                "Dark pages shows light text on dark paper for reading at night; the file itself doesn't change. The next time, it opens at the page you were reading.",
            "read view zoom find search night dark mode page jump"),
        Topic("compress", R.drawable.ic_compress, "Make a file smaller",
            "Choose Compress in a document's menu, or Make smaller from a document's three dots. Light keeps the best quality, Strong makes the smallest file. " +
                "A smaller copy is saved and the original stays as it was. If a file is already compact, nothing new is saved.",
            "compress size reduce email"),
        Topic("password", R.drawable.ic_lock_open, "Remove a password or limits",
            "A PDF with a password asks for it when you import it, and an unlocked copy is kept. " +
                "If a PDF blocks printing or copying, open it and choose Remove password or limits in the menu.",
            "unlock protected restriction print copy security"),
        Topic("hidden", R.drawable.ic_visibility, "Remove hidden info before sharing",
            "Open the document and choose Remove hidden info in the menu. StealthPDF shows how much it found of each kind: the author, software and dates, attached files, scripts, editor leftovers and comments. " +
                "Tick what to take out and a clean copy is saved; the original stays as it was. Comments stay unless you tick them, and what shows on the pages is not touched.",
            "metadata privacy author attachment script clean strip share"),
        Topic("redact", R.drawable.ic_visibility, "Remove words and personal details for good",
            "Open the document and choose Redact in the menu. Type any words or names to remove and tick the kinds of detail to look for: email addresses, phone numbers, card numbers, bank account numbers, dates or web addresses. " +
                "Everything found is listed with its page; untick any you want to keep, then save. The words are taken out of the file, not just covered, and the copy is checked before it's kept. " +
                "Pages with something removed become pictures, so their text can't be copied afterwards. Scanned pages need Make text searchable first.",
            "redact black out hide remove name email phone card bank iban privacy"),
        Topic("share", R.drawable.ic_share, "Share or save to the phone",
            "Share sends a copy to another app. Save to phone, in a document's menu or its three dots, puts a copy in a folder you choose.",
            "send export email whatsapp download"),
        Topic("manage", R.drawable.ic_more_vert, "Rename, duplicate or delete",
            "In the library, tap a document's three dots or press and hold it to rename, duplicate, compress, share or delete it. Sort is in the top menu.",
            "name copy remove sort order"),
        Topic("privacy", R.drawable.ic_lock, "Privacy",
            "StealthPDF has no internet access, no ads and no tracking. Everything happens on this phone. The only permission it asks for is the camera, for scanning.",
            "private offline internet data permission"),
        Topic("tour", R.drawable.ic_help, "See the tour or tips again",
            "Choose Show the tour or Show tips again in the library menu.",
            "guide intro tutorial"),
    )

    private val cards = ArrayList<Pair<Topic, View>>()
    private lateinit var none: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        actionBar?.title = "Help"
        val scroll = ScrollView(this).apply { setBackgroundColor(Ui.surface(context)) }
        val box = vbox(16) {
            val search = EditText(context).apply {
                hint = "Search help, for example \"sign\""
                setSingleLine()
                textSize = 16f
                background = roundRect(Ui.card(context), dp(12).toFloat(), Ui.line(context), dp(1))
                setPadding(dp(14), dp(12), dp(14), dp(12))
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: Editable?) = filter(s?.toString().orEmpty())
                })
            }
            addFill(search, 4)
            for (t in topics) {
                val card = vbox(14) {
                    background = roundRect(Ui.card(context), dp(14).toFloat())
                    addFill(hbox {
                        gravity = Gravity.CENTER_VERTICAL
                        addView(ImageView(context).apply {
                            setImageResource(t.icon)
                            imageTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT)
                        }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(10) })
                        addWeighted(label(t.title, 16f, bold = true))
                    })
                    addFill(label(t.body, 15f, color = Ui.subtext(context)).apply { setPadding(0, dp(6), 0, 0); setLineSpacing(0f, 1.12f) })
                }
                addFill(card, 4)
                cards.add(t to card)
            }
            none = label("Nothing matches. Try another word, like scan, sign or text.", 15f, color = Ui.subtext(context)).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(24), 0, 0); visibility = View.GONE
            }
            addFill(none)
        }
        scroll.addView(box)
        setContentView(scroll)
        fitSystemBars()
        // Opened for one topic: bring it into view.
        intent.getStringExtra(EXTRA_TOPIC)?.let { key ->
            cards.firstOrNull { it.first.key == key }?.second?.let { v -> scroll.post { scroll.smoothScrollTo(0, (v.top - dp(12)).coerceAtLeast(0)) } }
        }
    }

    private fun filter(query: String) {
        val words = query.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        var shown = 0
        for ((t, v) in cards) {
            val hay = (t.title + " " + t.body + " " + t.words).lowercase(Locale.ROOT)
            val match = words.all { hay.contains(it) }
            v.visibility = if (match) View.VISIBLE else View.GONE
            if (match) shown++
        }
        none.visibility = if (shown == 0) View.VISIBLE else View.GONE
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) finish()
        return true
    }

    companion object {
        private const val EXTRA_TOPIC = "topic"
        fun open(ctx: Context, topic: String? = null) {
            ctx.startActivity(Intent(ctx, HelpActivity::class.java).apply { if (topic != null) putExtra(EXTRA_TOPIC, topic) })
        }
    }
}
