package com.stealthpdf.android

import android.animation.LayoutTransition
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.AlphaAnimation
import android.view.animation.AnimationSet
import android.view.animation.DecelerateInterpolator
import android.view.animation.LayoutAnimationController
import android.view.animation.TranslateAnimation
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/*
 * The finishing touches shared by every screen: icon buttons, the bottom action sheet,
 * small movements, and the one-time tips that explain a screen the first time it opens.
 */

/** A small square button with a symbol over a short word, for rows of tools. */
fun Context.toolButton(icon: Int, text: String, color: Int = Ui.text(this), onClick: (View) -> Unit): TextView =
    TextView(this).apply {
        this.text = text
        textSize = 12f
        gravity = Gravity.CENTER
        setSingleLine()
        setTextColor(enabledColors(color))
        val d = context.getDrawable(icon)!!.mutate()
        d.setBounds(0, 0, dp(24), dp(24))
        setCompoundDrawablesRelative(null, d, null, null)
        compoundDrawablePadding = dp(4)
        compoundDrawableTintList = enabledColors(if (color == Ui.text(context)) Ui.ACCENT else color)
        minWidth = dp(68)
        setPadding(dp(8), dp(8), dp(8), dp(6))
        background = RippleDrawable(ColorStateList.valueOf(0x33808080), null,
            roundRect(Color.WHITE, dp(12).toFloat()))
        isClickable = true
        isFocusable = true
        pressMotion()
        setOnClickListener(onClick)
    }

/** A symbol tinted for the dark top bar. */
fun MenuItem.withIcon(ctx: Context, icon: Int, always: Boolean = true): MenuItem {
    val d = ctx.getDrawable(icon)!!.mutate()
    d.setTint(Color.WHITE)
    setIcon(d)
    setShowAsAction(if (always) MenuItem.SHOW_AS_ACTION_IF_ROOM else MenuItem.SHOW_AS_ACTION_NEVER)
    return this
}

/** One row of an [actionSheet]. */
class SheetItem(val icon: Int, val label: String, val danger: Boolean = false, val action: () -> Unit)

