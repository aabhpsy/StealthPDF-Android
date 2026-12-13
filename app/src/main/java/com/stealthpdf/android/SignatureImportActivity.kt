package com.stealthpdf.android

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.stealthpdf.core.Pt
import com.stealthpdf.core.Quad
import com.stealthpdf.core.ScanFilter
import com.stealthpdf.core.SignatureClean
import java.io.File
import kotlin.math.max

/**
 * Makes a saved signature from a picture: a new photo of a signature on paper, or a picture
 * already on the phone. The paper is removed so only the ink is placed on the PDF.
 */
class SignatureImportActivity : Activity() {

    private var photo: File? = null
    private var src: Bitmap? = null
    private var ink = SignatureClean.Ink.ORIGINAL
    private var generation = 0
    private var fromCamera = true

    private lateinit var crop: CropView
    private lateinit var preview: ImageView
    private lateinit var note: android.widget.TextView
    private lateinit var saveBtn: Button
    private val inkButtons = HashMap<SignatureClean.Ink, Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fromCamera = intent.getStringExtra(EXTRA_SOURCE) != SOURCE_PICTURE
        actionBar?.setDisplayHomeAsUpEnabled(true)
        actionBar?.title = "Signature from a picture"

        val root = vbox { setBackgroundColor(Ui.surface(context)) }
        root.addFill(label("Drag the corners close around your signature.", 14f, color = Ui.subtext(this)).apply {
            gravity = Gravity.CENTER; setPadding(dp(16), dp(10), dp(16), dp(4))
        })
        crop = CropView(this).apply { onChanged = { refreshPreview() } }
        root.addWeighted(crop)

