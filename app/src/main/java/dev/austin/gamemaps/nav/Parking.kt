package dev.austin.gamemaps.nav

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.maplibre.geojson.Point

/** Where the car was left. [auto] = saved for you (arrival / car disconnected) rather than by hand. */
data class ParkedSpot(val point: Point, val at: Long, val address: String = "", val auto: Boolean = true) {
    fun asPlace(from: Point? = null) =
        Place("Your car", address, point, from?.let { SearchClient.distance(it, point) })

    /** "just now", "25 min ago", "3 h ago", "2 days ago". */
    fun ago(now: Long = System.currentTimeMillis()): String {
        val m = ((now - at) / 60_000).toInt()
        return when {
            m < 2 -> "just now"
            m < 60 -> "$m min ago"
            m < 60 * 24 -> "${m / 60} h ${m % 60} min ago".replace(" 0 min", "")
            else -> "${m / (60 * 24)} days ago".replace("1 days", "1 day")
        }
    }
}

/**
 * Remember where I parked. Saved automatically when a drive ends (you arrive, or the phone
 * leaves Android Auto) or by hand from the menu; kept until you're back in the car.
 */
object Parking {
    private lateinit var prefs: SharedPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _spot = MutableStateFlow<ParkedSpot?>(null)
    val spot: StateFlow<ParkedSpot?> = _spot

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("parking", Context.MODE_PRIVATE)
        val lat = prefs.getString("lat", null)?.toDoubleOrNull()
        val lon = prefs.getString("lon", null)?.toDoubleOrNull()
        if (lat != null && lon != null) {
            _spot.value = ParkedSpot(
                Point.fromLngLat(lon, lat), prefs.getLong("at", 0L),
                prefs.getString("address", "") ?: "", prefs.getBoolean("auto", true),
            )
        }
    }

    fun save(point: Point, auto: Boolean) {
        val s = ParkedSpot(point, System.currentTimeMillis(), "", auto)
        _spot.value = s
        persist(s)
        // Fill in the street address when it comes back.
        scope.launch {
            val addr = try { SearchClient.reverse(point) } catch (_: Exception) { null } ?: return@launch
            if (_spot.value === s) s.copy(address = addr).let { _spot.value = it; persist(it) }
        }
    }

    fun clear() {
        if (_spot.value == null) return
        _spot.value = null
        prefs.edit().clear().apply()
    }

    private fun persist(s: ParkedSpot) = prefs.edit()
        .putString("lat", s.point.latitude().toString()).putString("lon", s.point.longitude().toString())
        .putLong("at", s.at).putString("address", s.address).putBoolean("auto", s.auto).apply()
}
