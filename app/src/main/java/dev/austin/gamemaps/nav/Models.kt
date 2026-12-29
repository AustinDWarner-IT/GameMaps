package dev.austin.gamemaps.nav

import dev.austin.gamemaps.settings.Settings
import org.maplibre.geojson.Point
import java.util.Locale
import kotlin.math.roundToInt

data class NavStep(val text: String, val location: Point)

/** Posted limit for route points [start, end] (TomTom only). */
data class SpeedSection(val start: Int, val end: Int, val kmh: Int)

/** One lane at a junction: arrows painted on it, and the one to follow if it's a good lane. */
data class LaneInfo(val directions: List<String>, val follow: String?)

/** Slowdown on the route: JAM, ROAD_WORK, ROAD_CLOSURE or OTHER (TomTom only). */
data class TrafficSection(val start: Int, val end: Int, val category: String, val delayS: Int, val magnitude: Int)

/** Live numbers for the ride dashboard. */
data class TripLive(
    val destination: String?,
    val elapsedMs: Long,
    val drivenM: Double,
    val topSpeedMs: Double,
    val speedMs: Double,
    val remainingM: Double,
    val remainingS: Double,
    val arrivalEpochMs: Long,
    val trafficDelayS: Double,
    val stops: List<Place>,
    /** 0..1 along the route. */
    val progress: Float,
    /** License plate cameras (null while loading, or when turned off). */
    val cameras: CameraCount? = null,
    /** "Heavy rain in 40 min  ·  61° when you arrive" (null while loading, or when turned off). */
    val weather: String? = null,
) {
    val avgSpeedMs: Double get() = if (elapsedMs > 0) drivenM / (elapsedMs / 1000.0) else 0.0
}

/** One finished drive. */
data class TripSummary(
    val destination: String?, val durationMs: Long, val distanceM: Double, val topSpeedMs: Double,
    /** License plate cameras passed (null when turned off or not loaded). */
    val cameras: Int? = null,
    /** When it ended: also the name of its replay (0 = still driving). */
    val endedAt: Long = 0,
    /** Stops made on the way. */
    val stops: Int = 0,
) {
    val avgSpeedMs: Double get() = if (durationMs > 0) distanceM / (durationMs / 1000.0) else 0.0
}

/** Lane layout for route points [start, end] (TomTom only). */
data class LaneSection(val start: Int, val end: Int, val lanes: List<LaneInfo>)

data class Route(
    val points: List<Point>,
    val steps: List<NavStep>,
    val distanceM: Double,
    val durationS: Double,
    /** Extra time due to current traffic (TomTom only; 0 for OSRM). */
    val trafficDelayS: Double = 0.0,
    val speedLimits: List<SpeedSection> = emptyList(),
    val lanes: List<LaneSection> = emptyList(),
    val traffic: List<TrafficSection> = emptyList(),
    /** Main roads it takes, e.g. "I-75" or "Main St" (for telling route choices apart). */
    val via: String? = null,
) {
    /** Meters from the start of the route to each point. */
    val cumulativeM: DoubleArray by lazy {
        val out = DoubleArray(points.size)
        for (i in 1 until points.size) out[i] = out[i - 1] + SearchClient.distance(points[i - 1], points[i])
        out
    }
}

/** Speed for display: mph or km/h depending on settings. */
fun displaySpeed(metersPerSecond: Double): Int =
    (if (Settings.metric.value) metersPerSecond * 3.6 else metersPerSecond * 2.236936).roundToInt()

/** A km/h limit in the display unit; US limits are whole 5 mph steps. */
fun displayLimit(kmh: Int): Int =
    if (Settings.metric.value) kmh else ((kmh / 1.609344) / 5.0).roundToInt() * 5

/**
 * Imperial: feet under 0.1 mi, otherwise tenths of a mile.
 * Metric: meters (rounded to 10) under 1 km, otherwise tenths of a km.
 */
fun formatDistance(meters: Double): String {
    if (Settings.metric.value) {
        return if (meters < 1000) "${((meters / 10).roundToInt() * 10).coerceAtLeast(10)} m"
        else String.format(Locale.US, "%.1f km", meters / 1000)
    }
    val miles = meters / 1609.344
    return if (miles < 0.1) {
        val feet = (meters * 3.28084 / 50.0).roundToInt() * 50
        "${feet.coerceAtLeast(50)} ft"
    } else {
        String.format(Locale.US, "%.1f mi", miles)
    }
}

/** Same as [formatDistance] but with words a TTS engine reads naturally. */
fun spokenDistance(meters: Double): String {
    if (Settings.metric.value) {
        return if (meters < 1000) "${((meters / 50).roundToInt() * 50).coerceAtLeast(50)} meters"
        else String.format(Locale.US, "%.1f kilometers", meters / 1000)
    }
    val miles = meters / 1609.344
    return when {
        miles < 0.1 -> "${((meters * 3.28084 / 100.0).roundToInt() * 100).coerceAtLeast(100)} feet"
        miles in 0.2..0.3 -> "a quarter mile"
        miles in 0.45..0.55 -> "half a mile"
        miles in 0.95..1.05 -> "1 mile"
        else -> String.format(Locale.US, "%.1f miles", miles)
    }
}

/** Route choices to a place, shown before you start driving. [selected] indexes [routes]. */
data class RoutePreview(
    val place: Place, val routes: List<Route>, val selected: Int = 0,
    /** License plate cameras along each of [routes] (null until loaded, or when turned off). */
    val cameras: List<List<RouteCamera>>? = null,
    /** Forecast along each of [routes] that's been looked at so far, by index. */
    val weather: Map<Int, List<dev.austin.gamemaps.weather.WeatherAt>> = emptyMap(),
) {
    val route: Route get() = routes[selected]
}