        // The result on white, as it will look on a page.
        val card = FrameLayout(this).apply {
            background = roundRect(Color.WHITE, dp(14).toFloat(), Ui.line(context), dp(1))
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        preview = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        card.addView(preview, FrameLayout.LayoutParams(-1, -1))
        note = label("", 13f, color = 0xFF5B6566.toInt()).apply { gravity = Gravity.CENTER }
        card.addView(note, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        root.addView(card, LinearLayout.LayoutParams(-1, dp(120)).apply { setMargins(dp(16), dp(8), dp(16), dp(4)) })

        val inks = hbox(8) {
            gravity = Gravity.CENTER
            for (k in SignatureClean.Ink.values()) {
                val b = pill(k.label) { setInk(k) }
                inkButtons[k] = b
                addWrap(b, 3)
            }
        }
        root.addFill(inks)

        val bottom = hbox(10) {
            setBackgroundColor(Ui.card(context))
            addWeighted(pill(if (fromCamera) "Retake" else "Choose another",
                icon = if (fromCamera) R.drawable.ic_photo_camera else R.drawable.ic_photo_library) { getPicture() }, 1f, 4)
            saveBtn = pill("Save signature", filled = true, icon = R.drawable.ic_check) { save() }
            addWeighted(saveBtn, 1.2f, 4)
        }
        root.addFill(bottom)
        root.smoothChanges()
        setContentView(root)
        fitSystemBars()
        setInk(ink)
        saveBtn.isEnabled = false

        val kept = savedInstanceState?.getString("photo")?.let { File(it) }?.takeIf { it.exists() }
        if (kept != null) load(kept) else if (savedInstanceState == null) getPicture()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        photo?.let { outState.putString("photo", it.path) }
    }

    override fun onDestroy() {
        // src is left to the garbage collector: a preview job may still be reading it.
        if (isFinishing) photo?.delete()
        super.onDestroy()
    }

    private fun getPicture() {
        if (fromCamera) {
            startActivityForResult(Intent(this, CameraActivity::class.java).putExtra(CameraActivity.EXTRA_SINGLE, true), REQ_CAMERA)
        } else {
            startActivityForResult(Imports.pickIntent(imagesOnly = true), Imports.REQ_PICK)
        }
    }

    @Deprecated("Framework API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) { if (photo == null) finish(); return }
        when (requestCode) {
            REQ_CAMERA -> {
                // Only a photo from our own camera folder is accepted.
                val f = data?.getStringExtra(CameraActivity.EXTRA_PHOTO)?.let { File(it) }
                if (f == null || !f.exists() || !f.canonicalPath.startsWith(DocStore.tmpDir(this).canonicalPath + File.separator)) {
                    if (photo == null) finish(); return
                }
                load(f)
            }
            Imports.REQ_PICK -> {
                val uris = Imports.urisFrom(data).take(1)
                busy("Opening the picture…", { Imports.copyIn(this, uris) }) { r ->
                    val img = r.getOrNull()?.images?.firstOrNull()
                    if (img == null) { toast("That picture couldn't be opened."); if (photo == null) finish(); return@busy }
                    load(img)
                }
            }
        }
    }

    private fun load(f: File) {
        busy("Finding your signature…", {
            val bmp = ScanProcessor.decodeUpright(f, 2400)
            // Look for the ink on a small copy, then frame it with a little room around.
            val k = max(1, max(bmp.width, bmp.height) / 800)
            val small = Bitmap.createScaledBitmap(bmp, max(8, bmp.width / k), max(8, bmp.height / k), true)
            val px = IntArray(small.width * small.height)
            small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
            val box = SignatureClean.inkBox(px, small.width, small.height)
            val sw = small.width.toDouble(); val sh = small.height.toDouble()
            if (small !== bmp) small.recycle()
            val q = if (box == null) Quad(Pt(0.1, 0.3), Pt(0.9, 0.3), Pt(0.9, 0.7), Pt(0.1, 0.7))
            else {
                val padX = box.width * 0.08 + 4; val padY = box.height * 0.15 + 4
                val l = ((box.left - padX) / sw).coerceIn(0.0, 1.0); val r = ((box.right + padX) / sw).coerceIn(0.0, 1.0)
                val t = ((box.top - padY) / sh).coerceIn(0.0, 1.0); val b = ((box.bottom + padY) / sh).coerceIn(0.0, 1.0)
                Quad(Pt(l, t), Pt(r, t), Pt(r, b), Pt(l, b))
            }
            Pair(bmp, q)
        }) { r ->
            r.onSuccess { (bmp, q) ->
                if (photo != null && photo != f) photo?.delete()
                photo = f
                src = bmp
                crop.bitmap = bmp
                crop.quad = q
                refreshPreview()
                tipOnce("signature_photo", R.drawable.ic_ink_pen, "Signature from a picture", listOf(
                    R.drawable.ic_crop_free to "Frame just the signature. A tight frame gives the cleanest result.",
                    R.drawable.ic_contrast to "The paper is removed, so only the ink lands on your PDF.",
                    R.drawable.ic_ink_pen to "Keep the pen's colour, or turn it black or blue.",
                ))
            }.onFailure { info("Couldn't open the picture", it.friendly()); if (photo == null) finish() }
        }
    }

    private fun setInk(k: SignatureClean.Ink) {
        ink = k
        for ((key, b) in inkButtons) {
            val on = key == k
            b.background = roundRect(if (on) Ui.ACCENT else Color.TRANSPARENT, dp(22).toFloat(), if (on) Ui.ACCENT else Ui.line(this), dp(1))
            b.setTextColor(if (on) Color.WHITE else Ui.text(this))
        }
        refreshPreview()
    }

    /** Cleans the framed part at preview size, off the main thread. */
    private fun refreshPreview() {
        val bmp = src ?: return
        val q = crop.quad ?: return
        val g = ++generation
        val chosen = ink
        // Wait a moment while the corners are still moving, and skip work that's already out of date.
        Ui.main.postDelayed({
            if (g != generation || isDestroyed) return@postDelayed
            Ui.worker.execute {
            if (g != generation) return@execute
            val out = runCatching { cleaned(bmp, q, chosen, 900) }.getOrNull()
            Ui.main.post {
                if (g != generation || isDestroyed) { out?.recycle(); return@post }
                (preview.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let { old -> preview.setImageBitmap(null); old.recycle() }
                preview.setImageBitmap(out)
                if (out != null) preview.fadeIn(120)
                note.text = if (out == null) "No signature found in the frame. Move the corners around the ink." else ""
                saveBtn.isEnabled = out != null
            }
            }
        }, 80)
    }

    private fun cleaned(bmp: Bitmap, q: Quad, k: SignatureClean.Ink, maxSide: Int): Bitmap? {
        val framed = ScanProcessor.render(bmp, q, 0, ScanFilter.ORIGINAL, maxSide)
        val w = framed.width; val h = framed.height
        val px = IntArray(w * h)
        framed.getPixels(px, 0, w, 0, 0, w, h)
        framed.recycle()
        val img = SignatureClean.clean(px, w, h, k) ?: return null
        return Bitmap.createBitmap(img.pixels, img.width, img.height, Bitmap.Config.ARGB_8888)
    }

    private fun save() {
        val bmp = src ?: return
        val q = crop.quad ?: return
        val chosen = ink
        busy("Saving…", {
            val out = cleaned(bmp, q, chosen, 1600) ?: throw IllegalStateException("No signature was found in the frame.")
            try { SignatureStore.save(this, out) } finally { out.recycle() }
        }) { r ->
            r.onSuccess { f ->
                setResult(RESULT_OK, Intent().putExtra(EXTRA_SAVED, f.path))
                finish()
            }.onFailure { info("Couldn't save the signature", it.friendly()) }
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) finish()
        return true
    }

    companion object {
        const val EXTRA_SOURCE = "source"
        const val SOURCE_CAMERA = "camera"
        const val SOURCE_PICTURE = "picture"
        const val EXTRA_SAVED = "saved"
        private const val REQ_CAMERA = 4201
    }
}
