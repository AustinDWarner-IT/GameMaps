package dev.austin.gamemaps.nav

import dev.austin.gamemaps.map.RouteTrim
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.geojson.Point
import kotlin.math.max
import kotlin.math.min

/** TomTom incident types worth an icon and a heads-up (jams are already covered by traffic warnings). */
enum class IncidentKind(val code: Int, val label: String, val spoken: String, val glyph: String, val severe: Boolean) {
    ACCIDENT(1, "Crash", "Crash reported ahead", "💥", true),
    FOG(2, "Fog", "Fog ahead", "🌫", false),
    HAZARD(3, "Hazard on the road", "Hazard on the road ahead", "⚠️", true),
    ICE(5, "Ice", "Ice on the road ahead", "❄", true),
    LANE_CLOSED(7, "Lane closed", "Lane closed ahead", "🚧", false),
    ROAD_CLOSED(8, "Road closed", "Road closed ahead", "⛔", true),
    ROAD_WORKS(9, "Road work", "Road work ahead", "🚧", false),
    FLOODING(11, "Flooding", "Flooding ahead", "🌊", true),
    BROKEN_DOWN(14, "Stalled vehicle", "Stalled vehicle ahead", "🚗", false);

    /** Map icon name (one per kind, drawn in the theme's colors). */
    val icon: String get() = "inc-${name.lowercase()}"

    companion object {
        fun of(code: Int): IncidentKind? = entries.firstOrNull { it.code == code }
    }
}

/** One TomTom incident. [points] run in the direction traffic is affected. */
data class Incident(
    val id: String,
    val kind: IncidentKind,
    val description: String,
    val from: String,
    val to: String,
    val delayS: Int,
    /** ISO-8601, e.g. "2026-12-29T23:00:00Z"; null when open-ended. */
    val endTime: String?,
    val points: List<Point>,
)

/** An incident on the route being driven: where it starts, [atM] meters from the route's start. */
data class RouteIncident(val incident: Incident, val point: Point, val atM: Double)

object Incidents {
    /** Incident this close to the route line counts as on it (lines can trace the route closely). */
    private const val LINE_MATCH_M = 30.0
    /** Single-point incidents have no direction to check, so they must sit tighter to the line. */
    private const val POINT_MATCH_M = 22.0
    /** Two of the same kind closer than this along the route show as one. */
    private const val MERGE_M = 150.0

    /** The `fields` filter for TomTom's incidentDetails call (keeps the answer small). */
    const val FIELDS = "{incidents{type,geometry{type,coordinates},properties{id,iconCategory," +
        "events{description,code},endTime,from,to,delay}}}"

