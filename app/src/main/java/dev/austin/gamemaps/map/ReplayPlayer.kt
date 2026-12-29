package dev.austin.gamemaps.map

import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import dev.austin.gamemaps.nav.Replay
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.color
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.toColor
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** How a replay looks at each moment. Plain Kotlin so it's unit-tested. */
class ReplayPath(val replay: Replay) {
    /** A stretch of the drive in one color. */
    class Piece(val points: List<Point>, val startM: Double, val endM: Double, val color: String)

    private val fastest = (replay.top?.speedMs ?: replay.points.maxOf { it.speedMs }).coerceAtLeast(1.0)

    /** Up to ~80 pieces, colored by speed: enough to show it, few enough to redraw every frame. */
    val pieces: List<Piece> = run {
        val n = replay.points.size - 1
        val step = maxOf(1, (n + 79) / 80)
        (0 until n step step).map { a ->
            val b = minOf(a + step, n)
            val part = replay.points.subList(a, b + 1)
            Piece(part.map { it.point }, replay.cumM[a], replay.cumM[b], heat(part.map { it.speedMs }.average() / fastest))
        }
    }

    /** Where the dot is after [m] meters. */
    fun at(m: Double): Point {
        val cum = replay.cumM
        val i = cum.indexOfLast { it <= m }.coerceIn(0, cum.size - 2)
        val seg = cum[i + 1] - cum[i]
        val t = if (seg <= 0) 0.0 else ((m - cum[i]) / seg).coerceIn(0.0, 1.0)
        val a = replay.points[i]; val b = replay.points[i + 1]
        return Point.fromLngLat(a.lon + t * (b.lon - a.lon), a.lat + t * (b.lat - a.lat))
    }

    /** The drive up to [m] meters, as colored lines. */
    fun drawn(m: Double): List<Pair<List<Point>, String>> = pieces.takeWhile { it.startM < m }.map { p ->
        (if (p.endM <= m) p.points else RouteTrim.prefix(p.points, m - p.startM)) to p.color
    }.filter { it.first.size > 1 }

    companion object {
        /** Slow blue, through yellow, to red at your top speed. */
        fun heat(f: Double): String {
            val stops = listOf(0.0 to 0x3FA9E0, 0.45 to 0x35D08A, 0.7 to 0xFFD23F, 1.0 to 0xFF3B30)
            val x = f.coerceIn(0.0, 1.0)
            val i = stops.indexOfLast { it.first <= x }.coerceAtMost(stops.size - 2)
            val (fa, a) = stops[i]; val (fb, b) = stops[i + 1]
            val t = (x - fa) / (fb - fa)
            fun ch(shift: Int): Int { val p = (a shr shift) and 255; val q = (b shr shift) and 255; return (p + (q - p) * t).toInt() }
            return "#%02X%02X%02X".format(ch(16), ch(8), ch(0))
        }
    }
}

/** Plays a finished drive on the map: the line draws itself out colored by speed, and the top speed pops up where you hit it. */
class ReplayPlayer(private val style: Style, private val replay: Replay, theme: MapTheme, topLabel: String?) {
    private val path = ReplayPath(replay)
    private var anim: ValueAnimator? = null
    private var topShown = false

    init {
        remove(style)
        style.addSource(GeoJsonSource(LINE))
        style.addSource(GeoJsonSource(TOP))
        style.addSource(GeoJsonSource(HEAD))
        val card = theme.hud.card or 0xFF000000.toInt()
        style.addLayer(LineLayer("$LINE-casing", LINE).withProperties(
            lineColor(card), lineWidth(10f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
        style.addLayer(LineLayer(LINE, LINE).withProperties(
            lineColor(toColor(get("c"))), lineWidth(6f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
        style.addLayer(CircleLayer(TOP, TOP).withProperties(
            circleRadius(8f), circleColor(0xFFFF3B30.toInt()), circleStrokeColor(0xFFFFFFFF.toInt()), circleStrokeWidth(2.5f)))
        if (topLabel != null) style.addLayer(SymbolLayer("$TOP-label", TOP).withProperties(
            textField(topLabel), textFont(arrayOf("Noto Sans Bold")), textSize(17f), textOffset(arrayOf(0f, -1.6f)),
            textColor(color(theme.accent)), textHaloColor(card), textHaloWidth(3f), textAllowOverlap(true), textIgnorePlacement(true)))
        style.addLayer(CircleLayer(HEAD, HEAD).withProperties(
            circleRadius(7f), circleColor(0xFFFFFFFF.toInt()), circleStrokeColor(theme.accent), circleStrokeWidth(4f)))
    }

    fun play(onEnd: () -> Unit) {
        anim?.cancel()
        topShown = false
        source(TOP)?.setGeoJson(EMPTY)
        // Longer drives get a little longer, 4 to 9 s.
        val ms = (3500 + replay.lengthM / 1000 * 120).toLong().coerceIn(4000, 9000)
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            startDelay = 900 // while the map pulls back to show the whole drive
            interpolator = LinearInterpolator()
            addUpdateListener { a ->
                if (!style.isFullyLoaded) { a.cancel(); return@addUpdateListener }
                draw((a.animatedValue as Float) * replay.lengthM)
                if (a.animatedFraction >= 1f) onEnd()
            }
            start()
        }
    }

    private fun draw(m: Double) {
        source(LINE)?.setGeoJson(FeatureCollection.fromFeatures(path.drawn(m).map { (pts, c) ->
            Feature.fromGeometry(LineString.fromLngLats(pts)).apply { addStringProperty("c", c) }
        }))
        source(HEAD)?.setGeoJson(Feature.fromGeometry(path.at(m)))
        val top = replay.topAtM
        if (!topShown && top != null && m >= top) {
            topShown = true
            source(TOP)?.setGeoJson(Feature.fromGeometry(path.at(top)))
        }
    }

    fun stop() {
        anim?.cancel(); anim = null
        remove(style)
    }

    private fun source(id: String) = style.getSourceAs<GeoJsonSource>(id)

    private companion object {
        const val LINE = "replay"
        const val TOP = "replay-top"
        const val HEAD = "replay-head"
        val EMPTY: FeatureCollection = FeatureCollection.fromFeatures(emptyList())

        fun remove(s: Style) {
            if (!s.isFullyLoaded) return
            listOf(HEAD, "$TOP-label", TOP, LINE, "$LINE-casing").forEach { s.removeLayer(it) }
            listOf(HEAD, TOP, LINE).forEach { s.removeSource(it) }
        }
    }
}
