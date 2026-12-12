package com.stealthpdf.android

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** Saved signatures, kept only on this phone as transparent PNG files. */
object SignatureStore {
    fun dir(ctx: Context): File = File(ctx.filesDir, "signatures").apply { mkdirs() }

    fun list(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".png") }?.sortedBy { it.lastModified() } ?: emptyList()

    fun save(ctx: Context, bmp: Bitmap): File {
        val f = File(dir(ctx), "sig_${System.currentTimeMillis()}.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return f
    }

    fun clear(ctx: Context) {
        list(ctx).forEach { it.delete() }
    }

    /** Width / height of a saved signature. */
    fun aspect(f: File): Float {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        return if (o.outWidth > 0 && o.outHeight > 0) o.outWidth.toFloat() / o.outHeight else 3f
    }

    /** Opens a drawing pad; [done] gets the saved file, or nothing if cancelled or left empty. */
    fun draw(a: Activity, done: (File) -> Unit) {
        val pad = SignaturePad(a)
        val box = a.vbox(16) {
            addFill(a.label("Sign with your finger", 14f, color = Ui.subtext(a)))
            addView(pad, LinearLayout.LayoutParams(-1, a.dp(200)).apply { topMargin = a.dp(8) })
        }
        val dlg = AlertDialog.Builder(a)
            .setTitle("New signature")
            .setView(box)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Clear", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { pad.clear() }
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val bmp = pad.export()
                if (bmp == null) { a.toast("Draw your signature first."); return@setOnClickListener }
                val f = save(a, bmp)
                bmp.recycle()
                dlg.dismiss()
                done(f)
            }
        }
        dlg.show()
    }
}

/** A simple ink pad. Strokes are smoothed and exported cropped on a transparent background. */
class SignaturePad(ctx: Context) : View(ctx) {
    private val strokes = ArrayList<Path>()
    private var current: Path? = null
    private var lastX = 0f
    private var lastY = 0f
    private val bounds = RectF()
    private var hasInk = false

    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF14213D.toInt()
        style = Paint.Style.STROKE
        strokeWidth = ctx.dp(3).toFloat()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.line(ctx)
        strokeWidth = ctx.dp(1).toFloat()
    }

    init {
        background = roundRect(Color.WHITE, ctx.dp(8).toFloat(), Ui.line(ctx), ctx.dp(1))
    }

    fun clear() {
        strokes.clear(); current = null; hasInk = false; bounds.setEmpty(); invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val y = height * 0.72f
        canvas.drawLine(width * 0.08f, y, width * 0.92f, y, guide)
        for (p in strokes) canvas.drawPath(p, ink)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x; val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                current = Path().apply { moveTo(x, y); lineTo(x + 0.1f, y + 0.1f) }.also { strokes.add(it) }
                lastX = x; lastY = y
                grow(x, y)
            }
            MotionEvent.ACTION_MOVE -> {
                val p = current ?: return true
                for (i in 0 until e.historySize) step(p, e.getHistoricalX(i), e.getHistoricalY(i))
                step(p, x, y)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                current?.lineTo(x, y); current = null
            }
        }
        invalidate()
        return true
    }

    private fun step(p: Path, x: Float, y: Float) {
        p.quadTo(lastX, lastY, (x + lastX) / 2, (y + lastY) / 2)
        lastX = x; lastY = y
        grow(x, y)
    }

    private fun grow(x: Float, y: Float) {
        if (!hasInk) { bounds.set(x, y, x, y); hasInk = true } else bounds.union(x, y)
    }

    /** The ink cropped to its own size at double resolution, or null if nothing was drawn. */
    fun export(): Bitmap? {
        if (!hasInk || bounds.width() + bounds.height() < context.dp(12)) return null
        val pad = ink.strokeWidth * 2
        val l = max(0f, bounds.left - pad); val t = max(0f, bounds.top - pad)
        val r = min(width.toFloat(), bounds.right + pad); val b = min(height.toFloat(), bounds.bottom + pad)
        val scale = 2f
        val out = Bitmap.createBitmap(max(1, ((r - l) * scale).toInt()), max(1, ((b - t) * scale).toInt()), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.scale(scale, scale)
        c.translate(-l, -t)
        for (p in strokes) c.drawPath(p, ink)
        return out
    }
}
