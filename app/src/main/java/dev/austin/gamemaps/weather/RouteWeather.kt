package dev.austin.gamemaps.weather

import dev.austin.gamemaps.map.RouteTrim
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.maplibre.geojson.Point
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Weather worth knowing about before you drive into it. */
enum class WeatherKind(val icon: String, val glyph: String, val label: String) {
    RAIN("wx-rain", "\uD83C\uDF27\uFE0F", "Rain"),
    HEAVY_RAIN("wx-heavy-rain", "\uD83C\uDF27\uFE0F", "Heavy rain"),
    STORM("wx-storm", "\u26C8\uFE0F", "Thunderstorms"),
    SNOW("wx-snow", "\u2744\uFE0F", "Snow"),
    ICE("wx-ice", "\uD83E\uDDCA", "Freezing rain"),
    FOG("wx-fog", "\uD83C\uDF2B\uFE0F", "Fog"),
}

/** The forecast for one spot on the route, at the time you'll be there. */
data class WeatherAt(
    val atM: Double, val point: Point, val etaMs: Long,
    /** WMO weather code. */
    val code: Int,
    val tempC: Double,
    /** Chance of rain or snow, percent (100 when the forecast doesn't say). */
    val chance: Int,
) {
    val kind: WeatherKind? get() = when (code) {
        45, 48 -> WeatherKind.FOG
        // Light drizzle isn't worth an icon.
        53, 55, 61, 63, 80, 81 -> WeatherKind.RAIN.takeIf { likely }
        65, 82 -> WeatherKind.HEAVY_RAIN.takeIf { likely }
        56, 57, 66, 67 -> WeatherKind.ICE.takeIf { likely }
        in 71..77, 85, 86 -> WeatherKind.SNOW.takeIf { likely }
        in 95..99 -> WeatherKind.STORM.takeIf { likely }
        else -> null
    }
    private val likely get() = chance >= 30
}

/** Where to ask about, what came back, and how to say it. Plain Kotlin so it's unit-tested. */
object RouteWeather {
    /** Forecasts are hourly: looking more often than this along the drive adds nothing. */
    private const val EVERY_S = 15 * 60.0
    private const val MAX_POINTS = 10

    data class Sample(val atM: Double, val point: Point, val etaMs: Long)

    /** Spots along the rest of the route (from [fromM]), evenly spread, ending at the destination. */
    fun samples(points: List<Point>, cumM: DoubleArray, durationS: Double, fromM: Double, nowMs: Long): List<Sample> {
        val total = cumM.lastOrNull() ?: return emptyList()
        if (points.size < 2 || cumM.size != points.size || total <= 0) return emptyList()
        val start = fromM.coerceIn(0.0, total)
        val leftS = durationS * (total - start) / total
        val n = (ceil(leftS / EVERY_S).toInt() + 1).coerceIn(2, MAX_POINTS)
        var i = 0
        return (0 until n).map { k ->
            val f = k / (n - 1.0)
            val at = start + (total - start) * f
            while (i < cumM.size - 2 && cumM[i + 1] < at) i++
            val seg = cumM[i + 1] - cumM[i]
            val t = if (seg <= 0) 0.0 else ((at - cumM[i]) / seg).coerceIn(0.0, 1.0)
            val a = points[i]; val b = points[i + 1]
            Sample(at, Point.fromLngLat(a.longitude() + t * (b.longitude() - a.longitude()), a.latitude() + t * (b.latitude() - a.latitude())),
                nowMs + (leftS * f * 1000).toLong())
        }
    }

    /** One request for every spot. Positions are rounded to about a kilometer before they leave the phone. */
    fun url(samples: List<Sample>, nowMs: Long): String {
        val hours = (ceil((samples.last().etaMs - nowMs) / 3_600_000.0).toInt() + 2).coerceIn(2, 48)
        fun list(f: (Point) -> Double) = samples.joinToString(",") { String.format(Locale.US, "%.2f", f(it.point)) }
        return "https://api.open-meteo.com/v1/forecast?latitude=${list { it.latitude() }}&longitude=${list { it.longitude() }}" +
            "&hourly=temperature_2m,weather_code,precipitation_probability&timeformat=unixtime&forecast_hours=$hours"
    }

