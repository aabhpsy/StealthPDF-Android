package com.stealthpdf.android

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.MenuItem
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

class AboutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        actionBar?.title = "About"
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""

        val box = vbox(24) {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_logo) }, LinearLayout.LayoutParams(dp(72), dp(72)))
            addWrap(label("StealthPDF", 22f, bold = true).apply { setPadding(0, dp(12), 0, 0) })
            addWrap(label("Version $version", 14f, color = Ui.subtext(context)))
            addFill(label(
                "Scan, arrange, fill and sign PDFs on your phone.\n\n" +
                    "Everything happens on this phone. The app has no internet access, no ads, no tracking and no watermark. " +
                    "Your files stay in the app until you share or save them somewhere.\n\n" +
                    "StealthPDF is free and open source under the GNU GPL version 3. " +
                    "It uses PdfBox-Android (Apache License 2.0), Bouncy Castle (MIT-style license) and Google's Material Symbols icons (Apache License 2.0). Their full texts are under Licenses.",
                15f
            ).apply { setPadding(0, dp(20), 0, dp(20)) })
            addFill(pill("Show the tour", icon = R.drawable.ic_help) { startActivity(Intent(context, WelcomeActivity::class.java)) }, 4)
            addFill(pill("Website", icon = R.drawable.ic_arrow_forward) { open("https://stealthpdf.com") }, 4)
            addFill(pill("Source code", icon = R.drawable.ic_description) { open("https://github.com/aabhpsy/StealthPDF-Android") }, 4)
            addFill(pill("Licenses", icon = R.drawable.ic_info) { licenses() }, 4)
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.surface(context)); addView(box) })
        fitSystemBars()
    }

    /** The full license and notice texts, bundled in the app so they work offline. */
    private fun licenses() {
        val docs = listOf(
            "StealthPDF (GNU GPL v3)" to "GPL-3.0.txt",
            "PdfBox-Android (Apache License 2.0)" to "PdfBox-Android-LICENSE.txt",
            "PdfBox notice" to "PdfBox-NOTICE.txt",
            "Bouncy Castle License" to "BouncyCastle-LICENSE.txt",
            // Same license text as PdfBox-Android: the Apache License 2.0.
            "Material Symbols icons (Apache License 2.0)" to "PdfBox-Android-LICENSE.txt",
            // The text reader (OCR) and its language data are also Apache License 2.0.
            "Tesseract OCR, Tesseract4Android and language data (Apache License 2.0)" to "PdfBox-Android-LICENSE.txt",
            "Leptonica (BSD 2-clause)" to "Leptonica-LICENSE.txt",
            "libpng (PNG Reference Library License)" to "libpng-LICENSE.txt",
            "libjpeg (Independent JPEG Group)" to "libjpeg-LICENSE.txt",
        )
        choose("Licenses", docs.map { it.first }) { which ->
            val (title, name) = docs[which]
            val text = runCatching { assets.open("licenses/$name").bufferedReader().use { it.readText() } }
                .getOrElse { "Couldn't open this license text." }
            val body = android.widget.TextView(this).apply {
                setText(text)
                textSize = 12f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(Ui.text(context))
                setTextIsSelectable(true)
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }
            android.app.AlertDialog.Builder(this).setTitle(title)
                .setView(ScrollView(this).apply { addView(body) })
                .setPositiveButton("Close", null).show()
        }
    }

    private fun open(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { toast("No browser found on this phone.") }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) finish()
        return true
    }
}
