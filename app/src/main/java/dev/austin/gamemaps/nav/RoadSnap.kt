package dev.austin.gamemaps.nav

import android.location.Location
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.maplibre.geojson.Point
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.min

/**
 * Kind of carriageway, used to tell parallel roads apart (Dallas has lots of them:
 * TEXpress lanes beside the general lanes on LBJ/635 and 35E, frontage roads beside every freeway).
 */
enum class Facility {
    /** Freeway main lanes (general purpose). */
    MAIN,
    /** Tolled freeway lanes: TEXpress managed lanes, the Tollway, Bush Turnpike. */
    TOLL,
    /** On/off ramps and connectors. */
    RAMP,
    /** Frontage roads and other surface arterials. */
    SURFACE,
    /** Neighborhood streets, service roads, parking lots. */
    MINOR,
}

/** One road near you, read from the map's own vector tiles (OpenMapTiles `transportation` layer). */
class RoadCandidate(
    val line: List<Point>,
    val cls: String,
    val ramp: Boolean,
    val toll: Boolean,
    /** 1 = one way along the line, -1 = against it, 0 = both ways. */
    val oneway: Int,
    /** Bridge level (OSM `layer`) when it's a bridge, else 0. Stacked interchanges have 2-5. */
    val bridgeLayer: Int,
    val name: String?,
) {
    val facility: Facility = when {
        ramp -> Facility.RAMP
        cls == "motorway" && toll -> Facility.TOLL
        cls == "motorway" -> Facility.MAIN
        cls == "trunk" && toll -> Facility.TOLL
        cls in setOf("trunk", "primary", "secondary", "tertiary") -> Facility.SURFACE
        else -> Facility.MINOR
    }
}

/** Snapped position for one GPS fix. */
class Snap(
    val lat: Double,
    val lon: Double,
    /** Direction of travel along the road (null: not snapped / heading unknown). */
    val roadBearing: Double?,
    val facility: Facility?,
    val roadName: String?,
    val toll: Boolean,
    /** True when it snapped to the route line itself. */
    val onRoute: Boolean,
    /** Raw GPS distance to the road it snapped to. */
    val offsetM: Double,
    /** Under or on a multi-level interchange (High Five, Mixmaster…): GPS is unreliable here. */
    val stacked: Boolean,
    /** Route segment and fraction it snapped to (when [onRoute]), else -1. */
    val routeIndex: Int = -1,
    val routeT: Double = 0.0,
)

/**
 * Snap-to-road. Assumes you're always on a road and puts the marker on the nearest one whose
 * direction matches your heading (within ~30°). Candidates come from:
 *  1. the route line while navigating (it's already map-matched by the router),
 *  2. the road geometry in the vector tiles the map is showing ([provider], no network),
 *  3. OSRM's map-matching service as a fallback when no map is drawing (phone locked, car off).
 *
 * Parallel roads are settled with speed, traffic and ramps rather than raw distance alone,
 * because GPS can't separate lanes 15 m apart.
 */
object RoadSnap {
    /** Set by whichever map is on screen: roads within [radiusM] of a point. Main thread only. */
    var provider: ((lat: Double, lon: Double, radiusM: Double) -> List<RoadCandidate>)? = null

    /** Relative speed (0..1, 1 = free flow) of the general-purpose freeway lanes near a point (TomTom tiles). */
    var trafficProvider: ((lat: Double, lon: Double) -> Double?)? = null

    private const val MAX_BEARING_DIFF = 30.0
    private const val MAX_SNAP_M = 50.0

    // Which carriageway we've settled on, and evidence for switching to another.
    private var current: Facility? = null
    private var currentName: String? = null
    private var lastRampMs = 0L
    private var challenger: Facility? = null
    private var challengerSinceMs = 0L