/** A list of actions that slides up from the bottom, each with its symbol. */
fun Activity.actionSheet(title: String?, items: List<SheetItem>, note: String? = null): Dialog {
    val dlg = Dialog(this)
    dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val danger = 0xFFD14343.toInt()
    val box = vbox {
        setPadding(dp(8), dp(10), dp(8), dp(12))
        background = GradientDrawable().apply {
            setColor(Ui.card(context))
            val r = dp(20).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        // A small handle, so it reads as a sheet.
        addView(View(context).apply { background = roundRect(Ui.line(context), dp(2).toFloat()) },
            LinearLayout.LayoutParams(dp(36), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(6) })
        if (title != null) addFill(label(title, 15f, bold = true, color = Ui.subtext(context)).apply {
            setPadding(dp(16), dp(8), dp(16), dp(4)); maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (note != null) addFill(label(note, 13f, color = Ui.subtext(context)).apply { setPadding(dp(16), 0, dp(16), dp(6)) })
        for (it in items) {
            val c = if (it.danger) danger else Ui.text(context)
            val row = hbox {
                setPadding(dp(16), 0, dp(16), 0)
                minimumHeight = dp(52)
                background = RippleDrawable(ColorStateList.valueOf(0x22808080), null, roundRect(Color.WHITE, dp(12).toFloat()))
                isClickable = true
                addView(ImageView(context).apply {
                    setImageResource(it.icon)
                    imageTintList = ColorStateList.valueOf(if (it.danger) danger else Ui.ACCENT)
                }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(18) })
                addWeighted(label(it.label, 16f, color = c))
                setOnClickListener { _ -> dlg.dismiss(); it.action() }
            }
            addFill(row)
        }
    }
    val scroll = ScrollView(this).apply { addView(box); isVerticalScrollBarEnabled = false }
    dlg.setContentView(scroll)
    dlg.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setGravity(Gravity.BOTTOM)
        setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        setWindowAnimations(android.R.style.Animation_InputMethod)
        // Keep it a readable width on tablets.
        val maxW = dp(560)
        val screenW = resources.displayMetrics.widthPixels
        if (screenW > maxW) setLayout(maxW, WindowManager.LayoutParams.WRAP_CONTENT)
    }
    dlg.show()
    return dlg
}

// ---------- Motion ----------

/** Bars and panels that appear or disappear slide into place instead of jumping. */
fun ViewGroup.smoothChanges() {
    layoutTransition = LayoutTransition().apply {
        enableTransitionType(LayoutTransition.CHANGING)
        setDuration(180)
    }
}

/** List and grid items rise in one after another the first time they show. */
fun ViewGroup.riseIn() {
    val set = AnimationSet(true).apply {
        addAnimation(AlphaAnimation(0f, 1f))
        addAnimation(TranslateAnimation(0f, 0f, context.dp(14).toFloat(), 0f))
        duration = 260
        interpolator = DecelerateInterpolator()
    }
    layoutAnimation = LayoutAnimationController(set, 0.08f)
    scheduleLayoutAnimation()
}

/** Shows a picture softly instead of popping it in. */
fun View.fadeIn(ms: Long = 180) {
    alpha = 0f
    animate().alpha(1f).setDuration(ms).start()
}

/** A slow, small float for an illustration on an empty screen. */
fun View.floatGently() {
    if (getTag(R.id.float_gently) != null) return
    val anim = ObjectAnimator.ofFloat(this, View.TRANSLATION_Y, -context.dp(5).toFloat(), context.dp(5).toFloat()).apply {
        duration = 2600
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        interpolator = android.view.animation.AccelerateDecelerateInterpolator()
    }
    // Runs only while the view is on screen, so a hidden or closed screen costs nothing.
    fun sync() {
        val show = isAttachedToWindow && isShown
        if (show && !anim.isStarted) anim.start() else if (!show && anim.isStarted) anim.cancel()
    }
    setTag(R.id.float_gently, anim)
    val onLayout = android.view.ViewTreeObserver.OnGlobalLayoutListener { sync() }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { viewTreeObserver.addOnGlobalLayoutListener(onLayout); sync() }
        override fun onViewDetachedFromWindow(v: View) { viewTreeObserver.removeOnGlobalLayoutListener(onLayout); anim.cancel() }
    })
    if (isAttachedToWindow) viewTreeObserver.addOnGlobalLayoutListener(onLayout)
    sync()
}

// ---------- First-time tips ----------

object Tips {
    private const val PREFS = "tips"
    fun seen(ctx: Context, key: String) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(key, false)
    fun mark(ctx: Context, key: String) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(key, true).apply()
    fun resetAll(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
}

/**
 * The first time a screen opens, a short card explains what can be done there. Each card
 * shows once; "Show tips again" in the main menu brings them back.
 */
fun Activity.tipOnce(key: String, icon: Int, title: String, lines: List<Pair<Int, String>>) {
    if (Tips.seen(this, key)) return
    window.decorView.postDelayed({
        if (isFinishing || isDestroyed || Tips.seen(this, key)) return@postDelayed
        Tips.mark(this, key)
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = vbox(20) {
            background = roundRect(Ui.card(context), dp(20).toFloat())
            addWrap(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(Color.WHITE)
                background = roundRect(Ui.ACCENT, dp(22).toFloat())
                setPadding(dp(10), dp(10), dp(10), dp(10))
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            })
            addFill(label(title, 19f, bold = true).apply { setPadding(0, dp(12), 0, dp(8)) })
            for ((ic, line) in lines) {
                addFill(hbox {
                    gravity = Gravity.TOP
                    setPadding(0, dp(6), 0, dp(6))
                    addView(ImageView(context).apply {
                        setImageResource(ic)
                        imageTintList = ColorStateList.valueOf(Ui.ACCENT)
                    }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12); topMargin = dp(1) })
                    addWeighted(label(line, 15f, color = Ui.subtext(context)))
                })
            }
            addView(pill("Got it", filled = true) { dlg.dismiss() },
                LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; topMargin = dp(14) })
        }
        dlg.setContentView(box)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            val w = minOf(resources.displayMetrics.widthPixels - dp(24), dp(520))
            setLayout(w, WindowManager.LayoutParams.WRAP_CONTENT)
            attributes = attributes.apply { y = dp(16) }
            setWindowAnimations(android.R.style.Animation_InputMethod)
            setDimAmount(0.45f)
        }
        dlg.show()
    }, 450)
}
