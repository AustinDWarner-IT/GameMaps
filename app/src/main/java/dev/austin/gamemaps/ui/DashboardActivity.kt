package dev.austin.gamemaps.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.austin.gamemaps.nav.Cameras
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Replays
import dev.austin.gamemaps.nav.Stats
import dev.austin.gamemaps.nav.TripLive
import dev.austin.gamemaps.nav.displaySpeed
import dev.austin.gamemaps.nav.formatDistance
import dev.austin.gamemaps.settings.Settings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ride dashboard: live trip numbers while navigating, plus trip history and all-time totals. */
class DashboardActivity : ThemedScreen() {
    override val screenTitle = "Ride"
    override val screenSubtitle: String
        get() = NavState.liveTrip()?.destination?.let { "Heading to $it" } ?: "Trip history and totals"

    private val live = HashMap<String, TextView>()
    private var eta: TextView? = null
    private var etaSub: TextView? = null
    private var weather: TextView? = null
    private var progress: RouteProgressView? = null
    private var hadRoute = false

    private val unit get() = if (Settings.metric.value) "km/h" else "mph"

    override fun build() {
        live.clear(); eta = null; etaSub = null; weather = null; progress = null
        val t = NavState.liveTrip()
        hadRoute = t != null
        if (t != null) liveSection(t)

        header("All-time")
        val tot = card()
        tiles(tot, listOf(
            "distance" to formatDistance(Stats.meters),
            "trips" to Stats.trips.toString(),
            "drive time" to duration(Stats.driveMs),
            "top speed" to "${displaySpeed(Stats.topSpeedMs)} $unit",
        ), liveKeys = false)

        header("Recent trips")
        val hc = card()
        val hist = Stats.history
        if (hist.isEmpty()) row(hc, "No trips yet", "Finished drives show up here", icon = "🏁")
        val fmt = SimpleDateFormat("EEE MMM d · h:mm a", Locale.US)
        hist.take(15).forEachIndexed { i, trip ->
            if (i > 0) divider(hc)
            val replay = Replays.has(trip.endedAt)
            row(hc, trip.destination ?: "Trip",
                "${fmt.format(Date(trip.endedAt))}\n${duration(trip.durationMs)}  ·  ${formatDistance(trip.distanceM)}  ·  " +
                    "avg ${displaySpeed(trip.avgSpeedMs)}  ·  top ${displaySpeed(trip.topSpeedMs)} $unit",
                trailing = if (!replay) null else TextView(this).apply {
                    text = "▶"; textSize = 20f; setTextColor(accent); setPadding(px(10f), 0, px(6f), 0)
                    contentDescription = "Watch the drive"
                },
                icon = "🏁", onClick = if (!replay) null else ({ watch(trip.endedAt) }))
        }
        if (hist.isNotEmpty()) pills(hc, pill("Clear history") { Stats.clear(); banner("History cleared"); render(false) })
    }

    /** Back to the map, playing that drive. */
    private fun watch(endedAt: Long) {
        startActivity(android.content.Intent(this, dev.austin.gamemaps.MainActivity::class.java)
            .putExtra(dev.austin.gamemaps.MainActivity.EXTRA_REPLAY, endedAt)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    private fun liveSection(t: TripLive) {
        // Hero: arrival time, time/distance left, progress along the route.
        val hero = card()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(16f), px(14f), px(16f), px(16f))
        }
        col.addView(TextView(this).apply {
            text = "ARRIVING"; textSize = 12f; letterSpacing = 0.2f; setTextColor(muted); typeface = bold
        })
        eta = TextView(this).apply {
            textSize = 48f; typeface = bold; setTextColor(accent); letterSpacing = theme.hud.letterSpacing
            if (!isLight) setShadowLayer(14 * dp, 0f, 2 * dp, withAlpha(accent, 0x88))
        }
        col.addView(eta)
        etaSub = TextView(this).apply { textSize = 16f; typeface = bold; setTextColor(ink) }
        col.addView(etaSub)
        weather = TextView(this).apply { textSize = 14f; setTextColor(muted); setPadding(0, px(4f), 0, 0) }
        col.addView(weather)
        progress = RouteProgressView(this, accent, withAlpha(ink, 0x2A), ink).also {
            col.addView(it, LinearLayout.LayoutParams(-1, px(34f)).apply { topMargin = px(14f) })
        }
        hero.addView(col)
        lateinit var etaBtn: TextView
        etaBtn = pill("💬  Text ETA", strong = true) { EtaSheet.show(this, etaBtn) { m -> banner(m) } }
        pills(hero,
            etaBtn,
            pill("End route") { NavState.clear(); banner("Route ended"); render(false) },
        )

        header("Live")
        val lc = card()
        tiles(lc, listOf(
            "speed" to "", "average" to "", "top speed" to "", "driving for" to "",
            "driven" to "", "traffic" to "", "stops" to "", "time left" to "",
        ) + if (Settings.cameras.value && !NavState.walking) listOf("plate cameras passed" to "") else emptyList(), liveKeys = true)
        update(t, first = true)
    }

