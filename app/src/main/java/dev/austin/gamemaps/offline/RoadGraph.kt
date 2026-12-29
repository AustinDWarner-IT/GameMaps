package dev.austin.gamemaps.offline

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/**
 * The streets of a few map squares joined into a network you can drive through. The squares only
 * hold lines, so junctions are worked out here: roads connect where they touch on the same level,
 * and a bridge only connects at its ends. Plain Kotlin so it's unit-tested.
 *
 * Not in the squares, so not known here: "no left turn" signs, traffic, and real speed limits.
 */
class RoadGraph(tiles: List<RoadTile>) {
    private val lines = tiles.flatMap { it.roads }
    private val lat0 = lines.firstOrNull()?.lat?.get(0) ?: 0.0
    private val lon0 = lines.firstOrNull()?.lon?.get(0) ?: 0.0
    private val kx = cos(Math.toRadians(lat0)) * 111_320.0

    fun x(lon: Double) = (lon - lon0) * kx
    fun y(lat: Double) = (lat - lat0) * 110_540.0
    fun lon(x: Double) = lon0 + x / kx
    fun lat(y: Double) = lat0 + y / 110_540.0

    /** A stretch of road between two junctions. */
    class Edge(val road: RoadLine, val xs: DoubleArray, val ys: DoubleArray, val from: Int, val to: Int) {
        val length = (1 until xs.size).sumOf { hypot(xs[it] - xs[it - 1], ys[it] - ys[it - 1]) }
        var name: String? = null
        val seconds = length / speed(road)
    }

    val edges = ArrayList<Edge>()
    private val nodeX = ArrayList<Double>(); private val nodeY = ArrayList<Double>(); private val nodeLevel = ArrayList<Int>()
    /** Ways out of each junction. A "way" is edge * 2, plus 1 when driven against the line. */
    private val out = ArrayList<ArrayList<Int>>()
    private val nodeGrid = HashMap<Long, ArrayList<Int>>()
    private val edgeGrid = HashMap<Long, LinkedHashSet<Int>>()

    init { join(); nameStreets(tiles.flatMap { it.names }) }

    private fun cell(x: Double, y: Double, size: Double) =
        (Math.floor(x / size).toLong() shl 32) xor (Math.floor(y / size).toLong() and 0xffffffffL)

    private inline fun cells(ax: Double, ay: Double, bx: Double, by: Double, size: Double, pad: Double, f: (Long) -> Unit) {
        val x0 = Math.floor((minOf(ax, bx) - pad) / size).toLong(); val x1 = Math.floor((maxOf(ax, bx) + pad) / size).toLong()
        val y0 = Math.floor((minOf(ay, by) - pad) / size).toLong(); val y1 = Math.floor((maxOf(ay, by) + pad) / size).toLong()
        for (i in x0..x1) for (j in y0..y1) f((i shl 32) xor (j and 0xffffffffL))
    }

    private fun node(x: Double, y: Double, level: Int, end: Boolean): Int {
        cells(x, y, x, y, NODE_CELL, TOUCH_M) { c ->
            nodeGrid[c]?.forEach { n -> if (hypot(nodeX[n] - x, nodeY[n] - y) <= TOUCH_M && (end || nodeLevel[n] == level)) return n }
        }
        val n = nodeX.size
        nodeX += x; nodeY += y; nodeLevel += level; out += ArrayList<Int>(4)
        nodeGrid.getOrPut(cell(x, y, NODE_CELL)) { ArrayList(2) } += n
        return n
    }

