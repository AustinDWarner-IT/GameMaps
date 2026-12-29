package dev.austin.gamemaps.map

import org.maplibre.geojson.Point
import kotlin.math.cos
import kotlin.math.hypot

/** Cuts the route being driven at the arrow, so the line always starts right under it. */
object RouteTrim {
    /** Farthest a fresh route's first point can be ahead of the arrow and still get joined to it. */
    const val JOIN_M = 80.0
    /** Nearest point in the search window farther than this: lost track (GPS jump, tunnel), search everything. */
    private const val LOST_M = 100.0

    /** Where the arrow sits on the line: on segment [segment]..[segment]+1, a fraction [t] along it. */
    data class Cut(val segment: Int, val t: Double, val point: Point, val distanceM: Double)

    /**
     * Nearest spot on [line] to [here]. [hint] is the last [Cut.segment]: the search stays near it
     * so a route that doubles back on itself can't jump to the other pass. -1 searches the whole line.
     */
    fun locate(line: List<Point>, here: Point, hint: Int = -1): Cut? {
        if (line.size < 2) return null
        val last = line.size - 1
        if (hint in 0 until last) {
            val c = nearest(line, here, (hint - 5).coerceAtLeast(0), (hint + 80).coerceAtMost(last))
            if (c.distanceM <= LOST_M) return c
        }
        return nearest(line, here, 0, last)
    }

    /** The line from the arrow onward. Fewer than 2 points means nothing is left to draw. */
    fun ahead(line: List<Point>, here: Point, cut: Cut): List<Point> {
        // You're behind the route's first point (a reroute or refresh began where the GPS was a moment
        // ago, or snapped onto the road ahead): bridge the short gap so the line still meets the arrow.
        if (cut.segment == 0 && cut.t <= 0.0 && cut.distanceM in 1.0..JOIN_M) return listOf(here) + line
        val rest = line.subList(cut.segment + 1, line.size)
        return if (cut.segment == line.size - 2 && cut.t >= 1.0) emptyList() else listOf(cut.point) + rest
    }

    /** The near piece reaches at least this far, and is cut a new end this far out. */
    const val NEAR_MIN_M = 600.0
    const val NEAR_M = 2500.0

    /**
     * Index where the near piece of the line ends. Keeps [current] while enough road is left before
     * it, so the long far piece is only redrawn now and then; -1 picks a fresh one.
     */
    fun split(cumM: DoubleArray, points: Int, cut: Cut?, current: Int): Int {
        val last = points - 1
        if (cumM.size != points) return last
        val at = if (cut == null) 0.0 else cumM[cut.segment] + cut.t * (cumM[cut.segment + 1] - cumM[cut.segment])
        if (current in 1..last) {
            val left = cumM[current] - at
            if (left <= NEAR_M * 2 && (left >= NEAR_MIN_M || (current == last && left >= 0))) return current
        }
        var i = (cut?.segment ?: 0) + 1
        while (i < last && cumM[i] - at < NEAR_M) i++
        return i
    }

    /** The first [meters] of [line] (for drawing a new route out from the car). */
    fun prefix(line: List<Point>, meters: Double): List<Point> {
        if (line.size < 2 || meters <= 0.0) return line.take(1)
        val out = mutableListOf(line[0])
        var left = meters
        for (i in 1 until line.size) {
            val a = line[i - 1]; val b = line[i]
            val kx = cos(Math.toRadians(a.latitude())) * 111_320.0
            val seg = hypot((b.longitude() - a.longitude()) * kx, (b.latitude() - a.latitude()) * 110_540.0)
            if (seg >= left) {
                val f = if (seg == 0.0) 0.0 else left / seg
                out += Point.fromLngLat(a.longitude() + f * (b.longitude() - a.longitude()), a.latitude() + f * (b.latitude() - a.latitude()))
                return out
            }
            out += b; left -= seg
        }
        return out
    }

    /** Length of [line] in meters. */
    fun lengthM(line: List<Point>): Double {
        var d = 0.0
        for (i in 1 until line.size) {
            val a = line[i - 1]; val b = line[i]
            val kx = cos(Math.toRadians(a.latitude())) * 111_320.0
            d += hypot((b.longitude() - a.longitude()) * kx, (b.latitude() - a.latitude()) * 110_540.0)
        }
        return d
    }

    /** Projects [here] onto segments [from, to) in flat meters around [here] (plenty accurate at this scale). */
    private fun nearest(line: List<Point>, here: Point, from: Int, to: Int): Cut {
        val kx = cos(Math.toRadians(here.latitude())) * 111_320.0
        val ky = 110_540.0
        var best: Cut? = null
        for (i in from until to) {
            val a = line[i]; val b = line[i + 1]
            val ax = (a.longitude() - here.longitude()) * kx; val ay = (a.latitude() - here.latitude()) * ky
            val dx = (b.longitude() - a.longitude()) * kx; val dy = (b.latitude() - a.latitude()) * ky
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val d = hypot(ax + t * dx, ay + t * dy)
            if (best == null || d < best.distanceM) {
                val p = Point.fromLngLat(
                    a.longitude() + t * (b.longitude() - a.longitude()),
                    a.latitude() + t * (b.latitude() - a.latitude()),
                )
                best = Cut(i, t, p, d)
            }
        }
        return best!!
    }
}