    /** Two-column grid of label/value tiles. */
    private fun tiles(into: LinearLayout, items: List<Pair<String, String>>, liveKeys: Boolean) {
        items.chunked(2).forEach { pair ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(px(4f), px(4f), px(4f), px(4f)) }
            pair.forEach { (label, value) ->
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(px(12f), px(10f), px(12f), px(10f))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(withAlpha(accent, 0x12)); cornerRadius = (theme.hud.radiusDp + 4f) * dp
                    }
                }
                tile.addView(TextView(this).apply {
                    text = label.uppercase(); textSize = 11f; letterSpacing = 0.16f; setTextColor(muted); typeface = bold
                })
                val v = TextView(this).apply {
                    text = value; textSize = 22f; typeface = bold; setTextColor(ink); maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                tile.addView(v)
                if (liveKeys) live[label] = v
                r.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(4f); marginEnd = px(4f) })
            }
            into.addView(r)
        }
    }

    private fun update(t: TripLive, first: Boolean = false) {
        eta?.text = SimpleDateFormat("h:mm a", Locale.US).format(Date(t.arrivalEpochMs))
        etaSub?.text = "${duration((t.remainingS * 1000).toLong())} left  ·  ${formatDistance(t.remainingM)}"
        weather?.apply { text = t.weather.orEmpty(); visibility = if (t.weather == null) View.GONE else View.VISIBLE }
        progress?.setProgress(t.progress, t.stops.size, animate = first)
        live["speed"]?.text = "${displaySpeed(t.speedMs)} $unit"
        live["average"]?.text = "${displaySpeed(t.avgSpeedMs)} $unit"
        live["top speed"]?.text = "${displaySpeed(t.topSpeedMs)} $unit"
        live["driving for"]?.text = duration(t.elapsedMs)
        live["driven"]?.text = formatDistance(t.drivenM)
        live["traffic"]?.text = if (t.trafficDelayS >= 60) "+${(t.trafficDelayS / 60).toInt()} min" else "Clear"
        live["stops"]?.text = t.stops.firstOrNull()?.let { "${t.stops.size} · ${it.name}" } ?: "None"
        live["plate cameras passed"]?.text = Cameras.progress(t.cameras)
        live["time left"]?.text = duration((t.remainingS * 1000).toLong())
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val t = NavState.liveTrip()
                    if ((t != null) != hadRoute) render(false)   // route started/ended
                    else if (t != null) update(t)
                    delay(1000)
                }
            }
        }
    }

    private fun duration(ms: Long): String {
        val m = (ms / 60_000).toInt()
        return when {
            m < 1 -> "<1 min"
            m < 60 -> "$m min"
            else -> "${m / 60} h ${m % 60} min"
        }
    }
}

/** Route progress: track, filled part in the accent, stop ticks, and a car dot. */
class RouteProgressView(ctx: Context, private val fill: Int, private val track: Int, private val ink: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shown = 0f
    private var stops = 0

    fun setProgress(f: Float, stops: Int, animate: Boolean) {
        this.stops = stops
        if (!animate) { shown = f; invalidate(); return }
        ValueAnimator.ofFloat(0f, f).apply {
            duration = 900; interpolator = DecelerateInterpolator(2f)
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val cy = height / 2f
        val l = 8 * d; val r = width - 8 * d
        val th = 6 * d
        p.color = track
        c.drawRoundRect(RectF(l, cy - th / 2, r, cy + th / 2), th, th, p)
        val x = l + (r - l) * shown
        p.color = fill
        c.drawRoundRect(RectF(l, cy - th / 2, x, cy + th / 2), th, th, p)
        // Stops spread over the rest of the route (positions are approximate).
        p.color = ink
        for (i in 1..stops) {
            val sx = x + (r - x) * i / (stops + 1f)
            c.drawCircle(sx, cy, 4.5f * d, p)
        }
        // Destination flag post and the car dot.
        c.drawRect(r - 1.5f * d, cy - 12 * d, r + 1.5f * d, cy + 4 * d, p)
        p.color = fill
        c.drawCircle(x, cy, 9 * d, p)
        p.color = 0xFFFFFFFF.toInt()
        c.drawCircle(x, cy, 4 * d, p)
    }
}
