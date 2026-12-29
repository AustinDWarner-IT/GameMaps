package dev.austin.gamemaps.offline

import dev.austin.gamemaps.nav.Geo
import dev.austin.gamemaps.nav.NavStep
import dev.austin.gamemaps.nav.Route
import dev.austin.gamemaps.nav.SearchClient
import org.maplibre.geojson.Point
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Getting back on the route with no signal: the quickest drive over the saved streets from where you
 * are to any part of the route still ahead (or straight to its end), then the rest of the route as it
 * was. Plain Kotlin so it's unit-tested.
 */
object Rejoin {
    /** How close, and how nearly parallel, a street must be to count as the route itself. */
    private const val ON_ROUTE_M = 12.0
    private const val ON_ROUTE_DEG = 35.0

    /**
     * [heading]: the way you're driving, null when stopped. [fromIndex]: the last route point you had
     * reached. [limitIndex]: don't rejoin beyond this point (the next stop, or the end).
     * Null when the saved streets don't lead back.
     */
    fun route(g: RoadGraph, here: Point, heading: Double?, old: Route, fromIndex: Int, limitIndex: Int): Route? {
        val pts = old.points
        if (pts.size < 2 || g.edges.isEmpty()) return null
        val cum = old.cumulativeM
        val limit = limitIndex.coerceIn(1, pts.lastIndex); val from = fromIndex.coerceIn(0, limit - 1)
        val rx = DoubleArray(pts.size) { g.x(pts[it].longitude()) }; val ry = DoubleArray(pts.size) { g.y(pts[it].latitude()) }
        val pace = if (cum.last() > 0) old.durationS / cum.last() else 0.1
        fun left(atM: Double) = (cum.last() - atM) * pace

        // Route pieces ahead, by neighborhood.
        val grid = HashMap<Long, ArrayList<Int>>()
        fun key(x: Double, y: Double) = (Math.floor(x / CELL).toLong() shl 32) xor (Math.floor(y / CELL).toLong() and 0xffffffffL)
        for (i in from until limit) {
            val n = (hypot(rx[i + 1] - rx[i], ry[i + 1] - ry[i]) / (CELL / 2)).toInt() + 1
            var last = Long.MIN_VALUE
            for (k in 0..n) { val c = key(rx[i] + (rx[i + 1] - rx[i]) * k / n, ry[i] + (ry[i + 1] - ry[i]) * k / n); if (c != last) { grid.getOrPut(c) { ArrayList(4) } += i; last = c } }
        }
        /** Meters along the route here, if you'd be driving it the right way. */
        fun onRoute(x: Double, y: Double, dir: Double, notBefore: Double): Double? {
            var best = ON_ROUTE_M; var at: Double? = null
            for (dx in -1..1) for (dy in -1..1) grid[key(x + dx * CELL, y + dy * CELL)]?.forEach { i ->
                val ax = rx[i]; val ay = ry[i]; val ex = rx[i + 1] - ax; val ey = ry[i + 1] - ay; val l2 = ex * ex + ey * ey
                if (l2 == 0.0) return@forEach
                val t = (((x - ax) * ex + (y - ay) * ey) / l2).coerceIn(0.0, 1.0)
                val d = hypot(ax + t * ex - x, ay + t * ey - y)
                val m = cum[i] + t * (cum[i + 1] - cum[i])
                if (d < best && m >= notBefore && abs(RoadGraph.diff(dir, RoadGraph.bearing(ex, ey))) < ON_ROUTE_DEG) { best = d; at = m }
            }
            return at
        }
        /** Where you'd be on the route after driving [way] from [enterM], if all of it is the route. */
        fun rides(way: Int, enterM: Double): Double? {
            val len = g.edges[way shr 1].length
            var at = Double.NEGATIVE_INFINITY; var m = enterM
            while (true) {
                val (x, y, d) = g.atWay(way, m)
                at = onRoute(x, y, d, at - 1.0) ?: return null
                if (m >= len) return at
                m = minOf(m + 25.0, len)
            }
        }

        // The end itself, which is usually partway along a block.
        val goals = g.near(rx[limit], ry[limit], 40.0).let { n -> val d = n.minOfOrNull { it.off } ?: 0.0; n.filter { it.off < d + 3.0 } }.associate { it.way to it.m }

        val hx = g.x(here.longitude()); val hy = g.y(here.latitude())
        val close = g.near(hx, hy, 60.0)
            .filter { heading == null || abs(RoadGraph.diff(it.dir, heading)) < 50 }
        val nearest = close.minOfOrNull { it.off } ?: return null
        val starts = close.filter { it.off < nearest + 4.0 }.associate { it.way to (it.m to it.off / 5) }

        fun wayS(way: Int, m: Double) = g.edges[way shr 1].let { it.seconds * m / it.length }
        fun finish(way: Int, enterM: Double): Double? {
            goals[way]?.let { m -> if (m >= enterM - 1) return wayS(way, (m - enterM).coerceAtLeast(0.0)) + left(cum[limit]) }
            if (g.edges[way shr 1].length - enterM < 1) return null
            return rides(way, enterM)?.let { wayS(way, g.edges[way shr 1].length - enterM) + left(it) }
        }
        val found = g.search(starts, left(cum[limit]), ::finish) ?: return null

        // --- The new line: the streets back, then the old route from where they meet. ---
        val ways = found.ways
        val line = ArrayList<Point>(); val startOf = DoubleArray(ways.size)
        val last = ways.last()
        val lastEnter = if (ways.size == 1) starts.getValue(last).first else 0.0
        val goalM = goals[last]?.takeIf { it >= lastEnter - 1 }
        val joinM = if (goalM != null) cum[limit] else rides(last, lastEnter) ?: return null
        var length = 0.0
        fun put(p: Point) {
            val prev = line.lastOrNull()
            val d = if (prev == null) 0.0 else SearchClient.distance(prev, p)
            if (prev != null && d < 0.05) return
            length += d; line += p
        }
        ways.forEachIndexed { i, w ->
            startOf[i] = length
            val e = g.edges[w shr 1]
            val a = if (i == 0) starts.getValue(w).first else 0.0
            val b = if (i == ways.lastIndex && goalM != null) goalM.coerceAtLeast(a) else e.length
            fun spot(m: Double) = g.atWay(w, m).let { (x, y) -> Point.fromLngLat(g.lon(x), g.lat(y)) }
            put(spot(a))
            var m = 0.0
            val order = if (w and 1 == 0) e.xs.indices.toList() else e.xs.indices.reversed().toList()
            for (k in 1 until order.size) {
                m += hypot(e.xs[order[k]] - e.xs[order[k - 1]], e.ys[order[k]] - e.ys[order[k - 1]])
                if (m > a + 0.05 && m < b - 0.05) put(Point.fromLngLat(g.lon(e.xs[order[k]]), g.lat(e.ys[order[k]])))
            }
            put(spot(b))
        }
        val steps = ArrayList<NavStep>()
        steps += NavStep("Head out" + onto(g.edges[ways[0] shr 1].name), line[0])
        steps += steps(g, ways)

        // First route point beyond the meeting spot.
        val next = (0..pts.lastIndex).firstOrNull { cum[it] > joinM + 0.5 } ?: pts.size
        val shift = line.size - next
        for (i in next until pts.size) line += pts[i]
        // Turns still ahead, found in order along the old line.
        var i = from
        for (s in old.steps) {
            var best = i; var bestD = Double.MAX_VALUE
            for (k in i until pts.size) { val d = SearchClient.distance(pts[k], s.location); if (d < bestD) { bestD = d; best = k; if (d < 0.5) break } }
            if (bestD > 60) continue // already behind you
            i = best
            if (cum[best] > joinM + 5 || s === old.steps.last()) steps += s
        }

        fun <T> ahead(list: List<T>, start: (T) -> Int, end: (T) -> Int, move: (T, Int, Int) -> T) =
            list.filter { end(it) >= next && shift + end(it) > 0 }.map { move(it, maxOf(start(it), next - 1) + shift, end(it) + shift) }
        val driving = found.seconds - left(joinM)
        return Route(
            points = if (line.size < 2) line + line[0] else line, steps = steps,
            distanceM = length + cum.last() - joinM,
            durationS = driving.coerceAtLeast(0.0) + left(joinM),
            trafficDelayS = if (cum.last() > 0) old.trafficDelayS * (1 - joinM / cum.last()) else 0.0,
            speedLimits = ahead(old.speedLimits, { it.start }, { it.end }) { t, a, b -> t.copy(start = a, end = b) },
            lanes = ahead(old.lanes, { it.start }, { it.end }) { t, a, b -> t.copy(start = a, end = b) },
            traffic = ahead(old.traffic, { it.start }, { it.end }) { t, a, b -> t.copy(start = a, end = b) },
            via = old.via,
        )
    }