    fun parse(json: String): List<Incident> {
        val arr = JSONObject(json).optJSONArray("incidents") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val f = arr.optJSONObject(i) ?: return@mapNotNull null
            val p = f.optJSONObject("properties") ?: return@mapNotNull null
            val kind = IncidentKind.of(p.optInt("iconCategory", -1)) ?: return@mapNotNull null
            val pts = points(f.optJSONObject("geometry") ?: return@mapNotNull null)
            if (pts.isEmpty()) return@mapNotNull null
            val events = p.optJSONArray("events")
            val desc = (0 until (events?.length() ?: 0))
                .mapNotNull { events!!.optJSONObject(it)?.optString("description")?.ifBlank { null } }
                .firstOrNull().orEmpty()
            Incident(
                id = p.optString("id").ifBlank { "${kind.code}@${pts[0].latitude()},${pts[0].longitude()}" },
                kind = kind,
                description = desc,
                from = p.optString("from").takeUnless { p.isNull("from") }.orEmpty(),
                to = p.optString("to").takeUnless { p.isNull("to") }.orEmpty(),
                delayS = p.optInt("delay", 0),
                endTime = p.optString("endTime").takeUnless { p.isNull("endTime") || it.isBlank() },
                points = pts,
            )
        }
    }

    private fun points(g: JSONObject): List<Point> {
        val c = g.optJSONArray("coordinates") ?: return emptyList()
        fun pt(a: JSONArray) = Point.fromLngLat(a.getDouble(0), a.getDouble(1))
        return when (g.optString("type")) {
            "Point" -> listOf(pt(c))
            "LineString" -> (0 until c.length()).map { pt(c.getJSONArray(it)) }
            else -> emptyList()
        }
    }

    /**
     * Keeps the incidents that are on [line] and in your direction of travel, nearest-first by where
     * they begin along it. [cumulativeM] is meters from the route start to each point of [line].
     */
    fun along(incidents: List<Incident>, line: List<Point>, cumulativeM: DoubleArray): List<RouteIncident> {
        if (line.size < 2) return emptyList()
        val box = Box.of(line).grow(0.01)
        val out = mutableListOf<RouteIncident>()
        for (inc in incidents) {
            if (inc.points.none { box.contains(it) }) continue
            val limit = if (inc.points.size == 1) POINT_MATCH_M else LINE_MATCH_M
            val hits = inc.points.mapNotNull { p ->
                RouteTrim.locate(line, p)?.takeIf { it.distanceM <= limit }
            }
            if (hits.isEmpty()) continue
            // A line touching the route at one spot is a cross street (or just the far end of one).
            if (inc.points.size >= 2 && hits.size < 2) continue
            fun at(c: RouteTrim.Cut) = cumulativeM[c.segment] + c.t * (cumulativeM[c.segment + 1] - cumulativeM[c.segment])
            // Traffic flows along an incident's line: if it runs backwards along the route, it's the other side.
            if (hits.size >= 2 && at(hits.last()) < at(hits.first()) - 5.0) continue
            val first = hits.minBy { at(it) }
            out += RouteIncident(inc, first.point, at(first))
        }
        out.sortBy { it.atM }
        // Same kind back to back (one closure reported in pieces): keep the first.
        val merged = mutableListOf<RouteIncident>()
        for (ri in out) {
            if (merged.any { it.incident.kind == ri.incident.kind && ri.atM - it.atM < MERGE_M }) continue
            merged += ri
        }
        return merged
    }

    /** What to say, e.g. "Right lane closed ahead in half a mile". */
    fun spoken(inc: Incident, distance: String): String {
        val d = inc.description.trim().trimEnd('.')
        // TomTom's own wording is more useful when it's specific and short ("Right lane closed", "Object on the road").
        val specific = d.length in 4..40 && inc.kind in setOf(IncidentKind.LANE_CLOSED, IncidentKind.HAZARD, IncidentKind.BROKEN_DOWN)
        val what = if (specific) "${d.replaceFirstChar { it.uppercase() }} ahead" else inc.kind.spoken
        return "$what in $distance"
    }

    /**
     * Boxes ("minLon,minLat,maxLon,maxLat") covering the route from [fromM] onward in ~[stepM] pieces,
     * at most [maxBoxes] of them (TomTom caps each box's area, and far-off incidents can wait for a refresh).
     */
    fun boxes(line: List<Point>, cumulativeM: DoubleArray, fromM: Double = 0.0, stepM: Double = 40_000.0, maxBoxes: Int = 6): List<String> {
        if (line.size < 2) return emptyList()
        val out = mutableListOf<String>()
        var i = cumulativeM.indexOfFirst { it >= fromM }.let { if (it < 0) line.size - 1 else max(it - 1, 0) }
        while (i < line.size - 1 && out.size < maxBoxes) {
            val start = cumulativeM[i]
            var j = i + 1
            while (j < line.size - 1 && cumulativeM[j] - start < stepM) j++
            val b = Box.of(line.subList(i, j + 1)).grow(0.005)
            out += String.format(java.util.Locale.US, "%.5f,%.5f,%.5f,%.5f", b.minLon, b.minLat, b.maxLon, b.maxLat)
            i = j
        }
        return out
    }

    private data class Box(val minLon: Double, val minLat: Double, val maxLon: Double, val maxLat: Double) {
        fun grow(deg: Double) = Box(minLon - deg, minLat - deg, maxLon + deg, maxLat + deg)
        fun contains(p: Point) = p.longitude() in minLon..maxLon && p.latitude() in minLat..maxLat
        companion object {
            fun of(pts: List<Point>): Box {
                var a = Double.MAX_VALUE; var b = Double.MAX_VALUE; var c = -Double.MAX_VALUE; var d = -Double.MAX_VALUE
                for (p in pts) {
                    a = min(a, p.longitude()); b = min(b, p.latitude()); c = max(c, p.longitude()); d = max(d, p.latitude())
                }
                return Box(a, b, c, d)
            }
        }
    }
}
