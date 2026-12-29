package dev.austin.gamemaps.nav

import dev.austin.gamemaps.map.RouteTrim
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.geojson.Point
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

enum class SignalKind(val icon: String, val phrase: String) {
    LIGHT("sig-light", "At the light"),
    STOP("sig-stop", "At the stop sign"),
}

/** A road running through a light or stop sign: its bearing there, and how far the road's ends are. */
data class RoadAt(val bearing: Double, val toStartM: Double, val toEndM: Double)

/** One traffic light or stop sign from OpenStreetMap. */
data class RoadSignal(
    val id: Long,
    val kind: SignalKind,
    val point: Point,
    /** Which way along its road it faces: "forward", "backward", "both", or null when not mapped. */
    val direction: String?,
    /** An all-way stop. */
    val allWay: Boolean,
    val roads: List<RoadAt>,
)

/** A light or stop sign you'll reach, [atM] meters from the route's start. */
data class RouteSignal(val kind: SignalKind, val point: Point, val atM: Double)

/** Traffic lights and stop signs along the route (OpenStreetMap via Overpass, no key needed). */
object Signals {
    /** Square map tiles (~2 km) so an area is only downloaded once per drive. */
    private const val TILE = 0.02
    private const val LIGHT_MATCH_M = 20.0
    private const val STOP_MATCH_M = 12.0
    /** A road within this many degrees of the route counts as the one you're on. */
    private const val ALIGNED_DEG = 40.0
    /** One intersection often has a light mapped per approach: closer than this is the same one. */
    private const val SAME_LIGHT_M = 55.0
    private const val SAME_STOP_M = 20.0
    /** A sign this close to one end of its road guards the junction there. */
    private const val JUNCTION_M = 40.0
    /** A light this close to a turn is the light you turn at. */
    private const val AT_TURN_M = 45.0
    /** Only mention it once you're near enough to be looking for it. */
    private const val MENTION_M = 500.0

    data class Tile(val x: Int, val y: Int)

    /** Tiles the route crosses between [fromM] and [toM] meters from its start, in driving order. */
    fun tiles(line: List<Point>, cum: DoubleArray, fromM: Double, toM: Double): List<Tile> =
        if (line.size < 2) emptyList() else cells(line, cum, fromM, toM, TILE).toList()

    fun tileOf(p: Point, size: Double) = Tile(floor(p.longitude() / size).toInt(), floor(p.latitude() / size).toInt())

    /** Squares of [size] degrees that [line] crosses between [fromM] and [toM], in driving order. */
    fun cells(line: List<Point>, cum: DoubleArray, fromM: Double, toM: Double, size: Double): Set<Tile> {
        val out = LinkedHashSet<Tile>()
        val end = toM.coerceAtMost(cum.last())
        var m = fromM.coerceIn(0.0, cum.last())
        while (true) {
            val p = pointAt(line, cum, m)
            // Nudge both ways so something just over a tile's edge isn't missed.
            for (dx in EDGE) for (dy in EDGE) {
                out += tileOf(Point.fromLngLat(p.longitude() + dx, p.latitude() + dy), size)
            }
            if (m >= end) break
            m = (m + 150.0).coerceAtMost(end)
        }
        return out
    }
    private val EDGE = doubleArrayOf(-0.0005, 0.0005)

    /** Overpass query: lights and stop signs in [tiles], plus the roads they sit on. */
    fun query(tiles: List<Tile>): String = buildString {
        append("[out:json][timeout:20];(")
        for (t in tiles) append(String.format(
            Locale.US, "node[\"highway\"~\"^(traffic_signals|stop)$\"](%.2f,%.2f,%.2f,%.2f);",
            t.y * TILE, t.x * TILE, (t.y + 1) * TILE, (t.x + 1) * TILE,
        ))
        append(")->.n;.n out body;way(bn.n)[\"highway\"];out skel geom;")
    }

    /** What Overpass found. It reports a timeout inside a normal answer: that throws, so it's retried. */
    fun elements(json: String): JSONArray? {
        val root = JSONObject(json)
        if (root.optString("remark").contains("error", ignoreCase = true)) error("Overpass: ${root.optString("remark")}")
        return root.optJSONArray("elements")
    }

