package dev.austin.gamemaps.nav

import org.maplibre.geojson.Point
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Street-scale geometry on lat/lng (local equirectangular: plenty accurate over a few km).
 * Shared by snapping, dead reckoning, off-route checks and the trail eater.
 */
object Geo {
    private const val M_PER_DEG_LAT = 110_540.0
    private const val M_PER_DEG_LON = 111_320.0

    fun distance(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val k = cos(Math.toRadians((aLat + bLat) / 2))
        return hypot((bLon - aLon) * k * M_PER_DEG_LON, (bLat - aLat) * M_PER_DEG_LAT)
    }

    fun distance(a: Point, b: Point) = distance(a.latitude(), a.longitude(), b.latitude(), b.longitude())

    /** Compass bearing a -> b in degrees, 0..360. */
    fun bearing(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val k = cos(Math.toRadians((aLat + bLat) / 2))
        val dx = (bLon - aLon) * k * M_PER_DEG_LON
        val dy = (bLat - aLat) * M_PER_DEG_LAT
        return norm(Math.toDegrees(atan2(dx, dy)))
    }

    fun bearing(a: Point, b: Point) = bearing(a.latitude(), a.longitude(), b.latitude(), b.longitude())

    /** Signed smallest difference a - b in degrees, -180..180. */
    fun angleDiff(a: Double, b: Double): Double = ((a - b + 540.0) % 360.0) - 180.0

    fun norm(deg: Double): Double = ((deg % 360.0) + 360.0) % 360.0

    /** Move [meters] from (lat, lon) toward [bearingDeg]. Returns (lat, lon). */
    fun offset(lat: Double, lon: Double, bearingDeg: Double, meters: Double): DoubleArray {
        val b = Math.toRadians(bearingDeg)
        val k = cos(Math.toRadians(lat)).coerceAtLeast(1e-6)
        return doubleArrayOf(
            lat + meters * cos(b) / M_PER_DEG_LAT,
            lon + meters * sin(b) / (M_PER_DEG_LON * k),
        )
    }

    /** Where a point falls on a polyline: nearest spot, which segment, how far along. */
    class Projection(
        val lat: Double, val lon: Double,
        /** Segment start index (point i -> i+1). */
        val index: Int,
        /** 0..1 along that segment. */
        val t: Double,
        /** Distance from the query point to the line, meters. */
        val distanceM: Double,
        /** Bearing of that segment. */
        val bearing: Double,
    )

    /** Nearest point on [line] between segment indices [from, to). */
    fun project(lat: Double, lon: Double, line: List<Point>, from: Int = 0, to: Int = line.size - 1): Projection? {
        if (line.size < 2) return null
        val a0 = from.coerceIn(0, line.size - 2)
        val b0 = to.coerceIn(a0 + 1, line.size - 1)
        val k = cos(Math.toRadians(lat))
        var best: Projection? = null
        for (i in a0 until b0) {
            val p = line[i]; val q = line[i + 1]
            val ax = (p.longitude() - lon) * k * M_PER_DEG_LON; val ay = (p.latitude() - lat) * M_PER_DEG_LAT
            val bx = (q.longitude() - lon) * k * M_PER_DEG_LON; val by = (q.latitude() - lat) * M_PER_DEG_LAT
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else ((-ax * dx - ay * dy) / len2).coerceIn(0.0, 1.0)
            val d = hypot(ax + t * dx, ay + t * dy)
            if (best == null || d < best.distanceM) {
                best = Projection(
                    p.latitude() + t * (q.latitude() - p.latitude()),
                    p.longitude() + t * (q.longitude() - p.longitude()),
                    i, t, d, bearing(p, q),
                )
            }
        }
        return best
    }

    /**
     * Where you are on a route that may double back on itself (turnarounds, U-turns, a return leg on
     * the parallel frontage road). Plain nearest-point picks whichever leg is closest and the vehicle
     * jumps to the wrong one. Here a segment also has to point the way you're driving (when moving),
     * and legs further along the route than where you were cost a little extra, so progress stays
     * continuous. [from] should be your last known segment.
     */
    fun projectDirected(
        lat: Double, lon: Double, line: List<Point>, from: Int, to: Int,
        heading: Double?, speed: Double,
    ): Projection? {
        if (line.size < 2) return null
        val a0 = from.coerceIn(0, line.size - 2)
        val b0 = to.coerceIn(a0 + 1, line.size - 1)
        val useHeading = heading != null && speed > 2.0
        var best: Projection? = null
        var bestScore = Double.MAX_VALUE
        var ahead = 0.0 // meters of route between [from] and this segment
        for (i in a0 until b0) {
            val p = project(lat, lon, line, i, i + 1) ?: continue
            var score = p.distanceM + ahead * 0.04
            if (useHeading) {
                val diff = kotlin.math.abs(angleDiff(heading!!, p.bearing))
                score += if (diff > 100) 120.0 else diff * 0.25
            }
            if (score < bestScore) { bestScore = score; best = p }
            ahead += distance(line[i], line[i + 1])
        }
        return best
    }

    /**
     * Walk [meters] forward along [line] from segment [index] at fraction [t].
     * Returns (lat, lon, bearing, newIndex, newT) or null past the end.
     */
    fun advance(line: List<Point>, index: Int, t: Double, meters: Double): DoubleArray? {
        var i = index; var frac = t; var left = meters
        while (i < line.size - 1) {
            val p = line[i]; val q = line[i + 1]
            val seg = distance(p, q)
            val remain = seg * (1 - frac)
            if (left <= remain || i == line.size - 2) {
                val f = if (seg == 0.0) 1.0 else (frac + left / seg).coerceAtMost(1.0)
                return doubleArrayOf(
                    p.latitude() + f * (q.latitude() - p.latitude()),
                    p.longitude() + f * (q.longitude() - p.longitude()),
                    bearing(p, q), i.toDouble(), f,
                )
            }
            left -= remain; frac = 0.0; i++
        }
        return null
    }
}