    // OSRM map-matching fallback: recent fixes and the correction it found.
    private val trace = ArrayDeque<Location>()
    private var matchJob: Job? = null
    private var matchAtMs = 0L
    private var matchDLat = 0.0
    private var matchDLon = 0.0
    private var matchValidUntil = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Roads around the last fix (cached briefly: tile queries aren't free at 10 fixes/s). */
    private var cacheAt: Location? = null
    private var cacheMs = 0L
    private var cache: List<RoadCandidate> = emptyList()

    fun reset() {
        current = null; currentName = null; challenger = null
        cacheAt = null; cache = emptyList()
    }

    /** Facility of the carriageway you're on (null until known). */
    val facility: Facility? get() = current

    fun snap(loc: Location, heading: Double?, route: Route?, routeFrom: Int): Snap {
        val now = SystemClock.elapsedRealtime()
        val speed = if (loc.hasSpeed()) loc.speed.toDouble() else 0.0
        val roads = roadsNear(loc)
        val stacked = roads.count { it.bridgeLayer >= 2 && it.facility != Facility.MINOR } >= 2

        class Cand(val lat: Double, val lon: Double, val bearing: Double, val dist: Double, val diff: Double,
                   val facility: Facility, val name: String?, val toll: Boolean, val onRoute: Boolean,
                   val ri: Int = -1, val rt: Double = 0.0)

        val cands = ArrayList<Cand>()
        val headingKnown = heading != null && speed > 2.0

        fun consider(line: List<Point>, oneway: Int, facility: Facility, name: String?, toll: Boolean, onRoute: Boolean,
                     from: Int = 0, to: Int = line.size - 1) {
            val p = Geo.project(loc.latitude, loc.longitude, line, from, to) ?: return
            if (p.distanceM > MAX_SNAP_M) return
            var along = p.bearing
            var diff = if (heading != null) abs(Geo.angleDiff(heading, along)) else 0.0
            when {
                oneway == -1 -> { along = Geo.norm(along + 180); diff = if (heading != null) abs(Geo.angleDiff(heading, along)) else 0.0 }
                oneway == 0 && diff > 90 -> { along = Geo.norm(along + 180); diff = 180 - diff }
            }
            if (headingKnown && diff > MAX_BEARING_DIFF) return
            cands += Cand(p.lat, p.lon, along, p.distanceM, diff, facility, name, toll, onRoute)
        }

        if (route != null && route.points.size >= 2) {
            // The route is driven one way, and it can double back on itself (turnarounds): pick the
            // leg that points the way you're going, nearest ahead of where you were.
            val f = (routeFrom - 3).coerceAtLeast(0)
            val t = (routeFrom + 120).coerceAtMost(route.points.size - 1)
            val p = Geo.projectDirected(loc.latitude, loc.longitude, route.points, f, t, heading, speed)
            if (p != null && p.distanceM <= MAX_SNAP_M) {
                val diff = if (heading != null) abs(Geo.angleDiff(heading, p.bearing)) else 0.0
                if (!headingKnown || diff <= MAX_BEARING_DIFF) {
                    cands += Cand(p.lat, p.lon, p.bearing, p.distanceM, diff, current ?: Facility.SURFACE,
                        currentName, current == Facility.TOLL, true, p.index, p.t)
                }
            }
        }
        for (r in roads) consider(r.line, r.oneway, r.facility, r.name, r.toll, false)

        // No tiles (no map drawing right now): fall back to OSRM's matcher.
        if (roads.isEmpty() && route == null) {
            remember(loc)
            maybeMatch(now)
            if (now < matchValidUntil) {
                val lat = loc.latitude + matchDLat; val lon = loc.longitude + matchDLon
                return Snap(lat, lon, heading, current, currentName, false, false,
                    Geo.distance(loc.latitude, loc.longitude, lat, lon), false)
            }
        }

        if (cands.isEmpty()) {
            return Snap(loc.latitude, loc.longitude, heading, current, currentName, current == Facility.TOLL, false, 0.0, stacked)
        }

        val generalFlow = trafficProvider?.invoke(loc.latitude, loc.longitude)
        val rampRecently = now - lastRampMs < 25_000 || current == Facility.RAMP

        fun score(c: Cand): Double {
            var s = c.dist + c.diff * 0.4
            if (c.onRoute) s -= 4.0
            // Stick with the carriageway you're on unless there's real evidence to switch.
            val cur = current
            if (cur != null && c.facility != cur && !c.onRoute) {
                val parallelSwitch = setOf(cur, c.facility).let { pair ->
                    pair.size == 2 && pair.all { it in setOf(Facility.MAIN, Facility.TOLL, Facility.SURFACE) }
                }
                if (parallelSwitch) {
                    // Main lanes <-> TEXpress <-> frontage only happens at a ramp or gore.
                    val waited = challenger == c.facility && now - challengerSinceMs > 8_000
                    if (!rampRecently && !waited) s += 20.0
                } else s += 4.0
            } else if (cur != null && c.facility == cur && c.name == currentName) s -= 3.0
            // Frontage roads have lights every half mile: nobody does 65+ there.
            if (c.facility == Facility.SURFACE && speed > 29.0) s += 15.0
            if (c.facility == Facility.MINOR && speed > 20.0) s += 15.0
            // Stopped at a light with the freeway flowing: probably the frontage road.
            if ((c.facility == Facility.MAIN || c.facility == Facility.TOLL) && speed < 2.0 &&
                (generalFlow == null || generalFlow > 0.8)) s += 5.0
            // Express vs general lanes: if the general lanes are jammed and you're flying, you're in the express lanes.
            if (generalFlow != null && generalFlow < 0.6) {
                if (speed > 20.0) { if (c.facility == Facility.TOLL) s -= 12.0; if (c.facility == Facility.MAIN) s += 8.0 }
                else if (speed < 12.0) { if (c.facility == Facility.MAIN) s -= 6.0; if (c.facility == Facility.TOLL) s += 6.0 }
            }
            return s
        }

        val best = cands.minBy(::score)
        // Track which other carriageway keeps looking closest (for the "waited long enough" rule).
        val nearest = cands.filter { !it.onRoute }.minByOrNull { it.dist }
        if (nearest != null && nearest.facility != current) {
            if (challenger != nearest.facility) { challenger = nearest.facility; challengerSinceMs = now }
        } else challenger = null

        if (!best.onRoute) {
            if (best.facility == Facility.RAMP) lastRampMs = now
            if (best.facility != current) challenger = null
            current = best.facility
            currentName = best.name
        }
        return Snap(best.lat, best.lon, best.bearing, current, best.name ?: currentName,
            best.toll || current == Facility.TOLL, best.onRoute, best.dist, stacked, best.ri, best.rt)
    }

    private fun roadsNear(loc: Location): List<RoadCandidate> {
        val p = provider ?: return emptyList()
        val now = SystemClock.elapsedRealtime()
        val last = cacheAt
        if (last != null && now - cacheMs < 600 && last.distanceTo(loc) < 12f) return cache
        cache = try { p(loc.latitude, loc.longitude, 60.0) } catch (_: Exception) { emptyList() }
        cacheAt = loc; cacheMs = now
        return cache
    }

    private fun remember(loc: Location) {
        if (trace.lastOrNull()?.let { it.distanceTo(loc) < 8f } == true) return
        trace.addLast(loc)
        while (trace.size > 6) trace.removeFirst()
    }

    /** OSRM /match on the last few fixes, at most every 5 s. Updates the offset applied to raw fixes. */
    private fun maybeMatch(now: Long) {
        if (trace.size < 3 || now - matchAtMs < 5_000 || matchJob?.isActive == true) return
        matchAtMs = now
        val pts = trace.toList()
        matchJob = scope.launch {
            val last = pts.last()
            val res = runCatching {
                withContext(Dispatchers.IO) {
                    val coords = pts.joinToString(";") { "${it.longitude},${it.latitude}" }
                    val radii = pts.joinToString(";") { min(50.0, it.accuracy.toDouble().coerceAtLeast(5.0)).toInt().toString() }
                    val ts = pts.joinToString(";") { (it.time / 1000).toString() }
                    val c = URL("https://router.project-osrm.org/match/v1/driving/$coords?radiuses=$radii&timestamps=$ts&overview=false")
                        .openConnection() as HttpURLConnection
                    c.setRequestProperty("User-Agent", "GameMapsPersonal/0.1 (personal sideload)")
                    c.connectTimeout = 6_000; c.readTimeout = 6_000
                    try { JSONObject(c.inputStream.bufferedReader().use { it.readText() }) } finally { c.disconnect() }
                }
            }.getOrNull() ?: return@launch
            val tp = res.optJSONArray("tracepoints") ?: return@launch
            val m = tp.optJSONObject(tp.length() - 1)?.optJSONArray("location") ?: return@launch
            val dLat = m.getDouble(1) - last.latitude
            val dLon = m.getDouble(0) - last.longitude
            if (Geo.distance(last.latitude, last.longitude, m.getDouble(1), m.getDouble(0)) > 40) return@launch
            matchDLat = dLat; matchDLon = dLon
            matchValidUntil = SystemClock.elapsedRealtime() + 6_000
        }
    }
}
