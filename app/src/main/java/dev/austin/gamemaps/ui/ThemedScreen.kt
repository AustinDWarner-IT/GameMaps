package dev.austin.gamemaps.ui

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import dev.austin.gamemaps.map.MapTheme
import dev.austin.gamemaps.settings.Settings
import dev.austin.gamemaps.settings.padForSystemBars

fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)

/** Blend two colors; t = 0 gives [a], 1 gives [b]. */
fun mix(a: Int, b: Int, t: Float) = ArgbEvaluator().evaluate(t, a, b) as Int

/**
 * Base for the full-screen menus (Options, Saved places, Ride dashboard), skinned with the
 * current map theme: card color background, accent headers, theme font, and a staggered
 * entrance where every block slides up in turn.
 */
abstract class ThemedScreen : ComponentActivity() {
    protected val theme: MapTheme get() = MapTheme.current
    protected val dp: Float get() = resources.displayMetrics.density
    protected fun px(v: Float) = (v * dp).toInt()

    protected val bg: Int get() = theme.hud.card or 0xFF000000.toInt()
    protected val ink: Int get() = theme.hud.text
    protected val muted: Int get() = theme.hud.hint
    protected val accent: Int get() = theme.accent
    protected val isLight: Boolean get() = Color.luminance(bg) > 0.5f
    /** A card a little lighter (dark themes) or darker (parchment) than the background. */
    protected val cardColor: Int get() = when {
        isLight -> mix(bg, Color.BLACK, 0.06f)
        theme == MapTheme.SPACE -> mix(bg, accent, 0.045f) // white over near-black turns flat gray
        else -> mix(bg, Color.WHITE, 0.06f)
    }
    protected val bold: Typeface get() = Typeface.create(if (theme.hud.serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.BOLD)
    protected val plain: Typeface get() = Typeface.create(if (theme.hud.serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.NORMAL)

    protected lateinit var content: LinearLayout
    private var resumedOnce = false

    /** Rebuild when coming back from another screen (names/counts may have changed). */
    open val refreshOnReturn = false

    override fun onResume() {
        super.onResume()
        if (resumedOnce && refreshOnReturn) render(animate = false)
        resumedOnce = true
    }
    private lateinit var scroll: ScrollView
    private val entrance = mutableListOf<View>()

    abstract val screenTitle: String
    open val screenSubtitle: String? = null
    abstract fun build()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render(animate = true)
    }

    /** (Re)build the whole screen, e.g. after the theme changes. */
    protected fun render(animate: Boolean) {
        entrance.clear()
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18f), px(10f), px(18f), px(32f))
        }
        content.addView(titleBar())
        build()
        val y = if (::scroll.isInitialized) scroll.scrollY else 0
        scroll = ScrollView(this).apply {
            isFillViewport = true
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(mix(bg, accent, 0.10f), bg, if (isLight) mix(bg, Color.BLACK, 0.08f) else mix(bg, Color.BLACK, 0.35f)))
            addView(content)
        }
        // Keep content readable on wide (landscape / tablet) screens.
        val frame = FrameLayout(this).apply { background = scroll.background }
        scroll.background = null
        frame.addView(scroll, FrameLayout.LayoutParams(-1, -1).apply { gravity = Gravity.CENTER_HORIZONTAL })
        setContentView(frame)
        padForSystemBars(frame)
        frame.post {
            val maxW = px(640f)
            if (frame.width > maxW) scroll.layoutParams = FrameLayout.LayoutParams(maxW, -1, Gravity.CENTER_HORIZONTAL)
            if (!animate) scroll.scrollTo(0, y)
        }
        window.statusBarColor = Color.TRANSPARENT
        // Dark clock and battery on the paper themes, light ones on the rest.
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = isLight
        if (animate) playEntrance()
    }

    private fun playEntrance() {
        entrance.forEachIndexed { i, v ->
            v.alpha = 0f; v.translationY = 18 * dp
            v.animate().alpha(1f).translationY(0f).setStartDelay(40L + i * 45L).setDuration(380)
                .setInterpolator(DecelerateInterpolator(2f)).start()
        }
    }

    private fun titleBar(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, px(6f), 0, px(6f))
        addView(TextView(this@ThemedScreen).apply {
            text = "‹"; textSize = 34f; setTextColor(accent); typeface = bold
            setPadding(px(2f), 0, px(14f), px(4f))
            background = pressBg(); setOnClickListener { finish() }
            contentDescription = "Back"
        })
        val col = LinearLayout(this@ThemedScreen).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this@ThemedScreen).apply {
            text = screenTitle; textSize = 28f; setTextColor(ink); typeface = bold
            letterSpacing = theme.hud.letterSpacing
        })
        screenSubtitle?.let { st ->
            col.addView(TextView(this@ThemedScreen).apply { text = st; textSize = 14f; setTextColor(muted); typeface = plain })
        }
        addView(col, LinearLayout.LayoutParams(0, -2, 1f))
    }.also { entrance += it }

    // --- Building blocks ------------------------------------------------------------------

    protected fun pressBg(radius: Float = 12f) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply {
            setColor(withAlpha(accent, 0x38)); cornerRadius = radius * dp
        })
        addState(intArrayOf(), ColorDrawable(0))
    }

    /** Accent section header with a line that sweeps in. */
    protected fun header(title: String, into: ViewGroup = content) {
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4f), px(22f), 0, px(8f))
            addView(TextView(this@ThemedScreen).apply {
                text = title.uppercase(); textSize = 13f; letterSpacing = 0.18f
                setTextColor(accent); typeface = bold
            })
            val line = View(this@ThemedScreen).apply {
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(accent, withAlpha(accent, 0)))
                pivotX = 0f
            }
            addView(line, LinearLayout.LayoutParams(px(120f), px(2f)).apply { topMargin = px(5f) })
            line.scaleX = 0f
            line.animate().scaleX(1f).setStartDelay(250L + entrance.size * 45L).setDuration(600)
                .setInterpolator(DecelerateInterpolator(2f)).start()
        }
        into.addView(v); entrance += v
    }

    /** Rounded card that groups rows. */
    protected fun card(into: ViewGroup = content): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(cardColor); cornerRadius = (theme.hud.radiusDp + 6f) * dp
                setStroke(px(1f), withAlpha(theme.hud.cardStroke, 0x66))
            }
            setPadding(px(4f), px(4f), px(4f), px(4f))
        }
        into.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(6f) })
        entrance += c
        return c
    }

    /** Standard row: title, optional subtitle, optional trailing view; tap and long-press. */
    protected fun row(
        into: ViewGroup, title: String, subtitle: String? = null, trailing: View? = null,
        icon: String? = null, onLong: (() -> Unit)? = null, onClick: (() -> Unit)? = null,
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(12f), px(12f), px(12f), px(12f))
        minimumHeight = px(56f)
        if (onClick != null) { background = pressBg(); setOnClickListener { onClick() }; pressable(this) }
        onLong?.let { l -> setOnLongClickListener { l(); true } }
        icon?.let {
            addView(TextView(this@ThemedScreen).apply {
                text = it; textSize = 20f; setTextColor(accent); typeface = bold; gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(px(34f), -2).apply { marginEnd = px(10f) })
        }
        val col = LinearLayout(this@ThemedScreen).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this@ThemedScreen).apply {
            text = title; textSize = 17f; setTextColor(ink); typeface = bold
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        subtitle?.let { st ->
            col.addView(TextView(this@ThemedScreen).apply {
                text = st; textSize = 13.5f; setTextColor(muted); typeface = plain
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            })
        }
        addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        trailing?.let { addView(it) }
        into.addView(this)
    }

    /** Pill button; [strong] fills it with the accent. */
    protected fun pill(label: String, strong: Boolean = false, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label; textSize = 14.5f; typeface = bold; maxLines = 1; gravity = Gravity.CENTER
        letterSpacing = minOf(theme.hud.letterSpacing, 0.06f)
        val fg = if (strong) (if (Color.luminance(accent) > 0.5f) Color.BLACK else Color.WHITE) else accent
        setTextColor(fg)
        setPadding(px(16f), px(9f), px(16f), px(9f))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply {
                setColor(withAlpha(accent, if (strong) 0xCC else 0x44)); cornerRadius = 22 * dp
            })
            addState(intArrayOf(), GradientDrawable().apply {
                setColor(if (strong) accent else 0); cornerRadius = 22 * dp
                setStroke(px(1.5f), withAlpha(accent, if (strong) 0xFF else 0x99))
            })
        }
        setOnClickListener { onClick() }
        pressable(this)
    }

    /** A horizontal row of pills. */
    protected fun pills(into: ViewGroup, vararg p: TextView): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(px(10f), px(2f), px(10f), px(10f))
        p.forEach { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8f) }) }
        into.addView(this)
    }

    /** Switch row bound to a setting. */
    protected fun toggle(into: ViewGroup, label: String, s: Settings.Toggle, summary: String? = null) {
        val t = ToggleView(this, accent, if (isLight) mix(bg, Color.BLACK, 0.25f) else mix(bg, Color.WHITE, 0.22f))
        t.setChecked(s.value, animate = false)
        row(into, label, summary, trailing = t) { t.setChecked(!s.value, animate = true); s.set(!s.value) }
    }

    protected fun divider(into: ViewGroup) = into.addView(View(this).apply {
        setBackgroundColor(withAlpha(ink, 0x14))
    }, LinearLayout.LayoutParams(-1, px(1f)).apply { marginStart = px(12f); marginEnd = px(12f) })

    protected fun editField(hintText: String, value: String = ""): EditText = EditText(this).apply {
        setText(value); hint = hintText; textSize = 17f; typeface = bold
        setTextColor(ink); setHintTextColor(muted)
        background = GradientDrawable().apply {
            setColor(withAlpha(bg, 0xCC)); cornerRadius = 10 * dp; setStroke(px(1.5f), withAlpha(accent, 0xAA))
        }
        setPadding(px(12f), px(10f), px(12f), px(10f))
        isSingleLine = true
    }

    protected fun pressable(v: View) {
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(80).setStartDelay(0).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(3f)).start()
            }
            false
        }
    }

    protected fun banner(msg: String) {
        val t = TextView(this).apply {
            text = msg; textSize = 15f; typeface = bold; setTextColor(ink); gravity = Gravity.CENTER
            setPadding(px(18f), px(12f), px(18f), px(12f))
            background = GradientDrawable().apply { setColor(withAlpha(mix(bg, accent, 0.25f), 0xF2)); cornerRadius = 24 * dp }
        }
        val root = window.decorView as ViewGroup
        root.addView(t, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(60f) })
        t.alpha = 0f; t.translationY = 20 * dp
        t.animate().alpha(1f).translationY(0f).setDuration(260).withEndAction {
            t.animate().alpha(0f).setStartDelay(1800).setDuration(300).withEndAction { root.removeView(t) }.start()
        }.start()
    }

    /** Expand/collapse a view by animating its height (for inline editors and action rows). */
    protected fun expand(v: View, show: Boolean) {
        if (show) {
            v.visibility = View.VISIBLE
            v.measure(View.MeasureSpec.makeMeasureSpec((v.parent as View).width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val target = v.measuredHeight
            v.layoutParams.height = 0; v.alpha = 0f
            ValueAnimator.ofInt(0, target).apply {
                duration = 260; interpolator = DecelerateInterpolator(1.8f)
                addUpdateListener { v.layoutParams.height = it.animatedValue as Int; v.requestLayout() }
                doOnEnd { v.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT; v.requestLayout() }
                start()
            }
            v.animate().alpha(1f).setDuration(260).start()
        } else {
            val from = v.height
            ValueAnimator.ofInt(from, 0).apply {
                duration = 200
                addUpdateListener { v.layoutParams.height = it.animatedValue as Int; v.requestLayout() }
                doOnEnd { v.visibility = View.GONE; v.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT }
                start()
            }
            v.animate().alpha(0f).setDuration(180).start()
        }
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }
}

private fun ValueAnimator.doOnEnd(f: () -> Unit) = addListener(object : android.animation.AnimatorListenerAdapter() {
    override fun onAnimationEnd(animation: android.animation.Animator) = f()
})

/** Pill switch whose knob slides and track fills with the accent, with a little overshoot. */
class ToggleView(ctx: Context, private val on: Int, private val off: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var pos = 0f // 0 = off, 1 = on

    fun setChecked(checked: Boolean, animate: Boolean) {
        val target = if (checked) 1f else 0f
        if (!animate) { pos = target; invalidate(); return }
        ValueAnimator.ofFloat(pos, target).apply {
            duration = 320; interpolator = OvershootInterpolator(2.2f)
            addUpdateListener { pos = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((50 * d).toInt(), (30 * d).toInt())

    override fun onDraw(c: Canvas) {
        val t = pos.coerceIn(0f, 1f)
        val r = height / 2f
        p.color = mix(off, on, t)
        c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, p)
        val knobR = r - 3.5f * d
        val x = r + (width - 2 * r) * pos
        p.color = withAlpha(Color.BLACK, 0x40)
        c.drawCircle(x, r + 1.2f * d, knobR, p)
        p.color = Color.WHITE
        c.drawCircle(x, r, knobR, p)
    }
}
