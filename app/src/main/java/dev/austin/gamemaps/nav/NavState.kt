package dev.austin.gamemaps.nav

import android.location.Location
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.maplibre.geojson.Point
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

/** Shared by the phone UI and the Android Auto screen. */
object NavState {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _location = MutableStateFlow<Location?>(null)
    val location: StateFlow<Location?> = _location

    private val _route = MutableStateFlow<Route?>(null)
    val route: StateFlow<Route?> = _route

    private val _instruction = MutableStateFlow<String?>(null)
    val instruction: StateFlow<String?> = _instruction

    private val _distanceToNext = MutableStateFlow<Double?>(null)
    val distanceToNext: StateFlow<Double?> = _distanceToNext

    /** e.g. "ETA 6:42 PM · +8 min traffic" */
    private val _eta = MutableStateFlow<String?>(null)
    val eta: StateFlow<String?> = _eta

    /** Stops before the destination, in driving order. */
    private val _stops = MutableStateFlow<List<Place>>(emptyList())
    val stops: StateFlow<List<Place>> = _stops

    /** Posted limit (km/h) where you are; from the route, or looked up while free-driving. */
    private val _speedLimitKmh = MutableStateFlow<Int?>(null)
    val speedLimitKmh: StateFlow<Int?> = _speedLimitKmh

    /** Lanes for the next junction when picking a lane matters (null otherwise). */
    private val _lanes = MutableStateFlow<List<LaneInfo>?>(null)
    val lanes: StateFlow<List<LaneInfo>?> = _lanes

    /** Route choices waiting for you to pick one and hit Start (null when not previewing). */
    private val _preview = MutableStateFlow<RoutePreview?>(null)
    val preview: StateFlow<RoutePreview?> = _preview

    /** Fires once when you reach the destination, with the trip's numbers. */
    private val _arrived = MutableSharedFlow<TripSummary>(extraBufferCapacity = 1)
    val arrived: SharedFlow<TripSummary> = _arrived

    /** Name of where you're headed (for the arrival card). */
    var destinationName: String? = null
        private set

    // Trip being driven
    private var tripStartMs = 0L
    private var tripMeters = 0.0
    private var tripTop = 0.0
    private var tripLast: Location? = null
    private var arrivedFired = false
    /** Traffic spots already announced (by location, so route refreshes don't repeat them). */
    private val announcedTraffic = HashSet<String>()

    /** One-off messages like "Faster route found". */
    private val _alerts = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val alerts: SharedFlow<String> = _alerts

    private var arrivalEpochMs = 0L
    private var refreshJob: Job? = null
    private const val REFRESH_MS = 5 * 60_000L

    /** True while the route is on foot (walking back to the parked car). */
    var walking = false
        private set

    /** A route you just ended, kept briefly so "Undo" can bring it back. */
    private class Ended(
        val route: Route, val destination: Point, val name: String?, val stops: List<Place>, val walking: Boolean,
        val tripStartMs: Long, val tripMeters: Double, val tripTop: Double, val at: Long,
    )
    private var ended: Ended? = null
    private const val UNDO_MS = 20_000L

    /** Last reliable heading in degrees; held while stopped so the map doesn't spin. */
    var heading = 0f
        private set

    private var destination: Point? = null
    private var stepIndex = 0
    private var offRouteCount = 0
    private var rerouting = false

    private var lastMoved: Location? = null

    /** Index of the route point you're nearest to (your progress along the line). */
    private var routeIndex = 0
    private var lastEtaUpdateMs = 0L

    fun onLocation(loc: Location) {
        if (loc.speed > (if (walking) 0.5f else 1.5f)) {
            val prev = lastMoved
            heading = when {
                // On foot the GPS course is jumpy; go by where you actually moved.
                walking -> if (prev != null && prev.distanceTo(loc) >= 5f) (prev.bearingTo(loc) + 360f) % 360f else heading
                loc.hasBearing() && loc.bearing != 0f -> loc.bearing
                // No GPS course (some chips at low speed, the emulator): derive it from movement.
                prev != null && prev.distanceTo(loc) >= 5f -> prev.bearingTo(loc).let { (it + 360f) % 360f }
                else -> heading
            }
        }
        if (lastMoved == null || lastMoved!!.distanceTo(loc) >= 5f) lastMoved = loc
        _location.value = loc
        if (_route.value != null) {
            tripLast?.let { prev ->
                val d = prev.distanceTo(loc).toDouble()
                if (d < 300 && loc.accuracy < 40) tripMeters += d
            }
            tripLast = loc
            if (loc.hasSpeed()) tripTop = maxOf(tripTop, loc.speed.toDouble())
        }
        val r = _route.value
        if (r != null) track(loc, r) else lookupSpeedLimit(loc)
    }

