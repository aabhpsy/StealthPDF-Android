package com.stealthpdf.android

import android.app.Activity
import android.os.Build
import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Small helpers for building screens in code. The app uses only the Android framework
 * (no support libraries), which keeps the download small.
 */
object Ui {
    /** Brand teal, matching the desktop app's icon. */
    const val ACCENT = 0xFF1E8C7E.toInt()
    const val ACCENT_DARK = 0xFF17393A.toInt()

    val worker: ExecutorService = Executors.newFixedThreadPool(2)
    val main = Handler(Looper.getMainLooper())

    fun isNight(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun surface(ctx: Context) = if (isNight(ctx)) 0xFF1C2022.toInt() else 0xFFF4F6F6.toInt()
    fun card(ctx: Context) = if (isNight(ctx)) 0xFF262B2D.toInt() else Color.WHITE
    fun text(ctx: Context) = if (isNight(ctx)) 0xFFE8ECEC.toInt() else 0xFF1B2122.toInt()
    fun subtext(ctx: Context) = if (isNight(ctx)) 0xFFA9B3B3.toInt() else 0xFF5B6566.toInt()
    fun line(ctx: Context) = if (isNight(ctx)) 0xFF394144.toInt() else 0xFFDDE3E3.toInt()
}

fun Context.dp(v: Number): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

fun Context.vbox(pad: Int = 0, block: LinearLayout.() -> Unit = {}): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        block()
    }

fun Context.hbox(pad: Int = 0, block: LinearLayout.() -> Unit = {}): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        block()
    }

fun Context.label(text: String, sizeSp: Float = 15f, bold: Boolean = false, color: Int = Ui.text(this)): TextView =
    TextView(this).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

fun roundRect(color: Int, radius: Float, strokeColor: Int = 0, strokePx: Int = 0) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius
    if (strokePx > 0) setStroke(strokePx, strokeColor)
}

/**
 * A rounded button. [filled] gives the teal main-action look. [icon] puts a small symbol
 * before the words, kept next to them even when the button is wide.
 */
fun Context.pill(text: String, filled: Boolean = false, icon: Int = 0, onClick: (View) -> Unit): Button =
    PillButton(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 15f
        minHeight = dp(44)
        minimumHeight = dp(44)
        setSingleLine()
        ellipsize = android.text.TextUtils.TruncateAt.END
        basePad = dp(if (icon != 0) 14 else 18)
        setPadding(basePad, 0, basePad, 0)
        val bg = if (filled) roundRect(Ui.ACCENT, dp(22).toFloat())
        else roundRect(Color.TRANSPARENT, dp(22).toFloat(), Ui.line(context), dp(1))
        background = RippleDrawable(ColorStateList.valueOf(0x33808080), bg, null)
        val fg = if (filled) Color.WHITE else Ui.text(context)
        setTextColor(enabledColors(fg))
        if (icon != 0) {
            val d = context.getDrawable(icon)!!.mutate()
            d.setBounds(0, 0, dp(20), dp(20))
            setCompoundDrawablesRelative(d, null, null, null)
            compoundDrawablePadding = dp(8)
            compoundDrawableTintList = enabledColors(if (filled) Color.WHITE else Ui.ACCENT)
        }
        pressMotion()
        setOnClickListener(onClick)
    }

/** A colour that fades when its view is switched off. */
fun enabledColors(c: Int) = ColorStateList(
    arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
    intArrayOf((c and 0x00FFFFFF) or 0x55000000, c),
)

/** The gentle shrink while a button is held down. */
fun View.pressMotion() {
    stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(context, R.animator.press_scale)
}

/** A Button that keeps its start icon beside the words instead of at the far edge. */
class PillButton(ctx: Context) : Button(ctx) {
    var basePad = 0
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val icon = compoundDrawablesRelative[0] ?: return
        val content = icon.bounds.width() + compoundDrawablePadding + kotlin.math.ceil(paint.measureText(text.toString())).toInt() + 1
        val side = maxOf(basePad, (width - content) / 2)
        if (paddingStart != side) setPaddingRelative(side, paddingTop, side, paddingBottom)
    }
}

fun LinearLayout.addWeighted(v: View, weight: Float = 1f, marginDp: Int = 0) {
    val lp = if (orientation == LinearLayout.HORIZONTAL)
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
    else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight)
    val m = context.dp(marginDp)
    lp.setMargins(m, m, m, m)
    addView(v, lp)
}

fun LinearLayout.addWrap(v: View, marginDp: Int = 0) {
    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    val m = context.dp(marginDp)
    lp.setMargins(m, m, m, m)
    addView(v, lp)
}

