package dev.austin.gamemaps.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.austin.gamemaps.map.LanesView
import dev.austin.gamemaps.map.MapTheme
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.displayLimit
import dev.austin.gamemaps.nav.displaySpeed
import dev.austin.gamemaps.nav.formatDistance
import dev.austin.gamemaps.settings.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the phone shows while Android Auto is connected: the car screen has the map, so the phone
 * becomes a glanceable guidance card (next turn, distance to it, lanes, arrival time, time and
 * distance left, speed) instead of a second copy of the map. "Show map" swaps back.
 */
class CarCompanionView(
    ctx: Context,
    private val onEnd: () -> Unit,
    private val onShowMap: () -> Unit,
) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private fun px(v: Float) = (v * d).toInt()

    private val label = text(13f, bold = true)
    private val instruction = text(34f, bold = true)
    private val toTurn = text(46f, bold = true)
    private val lanes = LanesView(ctx)
    private val arrival = text(30f, bold = true)
    private val left = text(18f)
    private val speed = text(18f)
    private val endBtn = button("✕  End route") { onEnd() }
    private val mapBtn = button("Show map") { onShowMap() }
    private val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private var theme = MapTheme.current

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            postDelayed(this, 500)
        }
    }

    init {
        isClickable = true // swallow touches so the map underneath doesn't pan
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(28f), px(48f), px(28f), px(28f))
        }
        col.addView(label)
        col.addView(space(18f))
        card.addView(instruction)
        card.addView(toTurn)
        card.addView(lanes, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(10f) })
        card.setPadding(px(22f), px(20f), px(22f), px(22f))
        col.addView(card, LinearLayout.LayoutParams(-1, -2))
        col.addView(space(26f))
        col.addView(arrival)
        col.addView(left)
        col.addView(space(10f))
        col.addView(speed)
        col.addView(View(ctx), LinearLayout.LayoutParams(-1, 0, 1f))
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(endBtn, LinearLayout.LayoutParams(0, px(56f), 1f).apply { rightMargin = px(10f) })
        row.addView(mapBtn, LinearLayout.LayoutParams(0, px(56f), 1f))
        col.addView(row, LinearLayout.LayoutParams(-1, -2))
        addView(col, LayoutParams(-1, -1))
        dev.austin.gamemaps.settings.padForSystemBars(col)
        setTheme(theme)
    }

    fun setTheme(t: MapTheme) {
        theme = t
        setBackgroundColor(t.hud.card or 0xFF000000.toInt())
        val tf = if (t.hud.serif) Typeface.SERIF else Typeface.SANS_SERIF
        listOf(label, instruction, toTurn, arrival).forEach { it.setTextColor(t.hud.text); it.typeface = Typeface.create(tf, Typeface.BOLD) }
        listOf(left, speed).forEach { it.typeface = Typeface.create(tf, Typeface.NORMAL) }
        label.setTextColor(t.accent)
        toTurn.setTextColor(t.accent)
        left.setTextColor(t.hud.hint); speed.setTextColor(t.hud.hint)
        card.background = GradientDrawable().apply {
            cornerRadius = px(t.hud.radiusDp).toFloat()
            setColor(withAlpha(t.hud.text, 0x14))
            setStroke(px(t.hud.strokeDp.coerceAtLeast(1f)), withAlpha(t.accent, 0x99))
        }
        lanes.setTheme(t)
        styleButton(endBtn, 0xFFD32F2F.toInt(), 0xFFFFFFFF.toInt())
        styleButton(mapBtn, withAlpha(t.hud.text, 0x22), t.hud.text)
        refresh()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }

    private fun refresh() {
        if (visibility != VISIBLE) return
        val routing = NavState.route.value != null
        val trip = NavState.liveTrip()
        label.text = if (routing) "ANDROID AUTO  ·  TO ${(NavState.destinationName ?: "DESTINATION").uppercase(Locale.US)}"
        else "ANDROID AUTO CONNECTED"
        instruction.text = NavState.instruction.value ?: if (routing) "Continue" else "Free drive"
        toTurn.text = NavState.distanceToNext.value?.let(::formatDistance)
            ?: if (routing) "" else "Pick a place on the car screen"
        toTurn.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (NavState.distanceToNext.value != null) 46f else 20f)
        val l = NavState.lanes.value
        lanes.setLanes(l); lanes.visibility = if (l != null) VISIBLE else GONE
        if (trip != null) {
            arrival.text = "Arrive ${SimpleDateFormat("h:mm a", Locale.US).format(Date(trip.arrivalEpochMs))}"
            val mins = Math.round(trip.remainingS / 60.0).toInt()
            val time = if (mins >= 60) "${mins / 60} h ${mins % 60} min" else "$mins min"
            val delay = (trip.trafficDelayS / 60).toInt()
            left.text = listOfNotNull("$time left", formatDistance(trip.remainingM),
                if (delay >= 1) "+$delay min traffic" else null).joinToString("  ·  ")
            arrival.visibility = VISIBLE; left.visibility = VISIBLE
        } else {
            arrival.visibility = GONE; left.visibility = GONE
        }
        val loc = NavState.location.value
        val unit = if (Settings.metric.value) "km/h" else "mph"
        speed.text = if (loc == null) "Waiting for GPS…" else buildString {
            append("${displaySpeed(if (loc.hasSpeed()) loc.speed.toDouble() else 0.0)} $unit")
            NavState.speedLimitKmh.value?.let { append("  ·  limit ${displayLimit(it)}") }
        }
        endBtn.visibility = if (routing) VISIBLE else GONE
    }

    private fun text(sp: Float, bold: Boolean = false) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun space(dp: Float) = View(context).apply { layoutParams = LinearLayout.LayoutParams(1, px(dp)) }

    private fun button(t: String, click: () -> Unit) = TextView(context).apply {
        text = t
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setTypeface(typeface, Typeface.BOLD)
        setOnClickListener { click() }
    }

    private fun styleButton(b: TextView, bg: Int, fg: Int) {
        b.setTextColor(fg)
        b.background = GradientDrawable().apply { cornerRadius = px(28f).toFloat(); setColor(bg) }
    }
}
