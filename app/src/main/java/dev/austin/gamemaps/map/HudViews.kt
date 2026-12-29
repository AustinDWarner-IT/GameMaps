package dev.austin.gamemaps.map

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.OvershootInterpolator
import dev.austin.gamemaps.nav.LaneInfo
import dev.austin.gamemaps.nav.TimeLeft
import dev.austin.gamemaps.nav.TrafficLevel
import dev.austin.gamemaps.nav.formatDistance
import dev.austin.gamemaps.nav.displayLimit
import dev.austin.gamemaps.nav.displaySpeed
import dev.austin.gamemaps.settings.Settings
import kotlin.math.cos
import kotlin.math.sin

private fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)

/** Sign colors per theme: road-sign white, inked parchment, or gold-on-slate. */
private fun signColors(t: MapTheme): Pair<Int, Int> = when (t) {
    MapTheme.CITY -> 0xFFF7F7F7.toInt() to 0xFF111111.toInt()
    MapTheme.FRONTIER -> 0xFFEFE1BF.toInt() to 0xFF2B1D10.toInt()
    MapTheme.NORDIC -> 0xFF1A1D21.toInt() to 0xFFE8C14A.toInt()
    MapTheme.NEON -> 0xFF0A0B1F.toInt() to 0xFF3EF2FF.toInt()
    MapTheme.WASTELAND -> 0xFFE3C48A.toInt() to 0xFF231A12.toInt()
    MapTheme.TACTICAL -> 0xFF070D09.toInt() to 0xFF8FF0A0.toInt()
    MapTheme.SPACE -> 0xFF070D1A.toInt() to 0xFF8FD0FF.toInt()
    MapTheme.SAMURAI -> 0xFFFBF6EA.toInt() to 0xFF1D1A17.toInt()
}

private fun faceFor(t: MapTheme, style: Int = Typeface.BOLD) =
    Typeface.create(if (t.hud.serif) Typeface.SERIF else Typeface.SANS_SERIF, style)

/**
 * Speedometer with the posted limit beside it. The number turns red (with a pop) once you're
 * 5+ over the limit.
 */