    private const val CELL = 40.0
    private fun onto(name: String?) = if (name.isNullOrBlank()) "" else " onto $name"

    /** What to say at each junction along [ways], in the same words the online router's steps use. */
    internal fun steps(g: RoadGraph, ways: List<Int>): List<NavStep> {
        class Turn(val angle: Double, val text: String?, val name: String?, val at: Point, val m: Double)
        val out = ArrayList<Turn>()
        var m = 0.0
        for (i in 0 until ways.size - 1) {
            val a = ways[i]; val b = ways[i + 1]
            val ea = g.edges[a shr 1]; val eb = g.edges[b shr 1]
            m += ea.length
            val others = g.exits(g.end(a)).filter { it != b && it != g.reverse(a) }
            val angle = g.turn(a, b)
            val (x, y) = g.atWay(b, 0.0)
            val at = Point.fromLngLat(g.lon(x), g.lat(y))
            // Ramps have no name: say the road they lead to.
            val name = eb.name ?: if (eb.road.ramp) ways.drop(i + 2).take(12).map { g.edges[it shr 1] }.firstOrNull { !it.road.ramp }?.name else null
            val side = if (angle < 0) "left" else "right"
            val fast = ea.road.cls == "motorway" || ea.road.cls == "trunk"
            val fork = others.filter { abs(g.turn(a, it)) < 45 && g.edges[it shr 1].road.cls != "service" }
            val text = when {
                b == g.reverse(a) || abs(angle) > 160 -> "Make a U-turn"
                !ea.road.ramp && eb.road.ramp && fast && abs(angle) < 45 -> "Take the exit"
                !ea.road.ramp && eb.road.ramp && abs(angle) < 35 -> "Take the ramp"
                ea.road.ramp && !eb.road.ramp && abs(angle) < 35 && eb.road.cls in setOf("motorway", "trunk") -> "Merge"
                others.isEmpty() && (abs(angle) < 50 || ea.name == eb.name) -> null // the road just bends
                abs(angle) > 135 -> "Sharp $side"
                abs(angle) > 55 -> "Turn $side"
                fork.isNotEmpty() && (ea.road.ramp || eb.road.ramp) -> // a split: which side of the other one you want
                    "Keep " + if (angle < fork.minBy { abs(g.turn(a, it) - angle) }.let { g.turn(a, it) }) "left" else "right"
                abs(angle) > 25 && others.any { abs(g.turn(a, it)) < abs(angle) } -> "Bear $side"
                else -> null
            }
            // Two halves of one turn (crossing a divided road): say it once.
            val prev = out.lastOrNull()
            if (prev != null && m - prev.m < 30 && text != null && prev.text != null && prev.angle * angle > 0 && abs(angle) > 25 && abs(prev.angle) > 25) {
                val sum = prev.angle + angle
                val word = if (abs(sum) > 150) "Make a U-turn" else if (abs(sum) > 135) "Sharp $side" else "Turn $side"
                out[out.lastIndex] = Turn(sum, word, name, prev.at, prev.m)
            } else if (text != null) out += Turn(angle, text, name, at, m)
        }
        return out.map { NavStep(it.text + onto(it.name), it.at) }
    }
}