fun LinearLayout.addFill(v: View, marginDp: Int = 0) {
    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    val m = context.dp(marginDp)
    lp.setMargins(m, m, m, m)
    addView(v, lp)
}

/** Runs [work] off the main thread, then [done] on it with the result or the error. */
fun <T> Activity.background(work: () -> T, done: (Result<T>) -> Unit) {
    Ui.worker.execute {
        val r = runCatching(work)
        Ui.main.post { if (!isFinishing && !isDestroyed) done(r) }
    }
}

/** Same as [background] but shows a small "working" dialog meanwhile. */
fun <T> Activity.busy(message: String, work: () -> T, done: (Result<T>) -> Unit) {
    val box = hbox(20) {
        addWrap(ProgressBar(context))
        addWrap(label(message), 8)
    }
    val dlg = AlertDialog.Builder(this).setView(box).setCancelable(false).create()
    dlg.show()
    background(work) { r ->
        runCatching { dlg.dismiss() }
        done(r)
    }
}

fun Activity.ask(title: String, initial: String = "", hint: String = "", numeric: Boolean = false,
                 password: Boolean = false, ok: String = "OK", multiline: Boolean = false, onOk: (String) -> Unit) {
    val input = EditText(this).apply {
        setText(initial)
        this.hint = hint
        setSingleLine(!multiline)
        inputType = when {
            multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            numeric -> InputType.TYPE_CLASS_TEXT // ranges like 1-3,5 need dashes and commas
            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        if (multiline) { minLines = 3; maxLines = 6 }
        setSelection(text.length)
    }
    val wrap = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
    val dlg = AlertDialog.Builder(this)
        .setTitle(title)
        .setView(wrap)
        .setPositiveButton(ok) { _, _ -> onOk(input.text.toString()) }
        .setNegativeButton("Cancel", null)
        .create()
    dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    dlg.show()
    input.requestFocus()
}

fun Activity.confirm(title: String, message: String, ok: String, onOk: () -> Unit) {
    AlertDialog.Builder(this).setTitle(title).setMessage(message)
        .setPositiveButton(ok) { _, _ -> onOk() }
        .setNegativeButton("Cancel", null)
        .show()
}

fun Activity.choose(title: String, items: List<String>, onPick: (Int) -> Unit) {
    AlertDialog.Builder(this).setTitle(title)
        .setItems(items.toTypedArray()) { _, which -> onPick(which) }
        .setNegativeButton("Cancel", null)
        .show()
}

fun Activity.info(title: String, message: String) {
    AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("OK", null).show()
}

/** Plain words for an error, without stack traces. */
fun Throwable.friendly(): String {
    val root = generateSequence(this) { it.cause }.last()
    return when (root) {
        is OutOfMemoryError -> "Your phone ran out of memory for this file. Try fewer pages at a time."
        is java.io.FileNotFoundException -> "The file couldn't be opened."
        else -> root.message?.takeIf { it.isNotBlank() } ?: root.javaClass.simpleName
    }
}

/**
 * Android 15 and later draw every app edge to edge. Call this right after setContentView:
 * it keeps the screen's content clear of the status bar, the navigation bar, a camera cutout
 * and (unless [ime] is false) the keyboard. On older Android it does nothing, because the
 * system already does this.
 */
fun Activity.fitSystemBars(ime: Boolean = true) {
    if (android.os.Build.VERSION.SDK_INT < 35) return
    val content = findViewById<View>(android.R.id.content) ?: return
    if (actionBar != null) {
        // The bar sits below the status bar; paint the strip behind the status bar to match it,
        // and keep the page itself on the usual background.
        window.decorView.setBackgroundColor(getColor(R.color.bar))
        content.setBackgroundColor(Ui.surface(this))
    }
    content.setOnApplyWindowInsetsListener { v, insets ->
        var types = android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()
        if (ime) types = types or android.view.WindowInsets.Type.ime()
        val i = insets.getInsets(types)
        v.setPadding(i.left, i.top, i.right, i.bottom)
        android.view.WindowInsets.CONSUMED
    }
    content.requestApplyInsets()
}

/**
 * Sends Back (the button, the gesture and predictive back on Android 13 and later) to the
 * screen's own onBackPressed, so a screen with unsaved work can ask before it closes.
 */
fun Activity.routeBack() {
    if (Build.VERSION.SDK_INT >= 33) {
        onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            @Suppress("DEPRECATION") onBackPressed()
        }
    }
}
