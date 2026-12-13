package com.stealthpdf.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Rubber-stamp marks: a bordered box with bold words and an optional date.
 * One drawing routine serves the screen and the saved PDF, so what you place is what you get.
 */
object StampArt {

    class Preset(val label: String, val color: Int)

    const val GREEN = 0xFF1E7B34.toInt()
    const val BLUE = 0xFF1A3FA0.toInt()
    const val RED = 0xFFB3261E.toInt()
    const val GRAY = 0xFF5F6368.toInt()

    val PRESETS = listOf(
        Preset("APPROVED", GREEN), Preset("PAID", GREEN), Preset("RECEIVED", BLUE), Preset("REVIEWED", BLUE),
        Preset("DRAFT", GRAY), Preset("COPY", GRAY), Preset("CONFIDENTIAL", RED), Preset("REJECTED", RED), Preset("VOID", RED),
    )

    const val MAX_LABEL = 30

    /** Keeps at most [MAX_LABEL] characters without splitting an emoji or other two-part letter. */
    fun clip(s: String): String {
        val n = s.codePointCount(0, s.length)
        return if (n <= MAX_LABEL) s else s.substring(0, s.offsetByCodePoints(0, MAX_LABEL))
    }

    fun today(): String = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date())

    private fun labelPaint(color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        letterSpacing = 0.06f
    }

    private fun labelShare(date: String?) = if (date == null) 0.5f else 0.4f

    /** Width over height for these words, so a new stamp starts at a natural shape. */
    fun aspect(label: String, date: String?): Float {
        val p = labelPaint(0).apply { textSize = 100f }
        val h = 100f / labelShare(date)
        var w = p.measureText(label)
        if (date != null) w = max(w, labelPaint(0).apply { textSize = 100f * 0.45f }.measureText(date))
        return max(1.6f, (w + h * 0.5f) / h)
    }

    /** Draws the stamp to fill [r]. */
    fun draw(canvas: Canvas, r: RectF, label: String, date: String?, color: Int) {
        val h = r.height()
        val ink = (color and 0x00FFFFFF) or 0xE6000000.toInt()
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = ink; style = Paint.Style.STROKE }
        val outer = max(1f, h * 0.06f)
        border.strokeWidth = outer
        val o = RectF(r).apply { inset(outer / 2, outer / 2) }
        canvas.drawRoundRect(o, h * 0.14f, h * 0.14f, border)
        border.strokeWidth = max(0.5f, h * 0.02f)
        val i = RectF(o).apply { inset(outer * 1.6f, outer * 1.6f) }
        canvas.drawRoundRect(i, h * 0.09f, h * 0.09f, border)

        val pad = h * 0.18f
        val room = max(1f, i.width() - pad)
        val lp = labelPaint(ink).apply { textSize = h * labelShare(date) }
        val lw = lp.measureText(label)
        if (lw > room) lp.textSize *= room / lw
        val fm = lp.fontMetrics
        if (date == null) {
            val base = r.centerY() - (fm.ascent + fm.descent) / 2
            canvas.drawText(label, r.centerX() - lp.measureText(label) / 2, base, lp)
        } else {
            val dp = labelPaint(ink).apply { textSize = lp.textSize * 0.45f; letterSpacing = 0.02f }
            val dw = dp.measureText(date)
            if (dw > room) dp.textSize *= room / dw
            val dfm = dp.fontMetrics
            val total = (fm.descent - fm.ascent) + (dfm.descent - dfm.ascent) * 0.95f
            val top = r.centerY() - total / 2
            canvas.drawText(label, r.centerX() - lp.measureText(label) / 2, top - fm.ascent, lp)
            canvas.drawText(date, r.centerX() - dp.measureText(date) / 2, top + (fm.descent - fm.ascent) - dfm.ascent * 0.95f, dp)
        }
    }

    /** The stamp as a sharp picture for the PDF, about 288 dpi, capped in size. */
    fun bitmap(label: String, date: String?, color: Int, wPt: Float, hPt: Float): Bitmap {
        val scale = min(4f, 2400f / max(wPt, hPt))
        val w = max(1, (wPt * scale).roundToInt()); val h = max(1, (hPt * scale).roundToInt())
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        draw(Canvas(bmp), RectF(0f, 0f, w.toFloat(), h.toFloat()), label, date, color)
        return bmp
    }
}
