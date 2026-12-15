package com.stealthpdf.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import com.stealthpdf.core.Pt
import com.stealthpdf.core.Quad
import kotlin.math.hypot
import kotlin.math.min

/**
 * Shows a photo with four corner handles. Dragging a handle moves that corner; a magnifier
 * appears while dragging so the corner can be placed exactly on the paper's edge.
 * Corners are kept scaled 0..1 by the image's width and height.
 */
class CropView(ctx: Context) : View(ctx) {

    var bitmap: Bitmap? = null
        set(v) { field = v; shader = null; dragging = -1; requestLayout(); invalidate() }
    var quad: Quad? = null
        set(v) { field = v; invalidate() }
    var onChanged: ((Quad) -> Unit)? = null

    private val imgRect = RectF()
    private var dragging = -1
    private var touchX = 0f
    private var touchY = 0f
    private var shader: BitmapShader? = null

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = ctx.dp(2).toFloat(); color = Ui.ACCENT
    }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = ctx.dp(3).toFloat(); color = Ui.ACCENT
    }
    private val shade = Paint().apply { color = 0x88000000.toInt() }
    private val loupePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.ACCENT; strokeWidth = ctx.dp(1).toFloat() }

    private fun layoutImage() {
        val b = bitmap ?: return
        val pad = context.dp(24).toFloat()
        val aw = width - 2 * pad
        val ah = height - 2 * pad
        if (aw <= 0 || ah <= 0) return
        val s = min(aw / b.width, ah / b.height)
        val w = b.width * s
        val h = b.height * s
        imgRect.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
    }

    private fun toScreen(p: Pt) = Pair(imgRect.left + (p.x * imgRect.width()).toFloat(), imgRect.top + (p.y * imgRect.height()).toFloat())

    override fun onDraw(canvas: Canvas) {
        val b = bitmap ?: return
        layoutImage()
        canvas.drawBitmap(b, null, imgRect, Paint(Paint.FILTER_BITMAP_FLAG))
        val q = quad ?: return
        val pts = q.corners.map { toScreen(it) }
        val path = Path().apply {
            moveTo(pts[0].first, pts[0].second)
            for (i in 1..3) lineTo(pts[i].first, pts[i].second)
            close()
        }
        // Dim what will be cut away.
        val outside = Path().apply {
            addRect(imgRect, Path.Direction.CW)
            addPath(path)
            fillType = Path.FillType.EVEN_ODD
        }
        canvas.drawPath(outside, shade)
        canvas.drawPath(path, line)
        val r = context.dp(11).toFloat()
        for ((x, y) in pts) {
            canvas.drawCircle(x, y, r, handleFill)
            canvas.drawCircle(x, y, r, handleRing)
        }
        if (dragging >= 0) drawLoupe(canvas, b, pts[dragging])
    }

    private fun drawLoupe(canvas: Canvas, b: Bitmap, at: Pair<Float, Float>) {
        val radius = context.dp(56).toFloat()
        val zoom = 2.5f
        // Keep the magnifier away from the finger: top-left, or top-right if the finger is there.
        val cx = if (at.first < width / 2f && at.second < height / 3f) width - radius - context.dp(12) else radius + context.dp(12)
        val cy = radius + context.dp(12)
        val sh = shader ?: BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also { shader = it }
        val s = imgRect.width() / b.width * zoom
        val m = Matrix()
        m.setScale(s, s)
        // Map the image point under the finger to the loupe's centre.
        val ix = (at.first - imgRect.left) / imgRect.width() * b.width
        val iy = (at.second - imgRect.top) / imgRect.height() * b.height
        m.postTranslate(cx - ix * s, cy - iy * s)
        sh.setLocalMatrix(m)
        loupePaint.shader = sh
        canvas.drawCircle(cx, cy, radius, loupePaint)
        canvas.drawCircle(cx, cy, radius, handleRing)
        canvas.drawLine(cx - 12, cy, cx + 12, cy, cross)
        canvas.drawLine(cx, cy - 12, cx, cy + 12, cross)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val q = quad ?: return false
        if (bitmap == null || imgRect.width() <= 0) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pts = q.corners.map { toScreen(it) }
                var best = -1
                var bestD = context.dp(44).toFloat()
                pts.forEachIndexed { i, (x, y) ->
                    val d = hypot(x - e.x, y - e.y)
                    if (d < bestD) { bestD = d; best = i }
                }
                dragging = best
                touchX = e.x; touchY = e.y
                if (best >= 0) parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return best >= 0
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging < 0) return false
                val nx = ((e.x - imgRect.left) / imgRect.width()).toDouble().coerceIn(0.0, 1.0)
                val ny = ((e.y - imgRect.top) / imgRect.height()).toDouble().coerceIn(0.0, 1.0)
                val moved = q.withCorner(dragging, Pt(nx, ny))
                // Never allow a crossed or folded shape.
                if (moved.isConvex()) { quad = moved; onChanged?.invoke(moved) }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = -1
                invalidate()
                return true
            }
        }
        return false
    }
}
