package com.stealthpdf.android

import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * Turns pages with a sideways swipe. The page follows the finger; a long enough or quick
 * enough swipe slides it away and the next page slides in, and a short one springs back.
 * At the first or last page it only gives a little, so the end is easy to feel.
 *
 * The screen feeds it every touch event of [target] and says whether a swipe may start
 * (not while something is being dragged or the page is zoomed in).
 */
class PageSwipe(
    private val target: View,
    private val canGo: (Int) -> Boolean,
    private val turn: (Int) -> Unit,
) {
    private val config = ViewConfiguration.get(target.context)
    private val slop = config.scaledTouchSlop * 1.5f
    private val fling = config.scaledMinimumFlingVelocity * 4f
    private var downX = 0f
    private var downY = 0f
    private var tracker: VelocityTracker? = null
    private var vetoed = false
    /** A page turn whose slide-out is still running; a new touch finishes it at once. */
    private var pending = 0

    /** True while the current touch is a page swipe. */
    var active = false
        private set

    /** Feeds one event; returns true when the swipe owns it, so the screen skips its own handling. */
    fun onTouch(e: MotionEvent, allowed: Boolean): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY
                active = false; vetoed = false
                tracker?.recycle()
                tracker = VelocityTracker.obtain()
                track(e)
                target.animate().cancel()
                // A cancelled slide-out skips its end action, so turn the page now.
                val d = pending
                pending = 0
                if (d != 0) turn(d)
                target.translationX = 0f; target.alpha = 1f
                return false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // A second finger means a pinch: give the gesture back to the page.
                if (active) settle(0)
                active = false
                vetoed = true
                // The page sees this second finger, so its pinch starts normally.
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (vetoed || e.pointerCount > 1) return active
                track(e)
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (!active) {
                    if (abs(dx) > slop && abs(dx) > abs(dy) * 1.5f && allowed) {
                        active = true
                        target.parent?.requestDisallowInterceptTouchEvent(true)
                    } else {
                        if (abs(dy) > slop * 2 || !allowed && abs(dx) > slop) vetoed = true
                        return false
                    }
                }
                val dir = if (dx < 0) 1 else -1
                target.translationX = if (canGo(dir)) dx else dx * 0.25f
                target.alpha = 1f - 0.35f * (abs(target.translationX) / target.width.coerceAtLeast(1))
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!active) { done(); return false }
                track(e)
                val t = tracker
                t?.computeCurrentVelocity(1000)
                val vx = t?.xVelocity ?: 0f
                val dx = e.rawX - downX
                val dir = if (dx < 0) 1 else -1
                val far = abs(dx) > target.width * 0.25f
                val quick = abs(vx) > fling && (vx < 0) == (dx < 0)
                settle(if (canGo(dir) && (far || quick)) dir else 0)
                done()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                val was = active
                if (was) settle(0)
                done()
                return was
            }
        }
        return active
    }

    private fun track(e: MotionEvent) {
        // The view moves under the finger, so track screen positions.
        val ev = MotionEvent.obtain(e)
        ev.setLocation(e.rawX, e.rawY)
        tracker?.addMovement(ev)
        ev.recycle()
    }

    private fun done() {
        tracker?.recycle(); tracker = null
        active = false
    }

    /** Springs back ([dir] 0) or slides out toward [dir] and brings the next page in. */
    private fun settle(dir: Int) {
        val w = target.width.toFloat()
        if (dir == 0) {
            target.animate().translationX(0f).alpha(1f).setDuration(160).start()
            return
        }
        pending = dir
        target.animate().translationX(-dir * w).alpha(0f).setDuration(140).withEndAction {
            if (pending != dir) return@withEndAction
            pending = 0
            turn(dir)
            target.translationX = dir * w * 0.3f
            target.animate().translationX(0f).alpha(1f).setDuration(180).start()
        }.start()
    }
}