class SpeedView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val dp = resources.displayMetrics.density
    private var theme = MapTheme.current
    private var speed: Int? = null
    private var limit: Int? = null
    private var over = false

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setTheme(t: MapTheme) { theme = t; invalidate() }

    /** [speedMs] in m/s (null hides the number); [limitKmh] null hides the sign. */
    fun update(speedMs: Double?, limitKmh: Int?) {
        val s = speedMs?.let { displaySpeed(it.coerceAtLeast(0.0)) }
        val l = limitKmh?.let(::displayLimit)
        val nowOver = s != null && l != null && s >= l + 5
        if (nowOver && !over) {
            scaleX = 1.25f; scaleY = 1.25f
            animate().scaleX(1f).scaleY(1f).setDuration(380).setInterpolator(OvershootInterpolator(3f)).start()
        }
        if (s == speed && l == limit && nowOver == over) return
        speed = s; limit = l; over = nowOver
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension((150 * dp).toInt(), (76 * dp).toInt())

    override fun onDraw(c: Canvas) {
        val h = theme.hud
        val cy = height / 2f
        // Soft disc of card color so the number reads over any map.
        p.style = Paint.Style.FILL
        p.shader = android.graphics.RadialGradient(
            38 * dp, cy, 40 * dp, intArrayOf(withAlpha(h.card, 0xE0), withAlpha(h.card, 0x00)),
            floatArrayOf(0.55f, 1f), android.graphics.Shader.TileMode.CLAMP,
        )
        c.drawCircle(38 * dp, cy, 40 * dp, p)
        p.shader = null

        speed?.let { s ->
            val red = 0xFFFF4D4D.toInt()
            p.typeface = faceFor(theme)
            p.textAlign = Paint.Align.CENTER
            p.textSize = 34 * dp
            p.color = if (over) red else h.text
            p.setShadowLayer(if (over) 10 * dp else 4 * dp, 0f, 1 * dp,
                if (over) withAlpha(red, 0xC0) else if (Color.luminance(h.text) > 0.5f) 0xC0000000.toInt() else 0xC0F3E7C9.toInt())
            c.drawText(s.toString(), 38 * dp, cy + 8 * dp, p)
            p.clearShadowLayer()
            p.textSize = 10.5f * dp
            p.letterSpacing = 0.15f
            p.color = if (over) red else h.hint
            c.drawText(if (Settings.metric.value) "KM/H" else "MPH", 38 * dp, cy + 22 * dp, p)
            p.letterSpacing = 0f
        }

        limit?.let { l -> drawSign(c, 80 * dp, cy, l) }
    }

    private fun drawSign(c: Canvas, left: Float, cy: Float, l: Int) {
        val (bg, ink) = signColors(theme)
        p.typeface = faceFor(theme)
        p.textAlign = Paint.Align.CENTER
        if (Settings.metric.value) {
            // Round European-style sign: red ring.
            val r = 26 * dp; val cx = left + r
            p.style = Paint.Style.FILL; p.color = bg; c.drawCircle(cx, cy, r, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 5 * dp
            p.color = if (theme == MapTheme.CITY || theme == MapTheme.FRONTIER || theme == MapTheme.WASTELAND || theme == MapTheme.SAMURAI)
                0xFFD32F2F.toInt() else ink
            c.drawCircle(cx, cy, r - 2.5f * dp, p)
            p.style = Paint.Style.FILL; p.color = ink; p.textSize = 20 * dp
            c.drawText(l.toString(), cx, cy + 7 * dp, p)
        } else {
            // US-style "SPEED LIMIT" plate.
            val w = 48 * dp; val hgt = 62 * dp
            val rect = RectF(left, cy - hgt / 2, left + w, cy + hgt / 2)
            p.style = Paint.Style.FILL; p.color = bg; c.drawRoundRect(rect, 6 * dp, 6 * dp, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 2 * dp; p.color = ink
            rect.inset(3 * dp, 3 * dp); c.drawRoundRect(rect, 4 * dp, 4 * dp, p)
            p.style = Paint.Style.FILL
            p.textSize = 8 * dp
            c.drawText("SPEED", left + w / 2, cy - 17 * dp, p)
            c.drawText("LIMIT", left + w / 2, cy - 8 * dp, p)
            p.textSize = 24 * dp
            c.drawText(l.toString(), left + w / 2, cy + 20 * dp, p)
        }
    }
}

/**
 * Time left on the drive (truck screen), filled green, yellow or red by the traffic still ahead.
 * Without live traffic it stays in the theme's own colors rather than claiming the road is clear.
 */
class TimeLeftView(ctx: Context) : View(ctx) {
    private val dp = resources.displayMetrics.density
    private var theme = MapTheme.current
    private var time = ""
    private var dist = ""
    private var traffic = TrafficLevel.UNKNOWN
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    fun setTheme(t: MapTheme) { theme = t; requestLayout(); invalidate() }

    fun update(t: TimeLeft?) {
        t ?: return
        val newTime = TimeLeft.format(t.minutes); val newDist = "${formatDistance(t.distanceM)} left"
        if (newTime == time && newDist == dist && t.traffic == traffic) return
        time = newTime; dist = newDist; traffic = t.traffic
        contentDescription = "$time, $dist"
        requestLayout(); invalidate()
    }

    private fun big() { p.typeface = faceFor(theme); p.textSize = 28 * dp }
    private fun small() { p.typeface = faceFor(theme); p.textSize = 13 * dp }

    override fun onMeasure(w: Int, h: Int) {
        big(); val a = p.measureText(time)
        small(); val b = p.measureText(dist)
        setMeasuredDimension((maxOf(a, b, 70 * dp) + 28 * dp).toInt(), (62 * dp).toInt())
    }

    override fun onDraw(c: Canvas) {
        val (fill, ink) = when (traffic) {
            TrafficLevel.CLEAR -> 0xFF1B8A45.toInt() to Color.WHITE
            TrafficLevel.SLOW -> 0xFFFFC928.toInt() to 0xFF1A1A1A.toInt()
            TrafficLevel.HEAVY -> 0xFFD32F2F.toInt() to Color.WHITE
            TrafficLevel.UNKNOWN -> withAlpha(theme.hud.card, 0xE6) to theme.hud.text
        }
        val r = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val round = theme.hud.radiusDp.coerceIn(4f, 16f) * dp
        p.color = fill
        c.drawRoundRect(r, round, round, p)
        p.color = ink
        big(); c.drawText(time, width / 2f, 32 * dp, p)
        small(); c.drawText(dist, width / 2f, 51 * dp, p)
    }
}

/** Lane arrows for the next junction: lanes to use glow in the theme accent, the rest dim. */
class LanesView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val dp = resources.displayMetrics.density
    private var theme = MapTheme.current
    private var lanes: List<LaneInfo> = emptyList()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path()

    private val laneW get() = 38 * dp
    private val laneH get() = 46 * dp

    fun setTheme(t: MapTheme) { theme = t; invalidate() }

    fun setLanes(l: List<LaneInfo>?) {
        val next = l.orEmpty().take(8)
        if (next == lanes) return
        lanes = next
        requestLayout(); invalidate()
    }

    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension(((lanes.size.coerceAtLeast(1)) * laneW + 12 * dp).toInt(), (laneH + 8 * dp).toInt())

    override fun onDraw(c: Canvas) {
        if (lanes.isEmpty()) return
        val h = theme.hud
        val top = 4 * dp
        // Rounded strip behind the lanes.
        p.style = Paint.Style.FILL
        p.color = withAlpha(h.card, 0xD8)
        c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), 10 * dp, 10 * dp, p)

        lanes.forEachIndexed { i, lane ->
            val x0 = 6 * dp + i * laneW
            if (i > 0) { // dashed divider
                p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f * dp; p.color = withAlpha(h.hint, 0x90)
                var y = top + 4 * dp
                while (y < top + laneH - 4 * dp) { c.drawLine(x0, y, x0, y + 5 * dp, p); y += 9 * dp }
            }
            val cx = x0 + laneW / 2
            val good = lane.follow != null
            // Draw unused arrows first, then the one to follow on top.
            val dirs = lane.directions.ifEmpty { listOf("STRAIGHT") }
            dirs.sortedBy { it == lane.follow }.forEach { d ->
                val active = good && d == lane.follow
                p.color = if (active) theme.accent else withAlpha(h.text, if (good) 0x70 else 0x45)
                arrow(c, cx, top + laneH - 5 * dp, angleOf(d), active)
            }
        }
    }

    private fun angleOf(d: String): Float = when (d) {
        "STRAIGHT" -> 0f
        "SLIGHT_RIGHT" -> 45f; "RIGHT" -> 90f; "SHARP_RIGHT" -> 135f
        "SLIGHT_LEFT" -> -45f; "LEFT" -> -90f; "SHARP_LEFT" -> -135f
        "U_TURN_LEFT" -> -180f; "U_TURN_RIGHT" -> 180f
        else -> 0f
    }

    /** Stem up from the bottom, then bend toward [angle] (0 = straight, +90 = right) with a head. */
    private fun arrow(c: Canvas, cx: Float, bottom: Float, angle: Float, bold: Boolean) {
        p.style = Paint.Style.STROKE
        p.strokeWidth = (if (bold) 4f else 3f) * dp
        val stemTop = bottom - 18 * dp
        path.reset()
        path.moveTo(cx, bottom)
        path.lineTo(cx, stemTop)
        val tipX: Float; val tipY: Float; val headAngle: Float
        if (kotlin.math.abs(angle) >= 180f) {
            // U-turn: hook over and come back down.
            val side = if (angle > 0) 1 else -1
            path.cubicTo(cx, stemTop - 12 * dp, cx + side * 12 * dp, stemTop - 12 * dp, cx + side * 12 * dp, stemTop + 2 * dp)
            tipX = cx + side * 12 * dp; tipY = stemTop + 4 * dp; headAngle = 180f
        } else {
            val a = Math.toRadians(angle.toDouble())
            val len = 14 * dp
            tipX = cx + (sin(a) * len).toFloat(); tipY = stemTop - (cos(a) * len).toFloat()
            path.lineTo(tipX, tipY); headAngle = angle
        }
        c.drawPath(path, p)
        // Arrow head: two short strokes back from the tip.
        val back = Math.toRadians(headAngle.toDouble() + 180)
        for (spread in listOf(-35.0, 35.0)) {
            val b = back + Math.toRadians(spread)
            c.drawLine(tipX, tipY, tipX + (sin(b) * 7 * dp).toFloat(), tipY - (cos(b) * 7 * dp).toFloat(), p)
        }
    }
}
