package dev.austin.gamemaps.weather

import android.os.SystemClock
import dev.austin.gamemaps.map.MapTheme
import dev.austin.gamemaps.nav.Geo
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Weather right where you are, from Open-Meteo (free, no key). */
data class Conditions(
    val tempC: Double,
    /** WMO weather code. */
    val code: Int,
    val cloudPct: Int,
    val windKmh: Double,
    /** Direction the wind blows FROM, degrees clockwise from north. */
    val windFromDeg: Double,
    val isDay: Boolean,
) {
    enum class Sky { CLEAR, CLOUDY, FOG, DRIZZLE, RAIN, SNOW, STORM }

    val sky: Sky get() = when (code) {
        0, 1 -> Sky.CLEAR
        45, 48 -> Sky.FOG
        in 51..57 -> Sky.DRIZZLE
        in 61..67, in 80..82 -> Sky.RAIN
        in 71..77, 85, 86 -> Sky.SNOW
        in 95..99 -> Sky.STORM
        else -> Sky.CLOUDY
    }

    /** How heavy the rain or snow is, 0..1 (0 = none falling). */
    val intensity: Float get() = when (code) {
        51, 56, 61, 66, 71, 77, 80, 85 -> 0.35f
        53, 63, 73, 81 -> 0.65f
        55, 57, 65, 67, 75, 82, 86, 95, 96, 99 -> 1f
        else -> 0f
    }

    val label: String get() = when (code) {
        0 -> if (isDay) "Clear" else "Clear night"
        1 -> "Mostly clear"
        2 -> "Partly cloudy"
        3 -> "Overcast"
        45, 48 -> "Fog"
        51, 53, 55 -> "Drizzle"
        56, 57 -> "Freezing drizzle"
        61 -> "Light rain"
        63 -> "Rain"
        65 -> "Heavy rain"
        66, 67 -> "Freezing rain"
        71 -> "Light snow"
        73 -> "Snow"
        75 -> "Heavy snow"
        77 -> "Snow grains"
        80, 81, 82 -> "Showers"
        85, 86 -> "Snow showers"
        95 -> "Thunderstorm"
        96, 99 -> "Storm and hail"
        else -> "Cloudy"
    }

    /** "28° · Light snow" in the user's units. */
    fun chip(metric: Boolean): String {
        val t = if (metric) tempC else tempC * 9 / 5 + 32
        return "${Math.round(t)}°  ·  ${label.uppercase(Locale.US)}"
    }
}

/**
 * Keeps [now] (local conditions) and [Clouds] (satellite cloud picture) fresh while a theme with
 * live weather is showing. Nothing is fetched otherwise.
 */
object Weather {
    private const val USER_AGENT = "GameMapsPersonal/0.1 (personal sideload)"
    private const val MAX_AGE_MS = 10 * 60_000L
    private const val RETRY_MS = 2 * 60_000L
    private const val MOVE_M = 8_000.0

    private val _now = MutableStateFlow<Conditions?>(null)
    val now: StateFlow<Conditions?> = _now

    /** The picked theme shows live weather and the user hasn't switched it off. */
    val enabled: Boolean get() = MapTheme.current.liveWeather && Settings.liveWeather.value

    private var lastAtMs = 0L
    private var lastTryMs = 0L
    private var lastLat = Double.NaN
    private var lastLon = Double.NaN
    private var busy = false

    fun start(scope: CoroutineScope) {
        scope.launch { NavState.location.collect { tick(scope) } }
        scope.launch { Settings.changed.collect { tick(scope) } }
        // Parked (no new fixes): still refresh every few minutes.
        scope.launch { while (true) { delay(60_000); tick(scope) } }
    }

    private fun tick(scope: CoroutineScope) {
        if (!enabled) return
        val loc = NavState.location.value ?: return
        val lat = loc.latitude; val lon = loc.longitude
        Clouds.maybeRefresh(scope, lat, lon)
        if (busy) return
        val now = SystemClock.elapsedRealtime()
        val moved = if (lastLat.isNaN()) Double.MAX_VALUE else Geo.distance(lastLat, lastLon, lat, lon)
        val stale = _now.value == null || now - lastAtMs > MAX_AGE_MS || moved > MOVE_M
        if (!stale || now - lastTryMs < RETRY_MS && _now.value != null) return
        if (_now.value == null && now - lastTryMs < 20_000) return
        busy = true; lastTryMs = now
        scope.launch {
            val c = runCatching { fetch(lat, lon) }.getOrNull()
            busy = false
            if (c != null) {
                _now.value = c
                lastAtMs = SystemClock.elapsedRealtime(); lastLat = lat; lastLon = lon
            }
        }
    }

    /** The forecast at each of [samples], for the time you'll be there. */
    suspend fun along(samples: List<RouteWeather.Sample>): List<WeatherAt> = withContext(Dispatchers.IO) {
        RouteWeather.parse(get(RouteWeather.url(samples, System.currentTimeMillis())), samples)
    }

    /** Coordinates are rounded to ~1 km before they leave the phone. */
    private suspend fun fetch(lat: Double, lon: Double): Conditions = withContext(Dispatchers.IO) {
        val url = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f" +
                "&current=temperature_2m,weather_code,cloud_cover,wind_speed_10m,wind_direction_10m,is_day",
            lat, lon,
        )
        val cur = JSONObject(get(url)).getJSONObject("current")
        Conditions(
            tempC = cur.getDouble("temperature_2m"),
            code = cur.getInt("weather_code"),
            cloudPct = cur.getInt("cloud_cover"),
            windKmh = cur.getDouble("wind_speed_10m"),
            windFromDeg = cur.getDouble("wind_direction_10m"),
            isDay = cur.getInt("is_day") == 1,
        )
    }

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