    // --- speed limit while free-driving (no route to read it from) ---
    private var limitLookupAt: Location? = null
    private var limitLookupMs = 0L
    private var limitJob: Job? = null

    private fun lookupSpeedLimit(loc: Location) {
        if (!RouteClient.hasTraffic) return
        val last = limitLookupAt
        val now = System.currentTimeMillis()
        // At most every 15 s and only after moving ~120 m: a few hundred lookups on a long drive.
        if (last != null && (now - limitLookupMs < 15_000 || last.distanceTo(loc) < 120)) return
        if (limitJob?.isActive == true) return
        limitLookupAt = loc; limitLookupMs = now
        limitJob = scope.launch {
            val kmh = try { RouteClient.speedLimitAt(loc.toPoint()) } catch (_: Exception) { return@launch }
            if (_route.value == null) _speedLimitKmh.value = kmh
        }
    }

    /** Geocode + route from the current fix. Throws with a readable message on failure. */
    suspend fun navigateTo(query: String) {
        val here = _location.value?.toPoint() ?: error("No GPS fix yet")
        val dest = RouteClient.geocode(query, here) ?: error("Couldn't find \"$query\"")
        startRoute(here, dest)
        destinationName = query.replaceFirstChar { it.uppercase() }
        Places.addRecent(Place(destinationName!!, "", dest, null))
    }

    /** Route to a place picked from the search suggestions. */
    suspend fun navigateTo(place: Place) {
        val here = _location.value?.toPoint() ?: error("No GPS fix yet")
        startRoute(here, place.point)
        destinationName = place.name
        Places.addRecent(place)
    }

    private suspend fun startRoute(here: Point, dest: Point) {
        begin(dest, RouteClient.route(here, dest))
    }

    // --- Route preview: compare a few ways there, then start the one you like ---

    /** Look up the ways to [place] and show them as choices (fastest selected). */
    suspend fun previewTo(place: Place) {
        val here = _location.value?.toPoint() ?: error("No GPS fix yet")
        val routes = RouteClient.routes(here, place.point)
        if (routes.isEmpty()) error("No route to ${place.name}")
        _preview.value = RoutePreview(place, routes)
    }

    /** Same, for a typed address. */
    suspend fun previewTo(query: String) {
        val here = _location.value?.toPoint() ?: error("No GPS fix yet")
        val dest = RouteClient.geocode(query, here) ?: error("Couldn't find \"$query\"")
        previewTo(Place(query.replaceFirstChar { it.uppercase() }, "", dest, SearchClient.distance(here, dest)))
    }

    fun selectPreview(index: Int) {
        val p = _preview.value ?: return
        if (index in p.routes.indices && index != p.selected) _preview.value = p.copy(selected = index)
    }

    /** Drive the selected choice. Returns the destination's name. */
    fun startPreview(): String? {
        val p = _preview.value ?: return null
        _preview.value = null
        destinationName = p.place.name
        begin(p.place.point, p.route)
        Places.addRecent(p.place)
        return p.place.name
    }

    fun cancelPreview() { _preview.value = null }

    /** Walk back to where the car is parked. */
    suspend fun walkTo(place: Place) {
        val here = _location.value?.toPoint() ?: error("No GPS fix yet")
        val r = RouteClient.walkRoute(here, place.point)
        destinationName = place.name
        begin(place.point, r, onFoot = true)
    }

    /** Car route, or the walking one while on foot (stops don't apply to walks). */
    private suspend fun routeFrom(here: Point, dest: Point, via: List<Point> = emptyList()): Route =
        if (walking) RouteClient.walkRoute(here, dest) else RouteClient.route(here, dest, via)

    private fun begin(dest: Point, r: Route, onFoot: Boolean = false) {
        _preview.value = null
        ended = null
        walking = onFoot
        // Driving off from where you parked: the saved spot is done with.
        if (!onFoot) Parking.spot.value?.let { p ->
            val here = _location.value?.toPoint()
            if (here != null && distanceM(here, p.point) < 200) Parking.clear()
        }
        refreshJob?.cancel(); refreshJob = null
        destination = dest
        _stops.value = emptyList()
        tripStartMs = System.currentTimeMillis(); tripMeters = 0.0; tripTop = 0.0
        tripLast = _location.value; arrivedFired = false
        announcedTraffic.clear()
        setRoute(r)
    }