    /** Finds where roads meet and cuts them there. */
    private fun join() {
        val xs = lines.map { l -> DoubleArray(l.lon.size) { x(l.lon[it]) } }
        val ys = lines.map { l -> DoubleArray(l.lat.size) { y(l.lat[it]) } }
        // A cut: how far along the line (piece number + 0..1), and the junction there.
        val cuts = lines.map { ArrayList<Pair<Double, Int>>() }
        val grid = HashMap<Long, ArrayList<Long>>()
        for (r in lines.indices) for (s in 0 until xs[r].size - 1)
            cells(xs[r][s], ys[r][s], xs[r][s + 1], ys[r][s + 1], GRID, TOUCH_M) { grid.getOrPut(it) { ArrayList(8) } += (r.toLong() shl 32) or s.toLong() }

        // Line ends first, joined to each other and to any road they stop at.
        for (r in lines.indices) for (last in listOf(false, true)) {
            val i = if (last) xs[r].size - 1 else 0
            val px = xs[r][i]; val py = ys[r][i]
            val n = node(px, py, lines[r].level, end = true)
            cuts[r] += i.toDouble() to n
            grid[cell(px, py, GRID)]?.forEach { k ->
                val o = (k ushr 32).toInt(); val s = k.toInt()
                if (o == r || lines[o].level != lines[r].level) return@forEach
                val t = along(px, py, xs[o][s], ys[o][s], xs[o][s + 1], ys[o][s + 1])
                val d = hypot(xs[o][s] + t * (xs[o][s + 1] - xs[o][s]) - px, ys[o][s] + t * (ys[o][s + 1] - ys[o][s]) - py)
                if (d <= TOUCH_M) cuts[o] += (s + t) to n
            }
        }
        // Then roads that cross mid-line on the same level.
        for (list in grid.values) for (i in list.indices) for (j in i + 1 until list.size) {
            val a = (list[i] ushr 32).toInt(); val b = (list[j] ushr 32).toInt()
            if (a == b || lines[a].level != lines[b].level) continue
            val s = list[i].toInt(); val u = list[j].toInt()
            val ax = xs[a][s]; val ay = ys[a][s]; val dx = xs[a][s + 1] - ax; val dy = ys[a][s + 1] - ay
            val bx = xs[b][u]; val by = ys[b][u]; val ex = xs[b][u + 1] - bx; val ey = ys[b][u + 1] - by
            val det = dx * ey - dy * ex
            if (abs(det) < 1e-6) continue
            val t = ((bx - ax) * ey - (by - ay) * ex) / det; val v = ((bx - ax) * dy - (by - ay) * dx) / det
            if (t < 0 || t > 1 || v < 0 || v > 1) continue
            val n = node(ax + t * dx, ay + t * dy, lines[a].level, end = false)
            cuts[a] += (s + t) to n; cuts[b] += (u + v) to n
        }

        for (r in lines.indices) {
            val c = cuts[r].sortedBy { it.first }
            var prev = c.first()
            for (k in 1 until c.size) {
                val cur = c[k]
                if (cur.second == prev.second && cur.first - prev.first < 1e-9) continue
                val px = ArrayList<Double>(); val py = ArrayList<Double>()
                fun put(at: Double) {
                    val s = at.toInt().coerceAtMost(xs[r].size - 2); val t = at - s
                    val qx = xs[r][s] + t * (xs[r][s + 1] - xs[r][s]); val qy = ys[r][s] + t * (ys[r][s + 1] - ys[r][s])
                    if (px.isEmpty() || hypot(px.last() - qx, py.last() - qy) > 0.01) { px += qx; py += qy }
                }
                put(prev.first)
                for (s in Math.floor(prev.first).toInt() + 1 until Math.ceil(cur.first).toInt()) put(s.toDouble())
                put(cur.first)
                val short = cur.second == prev.second && (cur.first - prev.first) < 1 && px.size < 3
                if (px.size >= 2 && !short) add(Edge(lines[r], px.toDoubleArray(), py.toDoubleArray(), prev.second, cur.second))
                prev = cur
            }
        }
    }

    private fun add(e: Edge) {
        val id = edges.size
        edges += e
        if (e.road.oneway >= 0) out[e.from] += id * 2
        if (e.road.oneway <= 0) out[e.to] += id * 2 + 1
        for (i in 0 until e.xs.size - 1) cells(e.xs[i], e.ys[i], e.xs[i + 1], e.ys[i + 1], GRID, 0.0) { edgeGrid.getOrPut(it) { LinkedHashSet() } += id }
    }

