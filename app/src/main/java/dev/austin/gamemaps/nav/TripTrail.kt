package dev.austin.gamemaps.nav

import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.geojson.Point

/** One recorded spot of a drive. */
data class TrailPoint(val lat: Double, val lon: Double, val speedMs: Double) {
    val point: Point get() = Point.fromLngLat(lon, lat)
}

/**
 * Records where a trip actually went and how fast, for the replay. Long drives thin themselves out,
 * so a whole day of driving stays small. Plain Kotlin so it's unit-tested.
 */
class TripTrail(private val maxPoints: Int = 3000) {
    private val pts = ArrayList<TrailPoint>()
    /** Meters between recorded spots; doubles each time the list fills up. */
    private var everyM = 15.0
    private var top: TrailPoint? = null

    val size: Int get() = pts.size
    val points: List<TrailPoint> get() = pts.toList()

    fun add(lat: Double, lon: Double, speedMs: Double) {
        val p = TrailPoint(lat, lon, speedMs)
        if (speedMs > (top?.speedMs ?: 0.0)) top = p
        val last = pts.lastOrNull()
        if (last != null && Geo.distance(last.lat, last.lon, lat, lon) < everyM) return
        pts += p
        if (pts.size > maxPoints) {
            val kept = pts.filterIndexed { i, _ -> i % 2 == 0 }
            pts.clear(); pts += kept
            everyM *= 2
        }
    }

    /** The finished drive, or null when it was too short to be worth watching. */
    fun finish(summary: TripSummary, endedAt: Long): Replay? {
        val length = pts.zipWithNext { a, b -> Geo.distance(a.lat, a.lon, b.lat, b.lon) }.sum()
        if (pts.size < 10 || length < 400) return null
        return Replay(endedAt, summary.destination, summary.durationMs, summary.distanceM, points, top)
    }
}

/** A finished drive, ready to play back on the map. */
class Replay(
    val endedAt: Long, val destination: String?, val durationMs: Long, val distanceM: Double,
    val points: List<TrailPoint>, val top: TrailPoint?,
) {
    /** Meters from the start to each point. */
    val cumM: DoubleArray by lazy {
        DoubleArray(points.size).also { for (i in 1 until it.size) it[i] = it[i - 1] + points[i].let { b -> points[i - 1].let { a -> Geo.distance(a.lat, a.lon, b.lat, b.lon) } } }
    }
    val lengthM: Double get() = cumM.last()

    /** How far along the drive the top speed was reached. */
    val topAtM: Double? by lazy {
        val t = top ?: return@lazy null
        points.indices.minByOrNull { Geo.distance(points[it].lat, points[it].lon, t.lat, t.lon) + kotlin.math.abs(points[it].speedMs - t.speedMs) }
            ?.let { cumM[it] }
    }

    fun toJson(): String = JSONObject()
        .put("t", endedAt).put("d", destination ?: "").put("ms", durationMs).put("m", distanceM)
        .put("top", top?.let { row(it) } ?: JSONObject.NULL)
        .put("p", JSONArray().also { a -> points.forEach { a.put(row(it)) } })
        .toString()

    companion object {
        /** ~1 m and 0.1 m/s are plenty for drawing, and keep the file small. */
        private fun row(p: TrailPoint) = JSONArray()
            .put(Math.round(p.lat * 1e5) / 1e5).put(Math.round(p.lon * 1e5) / 1e5).put(Math.round(p.speedMs * 10) / 10.0)

        private fun JSONArray.point() = TrailPoint(getDouble(0), getDouble(1), getDouble(2))

        fun fromJson(s: String): Replay {
            val o = JSONObject(s)
            val a = o.getJSONArray("p")
            return Replay(
                o.getLong("t"), o.optString("d").ifBlank { null }, o.getLong("ms"), o.getDouble("m"),
                (0 until a.length()).map { a.getJSONArray(it).point() }, o.optJSONArray("top")?.point(),
            )
        }
    }
}