    private fun stopPoints() = _stops.value.map { it.point }

    /**
     * Add a stop on the way. Stops are kept in the order you'll reach them along the current route.
     * Returns the minutes it adds to the trip.
     */
    suspend fun addStop(place: Place): Int {
        val dest = destination ?: error("Start a route first")
        val here = _location.value?.toPoint() ?: error("No GPS fix yet")
        val r = _route.value
        val ordered = (_stops.value + place).let { list ->
            if (r == null) list else list.sortedBy { nearestIndex(r.points, it.point, 0, r.points.size) }
        }
        val oldArrival = arrivalEpochMs
        val fresh = RouteClient.route(here, dest, ordered.map { it.point })
        _stops.value = ordered
        setRoute(fresh)
        return (((arrivalEpochMs - oldArrival) / 60_000.0).coerceAtLeast(0.0)).let { Math.round(it).toInt() }
    }

    /** Drop the next stop and head straight on. */
    suspend fun skipStop() {
        val dest = destination ?: return
        val here = _location.value?.toPoint() ?: error("No GPS fix yet")
        val rest = _stops.value.drop(1)
        val fresh = RouteClient.route(here, dest, rest.map { it.point })
        _stops.value = rest
        setRoute(fresh)
    }

    /** The part of the route still ahead of you (for "gas on my way"). */
    fun routeAhead(): List<Point> {
        val r = _route.value ?: return emptyList()
        return r.points.drop(routeIndex.coerceIn(0, r.points.size))
    }

    /**
     * "Faster route?" button: ask the router for the best route from here right now
     * (live traffic with a TomTom key). Switches to it and says how much it saves.
     */
    suspend fun checkFaster() {
        val dest = destination ?: return
        val here = _location.value?.toPoint() ?: error("No GPS fix yet")
        val oldArrival = arrivalEpochMs
        val fresh = routeFrom(here, dest, stopPoints())
        val newArrival = System.currentTimeMillis() + (fresh.durationS * 1000).toLong()
        val savedMin = ((oldArrival - newArrival) / 60_000L).toInt()
        setRoute(fresh)
        _alerts.tryEmit(
            if (savedMin >= 1) "Faster route found: saves $savedMin min" else "You're on the fastest route"
        )
    }

    /** Re-route to the current destination now (e.g. after route options changed). */
    fun recalculate() {
        val here = _location.value?.toPoint() ?: return
        if (destination != null && !rerouting) reroute(here)
    }

    /** End the route. It can be brought back with [undoEnd] for a few seconds. */
    fun clear() {
        _preview.value = null
        val r = _route.value; val d = destination
        ended = if (r != null && d != null && !arrivedFired) Ended(
            r, d, destinationName, _stops.value, walking, tripStartMs, tripMeters, tripTop, System.currentTimeMillis(),
        ) else null
        walking = false
        refreshJob?.cancel(); refreshJob = null
        destination = null
        destinationName = null
        tripLast = null
        _stops.value = emptyList()
        _lanes.value = null
        _speedLimitKmh.value = null
        limitLookupAt = null
        _route.value = null
        _instruction.value = null
        _distanceToNext.value = null
        _eta.value = null
    }

    val canUndoEnd: Boolean get() = ended?.let { System.currentTimeMillis() - it.at < UNDO_MS } == true

    /** Bring back the route that was just ended (same trip numbers). False if it's too late. */
    fun undoEnd(): Boolean {
        val e = ended?.takeIf { canUndoEnd } ?: return false
        ended = null
        destination = e.destination; destinationName = e.name; walking = e.walking
        _stops.value = e.stops
        tripStartMs = e.tripStartMs; tripMeters = e.tripMeters; tripTop = e.tripTop
        tripLast = _location.value; arrivedFired = false
        setRoute(e.route)
        return true
    }

    private fun setRoute(r: Route) {
        stepIndex = if (r.steps.size > 1) 1 else 0 // skip "depart"
        offRouteCount = 0
        routeIndex = _location.value?.let { nearestIndex(r.points, it.toPoint(), 0, r.points.size) } ?: 0
        arrivalEpochMs = System.currentTimeMillis() + (r.durationS * 1000).toLong()
        _route.value = r
        _eta.value = formatEta(r)
        _location.value?.let { track(it, r) }
        if (RouteClient.hasTraffic && refreshJob == null && !walking) startTrafficRefresh()
    }

