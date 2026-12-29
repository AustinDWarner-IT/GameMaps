package dev.austin.gamemaps.nav

import dev.austin.gamemaps.map.RouteTrim
import org.maplibre.geojson.Point
import java.util.Locale
import kotlin.math.abs

/** One license plate camera (Flock and others) from OpenStreetMap. */
data class PlateCamera(val id: Long, val point: Point)

/** A plate camera on your way, [atM] meters from the route's start. */
data class RouteCamera(val id: Long, val point: Point, val atM: Double)

/** Plate cameras this trip. [complete] is false until the whole route's cameras are loaded. */
data class CameraCount(val passed: Int, val ahead: Int, val complete: Boolean) {
    val total: Int get() = passed + ahead
}

/**
 * License plate cameras along the route: shown and counted, never announced. The locations are the ones
 * volunteers have mapped in OpenStreetMap (what DeFlock shows), so the real number can be higher.
 */
object Cameras {
    /** Bigger map tiles (~10 km) than for lights: cameras are sparse and the whole route is counted. */
    private const val TILE = 0.1
    /** Cameras stand on poles beside the road. Much farther than this and it's watching another street. */
    const val MATCH_M = 30.0
    /** Small squares for quickly skipping cameras nowhere near the line. */
    private const val CELL = 0.005

    /** Every tile the route crosses, in driving order. */
    fun tiles(line: List<Point>, cum: DoubleArray): Set<Signals.Tile> =
        if (line.size < 2) emptySet() else Signals.cells(line, cum, 0.0, cum.last(), TILE)

    fun query(tiles: Collection<Signals.Tile>): String = buildString {
        append("[out:json][timeout:25];(")
        for (t in tiles) append(String.format(
            Locale.US, "node[\"surveillance:type\"=\"ALPR\"](%.1f,%.1f,%.1f,%.1f);",
            t.y * TILE, t.x * TILE, (t.y + 1) * TILE, (t.x + 1) * TILE,
        ))
        append(");out skel qt;")
    }

    fun parse(json: String): List<PlateCamera> {
        val els = Signals.elements(json) ?: return emptyList()
        return (0 until els.length()).map { els.getJSONObject(it) }.filter { it.optString("type") == "node" }
            .map { PlateCamera(it.getLong("id"), Point.fromLngLat(it.getDouble("lon"), it.getDouble("lat"))) }
    }

    /** The cameras beside [line], in driving order. One you'd go by twice is listed once. */
    fun along(all: Collection<PlateCamera>, line: List<Point>, cum: DoubleArray): List<RouteCamera> {
        if (line.size < 2 || cum.last() <= 0.0 || all.isEmpty()) return emptyList()
        val near = Signals.cells(line, cum, 0.0, cum.last(), CELL)
        return all.mapNotNull { c ->
            if (Signals.tileOf(c.point, CELL) !in near) return@mapNotNull null
            val cut = RouteTrim.locate(line, c.point)?.takeIf { it.distanceM <= MATCH_M } ?: return@mapNotNull null
            RouteCamera(c.id, c.point, cum[cut.segment] + cut.t * (cum[cut.segment + 1] - cum[cut.segment]))
        }.sortedBy { it.atM }
    }

    /** Ids of the cameras you went right by while moving [from] -> [to] (works off the route too). */
    fun wentBy(all: Collection<PlateCamera>, from: Point, to: Point): List<Long> {
        val leg = listOf(from, to)
        val lat = (from.latitude() + to.latitude()) / 2; val lon = (from.longitude() + to.longitude()) / 2
        val dLat = abs(from.latitude() - to.latitude()) / 2 + 0.001; val dLon = abs(from.longitude() - to.longitude()) / 2 + 0.001
        return all.filter { c ->
            abs(c.point.latitude() - lat) < dLat && abs(c.point.longitude() - lon) < dLon &&
                RouteTrim.locate(leg, c.point)!!.distanceM <= MATCH_M
        }.map { it.id }
    }

    /** Meters from the start to each point of [line]. */
    fun cumulative(line: List<Point>): DoubleArray {
        val out = DoubleArray(line.size)
        for (i in 1 until line.size) out[i] = out[i - 1] + RouteTrim.lengthM(line.subList(i - 1, i + 1))
        return out
    }

    /** "6 plate cameras", "1 plate camera", "No plate cameras". */
    fun label(n: Int): String = when (n) {
        0 -> "No plate cameras"
        1 -> "1 plate camera"
        else -> "$n plate cameras"
    }

    /** "2 of 6" once the whole route is counted, otherwise what's known so far. */
    fun progress(c: CameraCount?): String = when {
        c == null -> "Checking…"
        !c.complete -> "${c.passed} so far"
        c.total == 0 -> "None mapped"
        else -> "${c.passed} of ${c.total}"
    }
}

/**
 * Which cameras you've gone by on one trip. They're remembered by id for the whole trip, so a reroute or
 * traffic refresh (a brand new route) can't reset the count or count one twice.
 */
class CameraTrip {
    private val passed = HashSet<Long>()
    /** Where you've actually driven, for counting cameras whose locations load late. */
    private val driven = ArrayList<Point>()
    /** Cameras still ahead on [route], nearest first. */
    var ahead: List<RouteCamera> = emptyList()
        private set
    /** The route [ahead] was worked out for (null until placed). */
    var route: Any? = null
        private set
    private var lastFix: Point? = null
    private var lastAtM = 0.0

    val passedCount: Int get() = passed.size
    val trail: List<Point> get() = driven.toList()

    /** You're now at [here], [atM] meters along [on]. [onLine] is false while you're off the route. */
    fun move(known: Collection<PlateCamera>, here: Point, on: Any, atM: Double, onLine: Boolean) {
        val last = lastFix
        val moved = if (last == null) 0.0 else RouteTrim.lengthM(listOf(last, here))
        if (driven.isEmpty() || RouteTrim.lengthM(listOf(driven.last(), here)) >= 25) driven += here
        if (last != null && moved < MAX_LEG_M) passed += Cameras.wentBy(known, last, here)
        if (route === on) {
            // Also by progress along the route (GPS gaps), as long as it matches how far you really moved.
            if (last != null && onLine && atM - lastAtM <= moved * 1.5 + 100) {
                ahead.forEach { if (it.atM <= atM) passed += it.id }
            }
            lastAtM = atM
            if (ahead.any { it.atM <= atM || it.id in passed }) ahead = ahead.filter { it.atM > atM && it.id !in passed }
        }
        lastFix = here
    }

    /** Cameras found along [on], and [behind] along the [trail]; you're [atM] meters along. */
    fun place(on: Any, onRoute: List<RouteCamera>, behind: List<RouteCamera>, atM: Double) {
        behind.forEach { passed += it.id }
        route = on; lastAtM = atM
        ahead = onRoute.filter { it.atM > atM && it.id !in passed }
    }

    /** No route's cameras for now (route ended, or turned off). What you've passed is kept. */
    fun unplace() { route = null; ahead = emptyList(); lastFix = null }

    private companion object {
        /** A longer jump between two fixes isn't a real path to check cameras against. */
        const val MAX_LEG_M = 300.0
    }
}