    /** Names are drawn on their own lines: give each street the name written along it. */
    private fun nameStreets(names: List<NameLine>) {
        class Seg(val ax: Double, val ay: Double, val bx: Double, val by: Double, val name: String)
        val grid = HashMap<Long, ArrayList<Seg>>()
        for (n in names) for (i in 0 until n.lat.size - 1) {
            val s = Seg(x(n.lon[i]), y(n.lat[i]), x(n.lon[i + 1]), y(n.lat[i + 1]), n.name)
            cells(s.ax, s.ay, s.bx, s.by, GRID, NAME_M) { grid.getOrPut(it) { ArrayList(4) } += s }
        }
        for (e in edges) {
            val (px, py, dir) = at(e, e.length / 2)
            var best = NAME_M
            grid[cell(px, py, GRID)]?.forEach { s ->
                val t = along(px, py, s.ax, s.ay, s.bx, s.by)
                val d = hypot(s.ax + t * (s.bx - s.ax) - px, s.ay + t * (s.by - s.ay) - py)
                val turn = abs(diff(dir, bearing(s.bx - s.ax, s.by - s.ay)))
                if (d < best && minOf(turn, 180 - turn) < 25) { best = d; e.name = s.name }
            }
        }
    }

    // --- Driving it ---

    fun reverse(way: Int) = way xor 1
    fun end(way: Int) = edges[way shr 1].let { if (way and 1 == 0) it.to else it.from }
    fun allowed(way: Int) = edges[way shr 1].road.oneway.let { if (way and 1 == 0) it >= 0 else it <= 0 }
    fun exits(node: Int): List<Int> = out[node]

    /** x, y and direction at [m] meters into an edge (along its line). */
    private fun at(e: Edge, m: Double): Triple<Double, Double, Double> {
        var left = m.coerceIn(0.0, e.length)
        for (i in 0 until e.xs.size - 1) {
            val dx = e.xs[i + 1] - e.xs[i]; val dy = e.ys[i + 1] - e.ys[i]; val len = hypot(dx, dy)
            if (left <= len || i == e.xs.size - 2) {
                val t = if (len == 0.0) 0.0 else (left / len).coerceAtMost(1.0)
                return Triple(e.xs[i] + t * dx, e.ys[i] + t * dy, bearing(dx, dy))
            }
            left -= len
        }
        error("empty edge")
    }

    /** Same, for a way: meters from where you enter it, direction as you drive it. */
    fun atWay(way: Int, m: Double): Triple<Double, Double, Double> {
        val e = edges[way shr 1]
        if (way and 1 == 0) return at(e, m)
        val (x, y, b) = at(e, e.length - m)
        return Triple(x, y, norm(b + 180))
    }

    /** Turn from one way to the next, degrees (right is positive), measured over a few car lengths. */
    fun turn(a: Int, b: Int): Double {
        val la = edges[a shr 1].length; val lb = edges[b shr 1].length
        val (x0, y0) = atWay(a, la - minOf(15.0, la)); val (x1, y1) = atWay(a, la)
        val (x2, y2) = atWay(b, 0.0); val (x3, y3) = atWay(b, minOf(15.0, lb))
        return diff(bearing(x3 - x2, y3 - y2), bearing(x1 - x0, y1 - y0))
    }

    /** Roads near a spot: way, meters into it, distance away, direction there. */
    class Near(val way: Int, val m: Double, val off: Double, val dir: Double)

    fun near(px: Double, py: Double, radius: Double): List<Near> {
        val ids = LinkedHashSet<Int>()
        cells(px, py, px, py, GRID, radius) { edgeGrid[it]?.let(ids::addAll) }
        return ids.flatMap { id ->
            val e = edges[id]
            var best = Double.MAX_VALUE; var bestM = 0.0; var dir = 0.0; var m = 0.0
            for (i in 0 until e.xs.size - 1) {
                val dx = e.xs[i + 1] - e.xs[i]; val dy = e.ys[i + 1] - e.ys[i]; val len = hypot(dx, dy)
                val t = along(px, py, e.xs[i], e.ys[i], e.xs[i + 1], e.ys[i + 1])
                val d = hypot(e.xs[i] + t * dx - px, e.ys[i] + t * dy - py)
                if (d < best) { best = d; bestM = m + t * len; dir = bearing(dx, dy) }
                m += len
            }
            if (best > radius) emptyList()
            else listOf(Near(id * 2, bestM, best, dir), Near(id * 2 + 1, e.length - bestM, best, norm(dir + 180))).filter { allowed(it.way) }
        }
    }