    /**
     * Every 5 min, re-ask TomTom for the best route from here with live traffic.
     * Always adopt it (keeps ETA honest); announce if it beats the old ETA by 2+ min.
     */
    private fun startTrafficRefresh() {
        refreshJob = scope.launch {
            while (isActive) {
                delay(REFRESH_MS)
                val dest = destination ?: break
                val here = _location.value?.toPoint() ?: continue
                if (rerouting) continue
                try {
                    val oldArrival = arrivalEpochMs
                    val fresh = routeFrom(here, dest, stopPoints())
                    val newArrival = System.currentTimeMillis() + (fresh.durationS * 1000).toLong()
                    val savedMin = ((oldArrival - newArrival) / 60_000L).toInt()
                    setRoute(fresh)
                    if (savedMin >= 2) _alerts.tryEmit("Faster route found: saves $savedMin min")
                } catch (_: Exception) {
                    // network blip; try again next cycle
                }
            }
        }
    }

    private fun formatEta(r: Route): String {
        val t = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US)
            .format(java.util.Date(arrivalEpochMs))
        val delayMin = (r.trafficDelayS / 60).toInt()
        val stops = _stops.value.size
        return listOfNotNull(
            "ETA $t",
            if (stops > 0) if (stops == 1) "1 stop" else "$stops stops" else null,
            if (delayMin >= 1) "+$delayMin min traffic" else null,
        ).joinToString(" · ")
    }

    private fun track(loc: Location, r: Route) {
        val here = loc.toPoint()
        trackProgress(here, r)
        // Reached the next stop: tick it off and keep going.
        _stops.value.firstOrNull()?.let { stop ->
            if (distanceM(here, stop.point) < 60) {
                _stops.value = _stops.value.drop(1)
                _eta.value = formatEta(r)
                _alerts.tryEmit("Reached ${stop.name}")
            }
        }
        if (r.steps.isEmpty()) return
        var d = distanceM(here, r.steps[stepIndex].location)
        val threshold = max(30.0, loc.speed * 2.0)
        while (d < threshold && stepIndex < r.steps.lastIndex) {
            stepIndex++
            d = distanceM(here, r.steps[stepIndex].location)
        }
        val arrived = stepIndex == r.steps.lastIndex && d < 30
        _instruction.value = if (arrived) "You have arrived" else r.steps[stepIndex].text
        if (arrived && !arrivedFired) {
            arrivedFired = true
            if (walking) {
                // Back at the car: nothing to log, and the saved spot is done with.
                Parking.clear()
                _alerts.tryEmit("You're back at your car")
                clear(); ended = null
                return
            }
            val trip = TripSummary(destinationName, System.currentTimeMillis() - tripStartMs, tripMeters, tripTop)
            Stats.record(trip)
            Parking.save(here, auto = true)
            _arrived.tryEmit(trip)
        }
        _distanceToNext.value = if (arrived) null else d

        // Off-route: >80 m from the line for 4 consecutive fixes -> reroute.
        if (!arrived && distanceToLineM(here, r.points) > 80) offRouteCount++ else offRouteCount = 0
        if (offRouteCount >= 4 && !rerouting) reroute(here)
    }

    /** Updates [routeIndex], the speed limit and upcoming lanes from where you are on the line. */
    private fun trackProgress(here: Point, r: Route) {
        if (r.points.size < 2) return
        // Search a window around the last index (fast, and can't jump to a far loop of the route).
        routeIndex = nearestIndex(r.points, here, (routeIndex - 5).coerceAtLeast(0),
            (routeIndex + 80).coerceAtMost(r.points.size))
        val i = routeIndex
        val now = System.currentTimeMillis()
        if (now - lastEtaUpdateMs > 20_000 && r.cumulativeM.isNotEmpty()) {
            lastEtaUpdateMs = now
            val total = r.cumulativeM.last()
            if (total > 0) {
                val left = (total - r.cumulativeM[i]).coerceAtLeast(0.0)
                arrivalEpochMs = now + (r.durationS * left / total * 1000).toLong()
                _eta.value = formatEta(r)
            }
        }
        _speedLimitKmh.value = r.speedLimits.firstOrNull { i >= it.start && i < it.end }?.kmh

        val cum = r.cumulativeM
        // Next junction where lane choice matters, within ~700 m ahead (until you pass it).
        _lanes.value = r.lanes.firstOrNull { sec ->
            sec.end > i && cum[sec.start.coerceIn(0, cum.lastIndex)] - cum[i] < 700 &&
                sec.lanes.size > 1 && sec.lanes.any { it.follow != null } && sec.lanes.any { it.follow == null }
        }?.lanes

        // Warn once about slowdowns coming up: ~1 mi ahead in town, ~2 mi at highway speed.
        val lookahead = if ((_location.value?.speed ?: 0f) > 20f) 3200.0 else 1600.0
        for (t in r.traffic) {
            val start = t.start.coerceIn(0, cum.lastIndex)
            if (start <= i) continue
            val ahead = cum[start] - cum[i]
            if (ahead > lookahead) break
            val p = r.points[start]
            val key = String.format(java.util.Locale.US, "%.3f,%.3f", p.latitude(), p.longitude())
            if (key in announcedTraffic) continue
            val mins = (t.delayS + 30) / 60
            val what = when (t.category) {
                "ROAD_CLOSURE" -> "Road closed ahead"
                "ROAD_WORK" -> "Road work ahead"
                "JAM" -> when {
                    t.magnitude >= 3 || mins >= 5 -> "Heavy traffic ahead"
                    mins >= 1 -> "Slow traffic ahead"
                    else -> null
                }
                else -> if (mins >= 2) "Slowdown ahead" else null
            } ?: continue
            announcedTraffic += key
            _alerts.tryEmit("$what in ${spokenDistance(ahead)}" + if (mins >= 1) ", adds $mins min" else "")
            break
        }
    }

    /** Snapshot for the ride dashboard; null when not navigating. */
    fun liveTrip(): TripLive? {
        val r = _route.value ?: return null
        val cum = r.cumulativeM
        val total = cum.lastOrNull()?.takeIf { it > 0 } ?: r.distanceM
        val i = routeIndex.coerceIn(0, (cum.size - 1).coerceAtLeast(0))
        val remaining = if (cum.isEmpty()) r.distanceM else (total - cum[i]).coerceAtLeast(0.0)
        val now = System.currentTimeMillis()
        return TripLive(
            destination = destinationName,
            elapsedMs = now - tripStartMs,
            drivenM = tripMeters,
            topSpeedMs = tripTop,
            speedMs = _location.value?.takeIf { it.hasSpeed() }?.speed?.toDouble() ?: 0.0,
            remainingM = remaining,
            remainingS = ((arrivalEpochMs - now) / 1000.0).coerceAtLeast(0.0),
            arrivalEpochMs = arrivalEpochMs,
            trafficDelayS = r.trafficDelayS,
            stops = _stops.value,
            progress = if (total > 0) (1 - remaining / total).toFloat().coerceIn(0f, 1f) else 0f,
        )
    }

    /** Wait (up to [timeoutMs]) for a GPS fix, e.g. when another app hands us an address at launch. */
    suspend fun awaitFix(timeoutMs: Long = 15_000): Point? =
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            _location.first { it != null }!!.toPoint()
        }

    private fun nearestIndex(line: List<Point>, p: Point, from: Int, to: Int): Int {
        var best = from; var bestD = Double.MAX_VALUE
        for (i in from until to) {
            val d = distanceM(p, line[i])
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    private fun reroute(from: Point) {
        val dest = destination ?: return
        rerouting = true
        _instruction.value = "Recalculating…"
        scope.launch {
            try {
                setRoute(routeFrom(from, dest, stopPoints()))
            } catch (_: Exception) {
                // keep old route; will retry on next off-route streak
            } finally {
                offRouteCount = 0
                rerouting = false
            }
        }
    }

    // --- geometry helpers (equirectangular; plenty accurate at street scale) ---

    fun Location.toPoint(): Point = Point.fromLngLat(longitude, latitude)

    private fun distanceM(a: Point, b: Point): Double {
        val k = cos(Math.toRadians(a.latitude()))
        val dx = (b.longitude() - a.longitude()) * k * 111_320.0
        val dy = (b.latitude() - a.latitude()) * 110_540.0
        return hypot(dx, dy)
    }

    private fun distanceToLineM(p: Point, line: List<Point>): Double {
        if (line.size < 2) return 0.0
        val k = cos(Math.toRadians(p.latitude()))
        fun x(q: Point) = (q.longitude() - p.longitude()) * k * 111_320.0
        fun y(q: Point) = (q.latitude() - p.latitude()) * 110_540.0
        var best = Double.MAX_VALUE
        for (i in 0 until line.size - 1) {
            val ax = x(line[i]); val ay = y(line[i])
            val bx = x(line[i + 1]); val by = y(line[i + 1])
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else ((-ax * dx - ay * dy) / len2).coerceIn(0.0, 1.0)
            val d = hypot(ax + t * dx, ay + t * dy)
            if (d < best) best = d
        }
        return best
    }
}
