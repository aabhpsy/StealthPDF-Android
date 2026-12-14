package com.stealthpdf.android

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** A short tour the first time the app opens: what it does, in a few swipes. */
class WelcomeActivity : Activity() {

    private class Step(val picture: Int, val title: String, val body: String)

    private val steps = listOf(
        Step(R.drawable.ill_scan, "Scan in seconds",
            "Point your camera at paper. StealthPDF finds the edges, straightens the page and makes the text crisp. No watermark, ever."),
        Step(R.drawable.ill_text, "Find the words",
            "Make scanned pages searchable, right on your phone, in English, Nepali and more. Then search, select and copy the text."),
        Step(R.drawable.ill_arrange, "Arrange your pages",
            "Drag pages into order, turn them, remove the ones you don't need, or merge and split whole files."),
        Step(R.drawable.ill_sign, "Fill and sign",
            "Type into forms, edit text, and sign with your finger or a photo of your signature."),
        Step(R.drawable.ill_private, "Private by design",
            "Everything happens on this phone. The app has no internet access, no ads and no tracking. Help in the menu explains every feature."),
    )

    private var index = 0
    private lateinit var picture: ImageView
    private lateinit var title: TextView
    private lateinit var body: TextView
    private lateinit var content: LinearLayout
    private lateinit var dots: LinearLayout
    private lateinit var next: Button
    private lateinit var skip: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        routeBack()
        index = savedInstanceState?.getInt("index") ?: 0
        val root = vbox(24) {
            setBackgroundColor(Ui.surface(context))
            skip = label("Skip", 15f, bold = true, color = Ui.ACCENT).apply {
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setOnClickListener { finishTour() }
            }
            addView(skip, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
            content = vbox {
                gravity = Gravity.CENTER
                picture = ImageView(context)
                addView(picture, LinearLayout.LayoutParams(dp(280), dp(210)).apply { gravity = Gravity.CENTER_HORIZONTAL })
                title = label("", 24f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(28), 0, dp(10)) }
                addFill(title)
                body = label("", 16f, color = Ui.subtext(context)).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.15f) }
                addFill(body)
            }
            addWeighted(content)
            dots = hbox { gravity = Gravity.CENTER }
            addFill(dots, 12)
            next = pill("Next", filled = true, icon = R.drawable.ic_arrow_forward) { if (index < steps.lastIndex) show(index + 1, true) else finishTour() }
            addView(next, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        setContentView(root)
        fitSystemBars()
        val swipe = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (abs(vx) < abs(vy) || abs(vx) < 300) return false
                val rtl = root.layoutDirection == View.LAYOUT_DIRECTION_RTL
                val forward = (vx < 0) != rtl
                if (forward && index < steps.lastIndex) show(index + 1, true)
                else if (!forward && index > 0) show(index - 1, false)
                return true
            }
        })
        content.setOnTouchListener { _, e -> swipe.onTouchEvent(e) }
        show(index, true, animate = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("index", index)
    }

    private fun show(i: Int, forward: Boolean, animate: Boolean = true) {
        index = i
        val s = steps[i]
        val apply = {
            picture.setImageResource(s.picture)
            title.text = s.title
            body.text = s.body
        }
        if (animate) {
            val shift = dp(36).toFloat() * (if (forward) 1 else -1)
            content.animate().alpha(0f).translationX(-shift).setDuration(140).withEndAction {
                apply()
                content.translationX = shift
                content.animate().alpha(1f).translationX(0f).setDuration(220).start()
            }.start()
        } else apply()
        next.text = if (i == steps.lastIndex) "Get started" else "Next"
        skip.visibility = if (i == steps.lastIndex) View.INVISIBLE else View.VISIBLE
        dots.removeAllViews()
        for (d in steps.indices) {
            val on = d == i
            dots.addView(View(this).apply { background = roundRect(if (on) Ui.ACCENT else Ui.line(context), dp(4).toFloat()) },
                LinearLayout.LayoutParams(dp(if (on) 22 else 8), dp(8)).apply { marginStart = dp(4); marginEnd = dp(4) })
        }
    }

    private fun finishTour() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY, true).apply()
        finish()
    }

    @Deprecated("Framework API")
    override fun onBackPressed() = finishTour()

    companion object {
        private const val PREFS = "welcome"
        private const val KEY = "tour_done"
        fun done(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    }
}