    /** Reads the answer (a list, or a single object for one spot): the forecast hour nearest each arrival. */
    fun parse(body: String, samples: List<Sample>): List<WeatherAt> {
        val places = when (val v = JSONTokener(body).nextValue()) {
            is JSONArray -> (0 until v.length()).map { v.getJSONObject(it) }
            is JSONObject -> listOf(v)
            else -> emptyList()
        }
        if (places.size != samples.size) error("Unexpected forecast")
        return samples.zip(places).mapNotNull { (s, o) ->
            val h = o.getJSONObject("hourly")
            val times = h.getJSONArray("time")
            val i = (0 until times.length()).minByOrNull { abs(times.getLong(it) * 1000 - s.etaMs) } ?: return@mapNotNull null
            if (h.getJSONArray("weather_code").isNull(i) || h.getJSONArray("temperature_2m").isNull(i)) return@mapNotNull null
            val chance = h.optJSONArray("precipitation_probability")?.takeUnless { it.isNull(i) }?.getInt(i) ?: 100
            WeatherAt(s.atM, s.point, s.etaMs, h.getJSONArray("weather_code").getInt(i), h.getJSONArray("temperature_2m").getDouble(i), chance)
        }
    }

    /** The same forecast measured on a new route (reroute, traffic refresh); spots it no longer passes are dropped. */
    fun replace(list: List<WeatherAt>, points: List<Point>, cumM: DoubleArray): List<WeatherAt> = list.mapNotNull { w ->
        val cut = RouteTrim.locate(points, w.point) ?: return@mapNotNull null
        if (cut.distanceM > 3_000) null
        else w.copy(atM = cumM[cut.segment] + cut.t * (cumM[cut.segment + 1] - cumM[cut.segment]))
    }.sortedBy { it.atM }

    /** The ones to draw: a little ahead of [atM], so an icon never sits on top of your vehicle. */
    fun toDraw(list: List<WeatherAt>, atM: Double): List<WeatherAt> = list.filter { it.kind != null && it.atM > atM + 150 }

    /** What still matters [atM] meters along: everything ahead, plus the last spot passed (that's the weather now). */
    fun remaining(list: List<WeatherAt>, atM: Double): List<WeatherAt> =
        list.drop(list.indexOfLast { it.atM < atM }.coerceAtLeast(0))

    /** The first bad weather still ahead: where it starts, and the first clear spot after it (null = it lasts all the way). */
    private fun next(list: List<WeatherAt>): Pair<WeatherAt, WeatherAt?>? {
        val i = list.indexOfFirst { it.kind != null }
        if (i < 0) return null
        return list[i] to list.drop(i).firstOrNull { it.kind == null }
    }

    /** "Heavy rain in 40 min  ·  61° when you arrive" (null until there's a forecast). */
    fun headline(list: List<WeatherAt>, nowMs: Long, metric: Boolean): String? {
        val end = list.lastOrNull() ?: return null
        val n = next(list)
        val what = if (n == null) "Clear roads" else {
            val (from, until) = n
            val min = minutes(from.etaMs - nowMs)
            when {
                min >= 10 -> "${from.kind!!.label} in ${span(min)}"
                until != null -> "${from.kind!!.label} for the next ${span(minutes(until.etaMs - nowMs))}"
                else -> "${from.kind!!.label} all the way"
            }
        }
        val t = if (metric) end.tempC else end.tempC * 9 / 5 + 32
        return "$what  ·  ${t.roundToInt()}° when you arrive"
    }

    /** What to say out loud, or null when there's nothing to warn about. */
    fun spoken(list: List<WeatherAt>, nowMs: Long): String? {
        val (from, _) = next(list) ?: return null
        val min = minutes(from.etaMs - nowMs)
        val what = from.kind!!.label
        return if (min < 10) "Heads up: ${what.lowercase()} on your route right away"
        else "Heads up: ${what.lowercase()} in about ${words(min)}"
    }

    private fun minutes(ms: Long) = ((ms / 60_000.0 / 5).roundToInt() * 5).coerceAtLeast(0)
    private fun span(min: Int) = if (min < 60) "$min min" else if (min % 60 == 0) "${min / 60} h" else "${min / 60} h ${min % 60} min"
    private fun words(min: Int): String {
        val h = min / 60; val m = min % 60
        val hours = if (h == 1) "1 hour" else "$h hours"
        return if (h == 0) "$m minutes" else if (m == 0) hours else "$hours and $m minutes"
    }
}