    fun parse(json: String): List<RoadSignal> {
        val els = elements(json) ?: return emptyList()
        val nodes = LinkedHashMap<Long, JSONObject>()
        val roads = HashMap<Long, MutableList<RoadAt>>()
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            if (e.optString("type") == "node") nodes[e.getLong("id")] = e
        }
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            if (e.optString("type") != "way") continue
            val ids = e.optJSONArray("nodes") ?: continue
            val geo = e.optJSONArray("geometry") ?: continue
            if (geo.length() != ids.length() || geo.length() < 2) continue
            val hits = (0 until ids.length()).filter { ids.getLong(it) in nodes }
            if (hits.isEmpty()) continue
            val pts = (0 until geo.length()).map {
                val g = geo.optJSONObject(it)
                if (g == null) null else Point.fromLngLat(g.getDouble("lon"), g.getDouble("lat"))
            }
            if (pts.any { it == null }) continue
            val line = pts.filterNotNull()
            for (k in hits) {
                val a = line[(k - 1).coerceAtLeast(0)]; val b = line[(k + 1).coerceAtMost(line.size - 1)]
                roads.getOrPut(ids.getLong(k)) { mutableListOf() } += RoadAt(
                    bearing(a, b), RouteTrim.lengthM(line.subList(0, k + 1)), RouteTrim.lengthM(line.subList(k, line.size)),
                )
            }
        }
        return nodes.map { (id, e) ->
            val tags = e.optJSONObject("tags") ?: JSONObject()
            RoadSignal(
                id = id,
                kind = if (tags.optString("highway") == "stop") SignalKind.STOP else SignalKind.LIGHT,
                point = Point.fromLngLat(e.getDouble("lon"), e.getDouble("lat")),
                direction = tags.optString("direction").takeIf { it in setOf("forward", "backward", "both") },
                allWay = tags.optString("stop") == "all",
                roads = roads[id].orEmpty(),
            )
        }
    }

    /**
     * The lights and stop signs that apply to you on [line], in driving order. Lights on roads that
     * only cross over or under you, and stop signs for cross streets or oncoming traffic, are left out.
     */
    fun along(all: Collection<RoadSignal>, line: List<Point>, cum: DoubleArray): List<RouteSignal> {
        if (line.size < 2 || cum.last() <= 0.0) return emptyList()
        val minLon = line.minOf { it.longitude() } - 0.001; val maxLon = line.maxOf { it.longitude() } + 0.001
        val minLat = line.minOf { it.latitude() } - 0.001; val maxLat = line.maxOf { it.latitude() } + 0.001
        val hits = all.mapNotNull { s ->
            if (s.point.longitude() !in minLon..maxLon || s.point.latitude() !in minLat..maxLat) return@mapNotNull null
            val cut = RouteTrim.locate(line, s.point) ?: return@mapNotNull null
            if (cut.distanceM > (if (s.kind == SignalKind.LIGHT) LIGHT_MATCH_M else STOP_MATCH_M)) return@mapNotNull null
            val at = cum[cut.segment] + cut.t * (cum[cut.segment + 1] - cum[cut.segment])
            if (applies(s, line, cum, at)) s.kind to at else null
        }.sortedBy { it.second }

        fun merge(kind: SignalKind, within: Double): List<RouteSignal> {
            val groups = mutableListOf<MutableList<Double>>()
            for ((k, at) in hits) {
                if (k != kind) continue
                val g = groups.lastOrNull()
                if (g != null && at - g.first() < within) g += at else groups += mutableListOf(at)
            }
            return groups.map { g -> g.average().let { RouteSignal(kind, pointAt(line, cum, it), it) } }
        }
        val lights = merge(SignalKind.LIGHT, SAME_LIGHT_M)
        val stops = merge(SignalKind.STOP, SAME_STOP_M).filter { s -> lights.none { abs(it.atM - s.atM) < SAME_LIGHT_M } }
        return (lights + stops).sortedBy { it.atM }
    }

    private fun applies(s: RoadSignal, line: List<Point>, cum: DoubleArray, at: Double): Boolean {
        val before = bearingBetween(line, cum, at - 20.0, at)
        val after = bearingBetween(line, cum, at, at + 20.0)
        if (s.kind == SignalKind.LIGHT) {
            // Same intersection whichever way the light faces, as long as it's on a road you drive.
            return s.roads.any { r -> listOfNotNull(before, after).any { sameLine(r.bearing, it) } }
        }
        val heading = before ?: after ?: return false
        val mine = s.roads.filter { sameLine(it.bearing, heading) }
        if (mine.isEmpty()) return false
        if (s.direction == "both" || (s.allWay && s.direction == null)) return true
        return mine.any { r ->
            val along = angle(r.bearing, heading) <= ALIGNED_DEG
            when (s.direction) {
                "forward" -> along
                "backward" -> !along
                // Direction not mapped: it guards whichever end of the road it's next to, so it's yours
                // only if you're driving toward that end. Can't tell = leave it out.
                else -> {
                    val toward = if (along) r.toEndM else r.toStartM
                    val away = if (along) r.toStartM else r.toEndM
                    toward <= JUNCTION_M && toward < away
                }
            }
        }
    }

    /**
     * What you turn at, for "At the light, turn left": the light or stop sign at the turn, but only
     * when it's the next one of its kind, so you can't mistake an earlier light for it.
     */
    fun atTurn(ahead: List<RouteSignal>, hereM: Double, turnM: Double): SignalKind? {
        if (turnM - hereM > MENTION_M) return null
        val here = ahead.filter { abs(it.atM - turnM) <= AT_TURN_M }
            .minWithOrNull(compareBy({ s -> s.kind }, { s -> abs(s.atM - turnM) })) ?: return null
        val earlier = ahead.any { it.kind == here.kind && it.atM > hereM - 5.0 && it.atM < here.atM - 1.0 }
        return if (earlier) null else here.kind
    }

    private val TURN = Regex("""^(turn|make a|take the ramp|sharp|bear)\b""", RegexOption.IGNORE_CASE)

    /** "Turn left onto Main St" -> "At the light, turn left onto Main St". Anything but a turn is unchanged. */
    fun phrase(text: String, at: SignalKind?): String =
        if (at == null || !TURN.containsMatchIn(text)) text
        else "${at.phrase}, ${text.replaceFirstChar { it.lowercase() }}"

    /** The spot [m] meters along [line]. */
    fun pointAt(line: List<Point>, cum: DoubleArray, m: Double): Point {
        if (m <= 0.0) return line.first()
        if (m >= cum.last()) return line.last()
        val k = cum.binarySearch(m).let { if (it >= 0) it else -it - 2 }.coerceIn(0, line.size - 2)
        val seg = cum[k + 1] - cum[k]
        val f = if (seg <= 0.0) 0.0 else (m - cum[k]) / seg
        val a = line[k]; val b = line[k + 1]
        return Point.fromLngLat(
            a.longitude() + f * (b.longitude() - a.longitude()), a.latitude() + f * (b.latitude() - a.latitude()),
        )
    }

    private fun bearingBetween(line: List<Point>, cum: DoubleArray, from: Double, to: Double): Double? {
        val a = from.coerceIn(0.0, cum.last()); val b = to.coerceIn(0.0, cum.last())
        return if (b - a < 3.0) null else bearing(pointAt(line, cum, a), pointAt(line, cum, b))
    }

    private fun bearing(a: Point, b: Point): Double {
        val x = (b.longitude() - a.longitude()) * cos(Math.toRadians(a.latitude())); val y = b.latitude() - a.latitude()
        return if (hypot(x, y) == 0.0) 0.0 else (Math.toDegrees(atan2(x, y)) + 360.0) % 360.0
    }

    /** 0..180 degrees between two headings. */
    private fun angle(a: Double, b: Double): Double = abs((a - b + 540.0) % 360.0 - 180.0)

    /** Same road, either direction. */
    private fun sameLine(a: Double, b: Double) = angle(a, b).let { it <= ALIGNED_DEG || it >= 180.0 - ALIGNED_DEG }
}
