package dev.austin.gamemaps

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.TextView

/** Small HUD animation kit: fades, slides, text swaps, press feedback, pulses. */
object HudAnim {
    private const val IN_MS = 280L
    private const val OUT_MS = 200L

    private fun View.dp(v: Float) = v * resources.displayMetrics.density

    /** Fade + slide in from [fromDy] dp. No-op if already shown. */
    fun show(v: View, fromDy: Float = -12f, delay: Long = 0) {
        if (v.visibility == View.VISIBLE && v.getTag(R.id.hud_anim_target) != false) return
        v.setTag(R.id.hud_anim_target, true)
        v.animate().cancel()
        if (v.visibility != View.VISIBLE) {
            v.alpha = 0f
            v.translationY = v.dp(fromDy)
            v.visibility = View.VISIBLE
        }
        v.animate().alpha(1f).translationY(0f).setStartDelay(delay).setDuration(IN_MS)
            .setInterpolator(DecelerateInterpolator(1.6f)).withEndAction(null).start()
    }

    /** Fade + slide out toward [toDy] dp, then GONE. */
    fun hide(v: View, toDy: Float = -12f, delay: Long = 0) {
        if (v.visibility != View.VISIBLE || v.getTag(R.id.hud_anim_target) == false) return
        v.setTag(R.id.hud_anim_target, false)
        v.animate().cancel()
        v.animate().alpha(0f).translationY(v.dp(toDy)).setStartDelay(delay).setDuration(OUT_MS)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction { if (v.getTag(R.id.hud_anim_target) == false) v.visibility = View.GONE }
            .start()
    }

    fun setShown(v: View, shown: Boolean, dy: Float = -12f, delay: Long = 0) =
        if (shown) show(v, dy, delay) else hide(v, dy, delay)

    /** Fade a view's alpha (e.g. a scrim) without touching visibility. */
    fun fadeTo(v: View, alpha: Float, ms: Long = 320) {
        v.animate().cancel()
        v.animate().alpha(alpha).setStartDelay(0).setDuration(ms).start()
    }

    /** Old text slides up and out, new text slides up and in. */
    fun swapText(tv: TextView, text: CharSequence?) {
        if (tv.text?.toString() == text?.toString()) return
        if (tv.visibility != View.VISIBLE || tv.text.isNullOrEmpty()) { tv.text = text; return }
        val d = tv.dp(10f)
        tv.animate().cancel()
        tv.animate().alpha(0f).translationY(-d).setStartDelay(0).setDuration(130)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                tv.text = text
                tv.translationY = d
                tv.animate().alpha(1f).translationY(0f).setDuration(220)
                    .setInterpolator(DecelerateInterpolator(1.6f)).withEndAction(null).start()
            }.start()
    }

    /** Squish on press, spring back on release; clicks still go through. */
    @SuppressLint("ClickableViewAccessibility")
    fun pressable(vararg views: View) = views.forEach { v ->
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).setStartDelay(0).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(260)
                        .setInterpolator(OvershootInterpolator(3f)).start()
            }
            false
        }
    }

    /** Breathing alpha while something loads; returns the animator so it can be cancelled. */
    fun pulse(v: View): ValueAnimator =
        ObjectAnimator.ofFloat(v, View.ALPHA, 1f, 0.35f).apply {
            duration = 520
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }

    /** Slide a banner in, hold, then fade it away. */
    fun flash(v: TextView, text: CharSequence, holdMs: Long = 2600) {
        v.removeCallbacks(v.getTag(R.id.hud_anim_flash) as? Runnable)
        v.text = text
        v.scaleX = 0.9f
        show(v, fromDy = -8f)
        v.animate().scaleX(1f).setDuration(IN_MS).setInterpolator(OvershootInterpolator(2f))
        val out = Runnable { hide(v, toDy = -8f) }
        v.setTag(R.id.hud_anim_flash, out)
        v.postDelayed(out, holdMs)
    }
}