    /** Extra seconds for going from way [a] to way [b]; null = you can't. */
    private fun turnCost(a: Int, b: Int): Double? {
        val ra = edges[a shr 1].road; val rb = edges[b shr 1].road
        if (b == reverse(a)) return if (ra.cls == "motorway" || ra.ramp) null else U_TURN_S
        val t = turn(a, b)
        var s = when {
            abs(t) > 150 -> if (ra.ramp || rb.ramp) return null else U_TURN_S
            t < -45 -> 9.0
            t > 45 -> 5.0
            else -> 0.0
        }
        // Don't cut through parking lots.
        if (rb.cls == "service" && ra.cls != "service") s += 20
        if (rb.gated && !ra.gated) s += 600
        return s
    }

    class Found(val ways: List<Int>, val seconds: Double)

    /**
     * Quickest drive from any of [starts] (way to its extra seconds; you're [startM] into it) until
     * [finish] says you're there. [finish] gets a way just driven or about to be, and returns the
     * seconds from entering it to the very end of the trip, or null. [leastLeft]: no finish has fewer seconds left.
     */
    fun search(starts: Map<Int, Pair<Double, Double>>, leastLeft: Double, finish: (way: Int, enterM: Double) -> Double?): Found? {
        val cost = HashMap<Int, Double>(); val back = HashMap<Int, Int>(); val done = HashSet<Int>()
        val queue = PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
        var best: Int? = null; var bestTotal = Double.MAX_VALUE
        fun consider(way: Int, enterS: Double, enterM: Double) {
            val left = finish(way, enterM) ?: return
            if (enterS + left < bestTotal) { bestTotal = enterS + left; best = way; }
        }
        // cost = seconds until the end of the way. The finish is checked on entering it.
        for ((way, s) in starts) {
            val e = edges[way shr 1]
            val c = s.second + (e.length - s.first) / e.length * e.seconds * toll(e)
            if (c < (cost[way] ?: Double.MAX_VALUE)) { cost[way] = c; back.remove(way); queue += c to way }
            consider(way, s.second, s.first)
        }
        while (true) {
            val (c, way) = queue.poll() ?: break
            if (c + leastLeft >= bestTotal) break
            if (!done.add(way)) continue
            for (next in out[end(way)]) {
                if (next in done) continue
                val t = turnCost(way, next) ?: continue
                val e = edges[next shr 1]
                val total = c + t + e.seconds * toll(e)
                if (total < (cost[next] ?: Double.MAX_VALUE)) {
                    cost[next] = total; back[next] = way; queue += total to next
                    consider(next, c + t, 0.0)
                }
            }
        }
        val last = best ?: return null
        val ways = ArrayList<Int>(); var w: Int? = last
        while (w != null) { ways += w; w = back[w]; if (ways.size > 20_000) return null }
        return Found(ways.reversed(), bestTotal)
    }

    var avoidTolls = false
    private fun toll(e: Edge) = if (avoidTolls && e.road.toll) 6.0 else 1.0

    companion object {
        /** Closer than this counts as touching (the squares are drawn to about half a meter). */
        private const val TOUCH_M = 1.5
        private const val NAME_M = 6.0
        private const val GRID = 60.0
        private const val NODE_CELL = 8.0
        const val U_TURN_S = 120.0

        /** Typical speed with lights and slowing for turns, meters per second. */
        fun speed(r: RoadLine): Double = 0.44704 * when {
            r.lot -> 5.0
            r.ramp -> 35.0
            else -> when (r.cls) {
                "motorway" -> 62.0; "trunk" -> 48.0; "primary" -> 34.0; "secondary" -> 30.0
                "tertiary" -> 26.0; "minor" -> 20.0; else -> 9.0
            }
        }

        private fun along(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
            val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
            return if (l2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
        }
        fun bearing(dx: Double, dy: Double) = norm(Math.toDegrees(atan2(dx, dy)))
        fun norm(d: Double) = ((d % 360) + 360) % 360
        fun diff(a: Double, b: Double) = ((a - b + 540) % 360 + 360) % 360 - 180
    }
}
