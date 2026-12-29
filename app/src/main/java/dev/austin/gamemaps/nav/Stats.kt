package dev.austin.gamemaps.nav

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** All-time driving totals and recent trips, kept on the phone. */
object Stats {
    private lateinit var prefs: SharedPreferences
    private const val MAX_HISTORY = 50

    /** A finished trip in the history list. */
    data class Trip(val endedAt: Long, val destination: String?, val durationMs: Long, val distanceM: Double, val topSpeedMs: Double) {
        val avgSpeedMs: Double get() = if (durationMs > 0) distanceM / (durationMs / 1000.0) else 0.0
    }

    fun init(ctx: Context) { prefs = ctx.getSharedPreferences("stats", Context.MODE_PRIVATE) }

    val trips: Int get() = prefs.getInt("trips", 0)
    val meters: Double get() = prefs.getFloat("meters", 0f).toDouble()
    val topSpeedMs: Double get() = prefs.getFloat("top", 0f).toDouble()
    val driveMs: Long get() = prefs.getLong("ms", 0L)

    val history: List<Trip>
        get() = runCatching {
            val arr = JSONArray(prefs.getString("history", "[]"))
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Trip(o.getLong("t"), o.optString("d").ifBlank { null }, o.getLong("ms"), o.getDouble("m"), o.getDouble("top"))
            }
        }.getOrDefault(emptyList())

    fun record(t: TripSummary) {
        val entry = JSONObject().put("t", t.endedAt).put("d", t.destination ?: "")
            .put("ms", t.durationMs).put("m", t.distanceM).put("top", t.topSpeedMs)
        val arr = JSONArray().put(entry)
        history.take(MAX_HISTORY - 1).forEach {
            arr.put(JSONObject().put("t", it.endedAt).put("d", it.destination ?: "").put("ms", it.durationMs)
                .put("m", it.distanceM).put("top", it.topSpeedMs))
        }
        prefs.edit()
            .putInt("trips", trips + 1)
            .putFloat("meters", (meters + t.distanceM).toFloat())
            .putFloat("top", maxOf(topSpeedMs, t.topSpeedMs).toFloat())
            .putLong("ms", driveMs + t.durationMs)
            .putString("history", arr.toString())
            .apply()
    }

    /** Totals, history and the recorded drives. */
    fun clear() {
        prefs.edit().clear().apply()
        Replays.clear()
    }
}
