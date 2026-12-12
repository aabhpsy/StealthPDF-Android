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
                    "It uses PdfBox-Android (Apache License 2.0) and Bouncy Castle (MIT-style license).",
                15f
            ).apply { setPadding(0, dp(20), 0, dp(20)) })
            addFill(pill("Website") { open("https://stealthpdf.com") }, 4)
            addFill(pill("Source code") { open("https://github.com/aabhpsy/StealthPDF-Android") }, 4)
            addFill(pill("License") { open("https://www.gnu.org/licenses/gpl-3.0.html") }, 4)
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.surface(context)); addView(box) })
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
