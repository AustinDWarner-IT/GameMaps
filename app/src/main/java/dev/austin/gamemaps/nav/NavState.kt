package dev.austin.gamemaps.nav

import dev.austin.gamemaps.offline.OfflineMaps
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import android.location.Location
import dev.austin.gamemaps.settings.Settings
import dev.austin.gamemaps.weather.RouteWeather
import dev.austin.gamemaps.weather.Weather
import dev.austin.gamemaps.weather.WeatherAt
import dev.austin.gamemaps.weather.WeatherKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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

    /** Fires when a new trip begins (not on reroutes or refreshes), for the start-of-trip camera swoop. */
    private val _tripStarted = MutableSharedFlow<Route>(extraBufferCapacity = 1)
    val tripStarted: SharedFlow<Route> = _tripStarted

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
    private var stopsMade = 0
    /** Traffic spots already announced (by location, so route refreshes don't repeat them). */
    private val announcedTraffic = HashSet<String>()

    /** Construction, closures, crashes and hazards still ahead on the route (TomTom key only), nearest first. */
    private val _incidents = MutableStateFlow<List<RouteIncident>>(emptyList())
    val incidents: StateFlow<List<RouteIncident>> = _incidents
    private var incidentJob: Job? = null
    /** True once this route's incidents arrived (then they replace the road-work traffic warnings). */
    private var incidentsLoaded = false
    /** Everything last fetched, so a new route can place it again right away (distances differ per route). */
    private var rawIncidents: List<Incident> = emptyList()
    /** Incidents already spoken (by id, so route refreshes don't repeat them). */
    private val announcedIncidents = HashSet<String>()

    /** Traffic lights and stop signs still ahead on the route, nearest first. */
    private val _signals = MutableStateFlow<List<RouteSignal>>(emptyList())
    val signals: StateFlow<List<RouteSignal>> = _signals
    /** Lights and signs downloaded this session, and the map tiles they cover. */
    private val knownSignals = HashMap<Long, RoadSignal>()
    private val signalTiles = HashSet<Signals.Tile>()
    private var signalJob: Job? = null
    private var signalRetryAt = 0L
    /** The route [_signals] was worked out for. */
    private var signalRoute: Route? = null

    /** The light or stop sign you turn at next, when there's no mistaking which one (null otherwise). */
    private val _turnAt = MutableStateFlow<SignalKind?>(null)
    val turnAt: StateFlow<SignalKind?> = _turnAt
    /** The instruction as shown and spoken: "At the light, turn left onto Main St". */
    val guidance: StateFlow<String?> = _instruction.combine(_turnAt) { t, at -> t?.let { Signals.phrase(it, at) } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** Time and distance left, with how bad the traffic ahead is (null when not navigating). */
    private val _timeLeft = MutableStateFlow<TimeLeft?>(null)
    val timeLeft: StateFlow<TimeLeft?> = _timeLeft

    // License plate cameras: shown and counted, never announced.
    /** Cameras still ahead on the route being driven. */
    private val _tripCameras = MutableStateFlow<List<RouteCamera>>(emptyList())
    /** Cameras to draw: along the route choice you're looking at, or still ahead on the drive. */
    val cameras: StateFlow<List<RouteCamera>> = _preview.combine(_tripCameras) { p, t ->
        if (p != null) p.cameras?.getOrNull(p.selected).orEmpty() else t
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())
    private val knownCameras = HashMap<Long, PlateCamera>()
    private val cameraTiles = HashSet<Signals.Tile>()
    private val cameraLock = kotlinx.coroutines.sync.Mutex()
    /** What you've gone by and what's ahead this trip. */
    private var cameraTrip = CameraTrip()
    private var cameraJob: Job? = null
    private var cameraRetryAt = 0L
    /** The route the camera job is for. */
    private var cameraJobRoute: Route? = null
    private var camerasComplete = false

    // Weather where you'll be when you get there.
    /** The spot just passed and everything ahead. */
    private var tripWeather: List<WeatherAt> = emptyList()
    private val _weatherAhead = MutableStateFlow<List<WeatherAt>>(emptyList())
    /** Forecast to draw: along the route choice you're looking at, or still ahead on the drive. */
    val weather: StateFlow<List<WeatherAt>> = _preview.combine(_weatherAhead) { p, t ->
        if (p != null) RouteWeather.toDraw(p.weather[p.selected].orEmpty(), 0.0) else t
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())
    private var weatherJob: Job? = null
    /** The route [tripWeather] was measured on. */
    private var weatherRoute: Route? = null
    private var weatherAtMs = 0L
    private var weatherRetryAt = 0L
    /** Kinds already spoken this trip. */
    private val announcedWeather = HashSet<WeatherKind>()

    /** Where this trip went and how fast, for the replay. */
    private var trail = TripTrail()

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
        val cameraTrip: CameraTrip, val trail: TripTrail,
    )
    private var ended: Ended? = null
    private const val UNDO_MS = 20_000L

    /** Last reliable heading in degrees; held while stopped so the map doesn't spin. */
    var heading = 0f
        private set

    /** Shown as a "Rerouting…" banner while a new route from where you are is fetched. */
    private val _rerouting = MutableStateFlow(false)
    val rerouting: StateFlow<Boolean> = _rerouting

    /** True while the vehicle is moving (gates parked-only screens on the car). */
    private val _moving = MutableStateFlow(false)
    val moving: StateFlow<Boolean> = _moving
    private var stillSinceMs = 0L

    /** Latest snap-to-road result (marker position, road, carriageway). */
    var snap: Snap? = null
        private set

    // GPS quality: under stacked interchanges the fix drops out or jumps; hold decisions until clear.
    private var lastFixMs = 0L
    private var degradedUntilMs = 0L
    private var goodFixes = 0

    // Off-route evidence, counted at most once a second (fixes can come 10x a second).
    private var lastOffCheckMs = 0L
    private var wrongWayCount = 0
    private var parallelSinceMs = 0L
    private var lastRerouteMs = 0L
    private const val REROUTE_COOLDOWN_MS = 10_000L
    private const val OFF_ROUTE_M = 40.0

    // Arrival: closest you got to the destination, and the pending auto-clear.
    private var minDestM = Double.MAX_VALUE
    private var arrivalJob: Job? = null
    /** True from arriving until the route is cleared a few seconds later. */
    var justArrived = false
        private set

    private var destination: Point? = null
    private var stepIndex = 0
    private var offRouteCount = 0
    private var reroutingBusy = false

    /** On a way back worked out without signal: keep trying for a proper route (with traffic). */
    private var signalWait: Job? = null
    private var noMapToldMs = 0L
    /** The route whose map is being kept, and how far along it that reaches. */
    private var keptRoute: Route? = null
    private var keptToM = 0.0
    private var keepCheckMs = 0L

    private var lastMoved: Location? = null

    /** Index of the route point you're nearest to (your progress along the line). */
    private var routeIndex = 0
    /** Exact meters along the route (between points too, which can be far apart on straight roads). */
    private var routeAtM = 0.0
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

        val nowMs = android.os.SystemClock.elapsedRealtime()
        // Moving / parked, with a little hysteresis so a red light doesn't count as parked.
        val sp = if (loc.hasSpeed()) loc.speed else 0f
        if (sp > 2.5f) { _moving.value = true; stillSinceMs = 0L }
        else if (sp < 1f) {
            if (stillSinceMs == 0L) stillSinceMs = nowMs
            if (nowMs - stillSinceMs > 3_000) _moving.value = false
        }

        // Snap to the road, then let the 60 fps motion engine glide to it.
        val r0 = _route.value
        val sn = RoadSnap.snap(loc, if (sp > 1.5f || heading != 0f) heading.toDouble() else null, r0, routeIndex)
        snap = sn
        val gap = lastFixMs != 0L && nowMs - lastFixMs > 2_500
        lastFixMs = nowMs
        val bad = loc.accuracy > 30f || gap || sn.stacked
        if (bad) { degradedUntilMs = nowMs + 5_000; goodFixes = 0 } else goodFixes++
        // A wild fix under a deck: keep coasting on the last good motion instead of jumping.
        val wild = loc.accuracy > 60f && Motion.pose != null
        if (!wild) Motion.onFix(loc, sn, sn.roadBearing ?: heading.toDouble(), r0, holdLonger = sn.stacked || bad)
        _location.value = loc
        if (_route.value != null) {
            tripLast?.let { prev ->
                val d = prev.distanceTo(loc).toDouble()
                if (d < 300 && loc.accuracy < 40) tripMeters += d
            }
            tripLast = loc
            if (loc.hasSpeed()) tripTop = maxOf(tripTop, loc.speed.toDouble())
            if (loc.accuracy < 40 && !walking) trail.add(sn.lat, sn.lon, sp.toDouble())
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

    /** Route to [place] through [via], in that order (a planned trip). */
    suspend fun navigateTo(place: Place, via: List<Place>) {
        val here = _location.value?.toPoint() ?: error("No GPS fix yet")
        val r = RouteClient.route(here, place.point, via.map { it.point })
        begin(place.point, r)
        destinationName = place.name
        _stops.value = via
        _eta.value = formatEta(r)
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
        loadPreviewCameras(place, routes)
        loadPreviewWeather()
    }

    /** Same, for a typed address. */
    suspend fun previewTo(query: String) {
        val here = _location.value?.toPoint() ?: error("No GPS fix yet")
        val dest = RouteClient.geocode(query, here) ?: error("Couldn't find \"$query\"")
        previewTo(Place(query.replaceFirstChar { it.uppercase() }, "", dest, SearchClient.distance(here, dest)))
    }

    fun selectPreview(index: Int) {
        val p = _preview.value ?: return
        if (index in p.routes.indices && index != p.selected) {
            _preview.value = p.copy(selected = index)
            loadPreviewWeather()
        }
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
        if (walking) RouteClient.walkRoute(here, dest)
        else RouteClient.route(here, dest, via, heading.toDouble().takeIf { (_location.value?.speed ?: 0f) > 2f })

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
        signalWait?.cancel(); signalWait = null
        destination = dest
        _stops.value = emptyList()
        tripStartMs = System.currentTimeMillis(); tripMeters = 0.0; tripTop = 0.0
        tripLast = _location.value; arrivedFired = false; stopsMade = 0
        arrivalJob?.cancel(); arrivalJob = null; justArrived = false
        announcedTraffic.clear()
        announcedIncidents.clear()
        clearCameras(); cameraTrip = CameraTrip()
        clearWeather(); announcedWeather.clear()
        trail = TripTrail()
        setRoute(r)
        _tripStarted.tryEmit(r)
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

    /**
     * Visit the stops in exactly this order (then the destination). Re-routes from where you are.
     * Use it to reorder mid-trip: gas first, then the mall, then home.
     */
    suspend fun setStops(order: List<Place>) {
        val dest = destination ?: error("Start a route first")
        val here = _location.value?.toPoint() ?: error("No GPS fix yet")
        val fresh = routeFrom(here, dest, order.map { it.point })
        _stops.value = order
        setRoute(fresh)
    }

    /** Move stop [index] earlier (-1) or later (+1) in the trip. */
    suspend fun moveStop(index: Int, delta: Int) {
        val list = _stops.value.toMutableList()
        val to = index + delta
        if (index !in list.indices || to !in list.indices) return
        list.add(to, list.removeAt(index))
        setStops(list)
    }

    suspend fun removeStop(index: Int) {
        val list = _stops.value.toMutableList()
        if (index !in list.indices) return
        list.removeAt(index)
        setStops(list)
    }

    /**
     * Make stop [index] where the trip ends. The old destination becomes the last stop before it,
     * so nothing is lost (remove it if you don't need it anymore).
     */
    suspend fun makeFinal(index: Int) {
        val list = _stops.value.toMutableList()
        val oldDest = destination ?: return
        if (index !in list.indices) return
        val newFinal = list.removeAt(index)
        list.add(Place(destinationName ?: "Previous destination", "", oldDest, null))
        val here = _location.value?.toPoint() ?: error("No GPS fix yet")
        val fresh = routeFrom(here, newFinal.point, list.map { it.point })
        destination = newFinal.point
        destinationName = newFinal.name
        _stops.value = list
        minDestM = Double.MAX_VALUE
        setRoute(fresh)
    }

    /** Final destination as a place (for stop lists). */
    fun destinationPlace(): Place? = destination?.let { Place(destinationName ?: "Destination", "", it, null) }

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
        if (destination != null && !reroutingBusy) reroute(here)
    }

    /** End the route. It can be brought back with [undoEnd] for a few seconds. */
    fun clear() {
        _preview.value = null
        val r = _route.value; val d = destination
        ended = if (r != null && d != null && !arrivedFired) Ended(
            r, d, destinationName, _stops.value, walking, tripStartMs, tripMeters, tripTop, System.currentTimeMillis(),
            cameraTrip, trail,
        ) else null
        walking = false
        refreshJob?.cancel(); refreshJob = null
        signalWait?.cancel(); signalWait = null
        arrivalJob?.cancel(); arrivalJob = null
        justArrived = false
        _rerouting.value = false
        destination = null
        destinationName = null
        tripLast = null
        _stops.value = emptyList()
        _lanes.value = null
        _speedLimitKmh.value = null
        incidentJob?.cancel(); incidentJob = null
        _incidents.value = emptyList(); incidentsLoaded = false; rawIncidents = emptyList()
        clearSignals()
        clearCameras()
        clearWeather()
        _timeLeft.value = null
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
        cameraTrip = e.cameraTrip; trail = e.trail
        tripLast = _location.value; arrivedFired = false
        setRoute(e.route)
        return true
    }

    private fun setRoute(r: Route) {
        stepIndex = if (r.steps.size > 1) 1 else 0 // skip "depart"
        offRouteCount = 0; wrongWayCount = 0; parallelSinceMs = 0L
        minDestM = Double.MAX_VALUE
        routeIndex = _location.value?.let { nearestIndex(r.points, it.toPoint(), 0, r.points.size) } ?: 0
        arrivalEpochMs = System.currentTimeMillis() + (r.durationS * 1000).toLong()
        _route.value = r
        _eta.value = formatEta(r)
        _location.value?.let { track(it, r) }
        if (RouteClient.hasTraffic && refreshJob == null && !walking) startTrafficRefresh()
        loadIncidents(r)
        keepMap(r)
    }

    /** Keeps the streets for the next 60 miles or so on the phone, topping up as you go. */
    private fun keepMap(r: Route) {
        if (!Settings.saveRouteMap.value || walking) return
        val total = r.cumulativeM.lastOrNull() ?: return
        val missing = OfflineMaps.routeMapUnfinished
        if (keptRoute === r && !missing && (keptToM >= total || routeAtM < keptToM - 40_000)) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (keptRoute === r || !OfflineMaps.online()) { // not on every GPS fix
            if (now - keepCheckMs < 60_000) return
            keepCheckMs = now
            if (!OfflineMaps.online()) return
        }
        keptRoute = r; keptToM = routeAtM + 100_000
        OfflineMaps.saveAlong(r, routeAtM, keptToM)
    }

    /**
     * Incidents along [r] from where you are (TomTom key only). Runs on every new route, so the
     * 5-minute traffic refresh keeps them current too.
     */
    private fun loadIncidents(r: Route) {
        incidentJob?.cancel()
        if (!RouteClient.hasTraffic || walking) { _incidents.value = emptyList(); incidentsLoaded = false; return }
        val fromM = routeAtM
        suspend fun place(found: List<Incident>) {
            val ahead = withContext(Dispatchers.Default) { Incidents.along(found, r.points, r.cumulativeM) }
            if (_route.value === r) _incidents.value = ahead.filter { it.atM > routeAtM - 30.0 }
        }
        incidentJob = scope.launch {
            try {
                if (rawIncidents.isNotEmpty()) place(rawIncidents) // what we know, measured on the new route
                val found = RouteClient.incidents(Incidents.boxes(r.points, r.cumulativeM, fromM))
                if (_route.value !== r) return@launch
                rawIncidents = found
                place(found)
                incidentsLoaded = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // network blip: keep what we had; the next refresh tries again
            }
        }
    }

    private fun clearSignals() {
        signalJob?.cancel(); signalJob = null
        signalRoute = null
        if (_signals.value.isNotEmpty()) _signals.value = emptyList()
        _turnAt.value = null
    }

    /**
     * Keeps the lights and stop signs for the next few miles loaded. Each patch of map is downloaded
     * once and kept, so reroutes and refreshes just place them again.
     */
    private fun trackSignals(r: Route) {
        if (!Settings.signals.value || walking) { if (signalRoute != null) clearSignals(); return }
        val left = _signals.value.filter { it.atM > routeAtM - 5.0 }
        if (signalRoute === r && left.size != _signals.value.size) _signals.value = left
        if (signalJob?.isActive == true && signalRoute === r) return

        val now = System.currentTimeMillis()
        val missing = Signals.tiles(r.points, r.cumulativeM, routeAtM, routeAtM + 6_000).any { it !in signalTiles }
        val fetch = missing && now >= signalRetryAt
        if (signalRoute === r && !fetch) return
        signalJob?.cancel()
        signalRoute = r
        signalJob = scope.launch {
            placeSignals(r)
            if (!fetch) return@launch
            val want = Signals.tiles(r.points, r.cumulativeM, routeAtM, routeAtM + 10_000).filter { it !in signalTiles }.take(16)
            try {
                val found = RouteClient.signals(want)
                if (signalTiles.size > 300) { signalTiles.clear(); knownSignals.clear() }
                found.forEach { knownSignals[it.id] = it }
                signalTiles += want
                placeSignals(r)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                signalRetryAt = System.currentTimeMillis() + 60_000 // free server busy or no signal: try again in a minute
            }
        }
    }

    private suspend fun placeSignals(r: Route) {
        val known = knownSignals.values.toList()
        val placed = withContext(Dispatchers.Default) { Signals.along(known, r.points, r.cumulativeM) }
        if (_route.value === r) _signals.value = placed.filter { it.atM > routeAtM - 5.0 }
    }

    private fun clearWeather() {
        weatherJob?.cancel(); weatherJob = null
        weatherRoute = null; weatherAtMs = 0L; weatherRetryAt = 0L
        showWeather(emptyList())
    }

    private fun showWeather(list: List<WeatherAt>) {
        tripWeather = RouteWeather.remaining(list, routeAtM)
        val ahead = RouteWeather.toDraw(tripWeather, routeAtM)
        if (ahead != _weatherAhead.value) _weatherAhead.value = ahead
    }

    /** Forecast for the route choice you're looking at (each one is asked for once). */
    private fun loadPreviewWeather() {
        val p = _preview.value ?: return
        if (!Settings.routeWeather.value || p.selected in p.weather) return
        val i = p.selected; val r = p.route
        scope.launch {
            try {
                val list = Weather.along(RouteWeather.samples(r.points, r.cumulativeM, r.durationS, 0.0, System.currentTimeMillis()))
                _preview.value?.let { if (it.place === p.place && it.routes === p.routes) _preview.value = it.copy(weather = it.weather + (i to list)) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // no signal: the drive itself tries again
            }
        }
    }

    /**
     * Keeps the forecast for the rest of the drive: looked up at the start, again every 15 minutes
     * (arrival times drift), and after a reroute once the last one is a few minutes old.
     */
    private fun trackWeather(r: Route) {
        if (!Settings.routeWeather.value || walking) { if (weatherRoute != null) clearWeather(); return }
        if (weatherRoute === r) showWeather(tripWeather)
        val now = System.currentTimeMillis()
        val age = now - weatherAtMs
        val fetch = now >= weatherRetryAt && (age > 15 * 60_000L || (weatherRoute !== r && age > 4 * 60_000L))
        if (weatherRoute !== r) {
            weatherRoute = r
            weatherJob?.cancel()
            showWeather(RouteWeather.replace(tripWeather, r.points, r.cumulativeM))
        } else if (weatherJob?.isActive == true) return
        if (!fetch) return
        val leftS = ((arrivalEpochMs - now) / 1000.0).coerceAtLeast(60.0)
        val total = r.cumulativeM.last()
        // Scale so the time left matches the live arrival time, traffic included.
        val wholeS = leftS * total / (total - routeAtM).coerceAtLeast(1.0)
        val samples = RouteWeather.samples(r.points, r.cumulativeM, wholeS, routeAtM, now)
        if (samples.isEmpty()) return
        weatherJob = scope.launch {
            val list = try { Weather.along(samples) } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                weatherRetryAt = System.currentTimeMillis() + 60_000
                return@launch
            }
            if (_route.value !== r) return@launch
            weatherAtMs = System.currentTimeMillis()
            showWeather(list)
            // Not over the first turn instruction.
            delay((tripStartMs + 9_000 - System.currentTimeMillis()).coerceAtLeast(0))
            val kind = list.firstOrNull { it.kind != null }?.kind ?: return@launch
            if (_route.value === r && announcedWeather.add(kind)) {
                RouteWeather.spoken(list, System.currentTimeMillis())?.let { _alerts.tryEmit(it) }
            }
        }
    }

    private fun clearCameras() {
        cameraJob?.cancel(); cameraJob = null
        cameraJobRoute = null; camerasComplete = false
        cameraTrip.unplace()
        if (_tripCameras.value.isNotEmpty()) _tripCameras.value = emptyList()
    }

    /** Downloads the cameras for [tiles] that aren't here yet. The free server is asked for a few dozen at a time. */
    private suspend fun ensureCameras(tiles: Set<Signals.Tile>) = cameraLock.withLock {
        for (chunk in tiles.filter { it !in cameraTiles }.chunked(30)) {
            RouteClient.cameras(chunk).forEach { knownCameras[it.id] = it }
            cameraTiles += chunk
        }
    }

    /** Counts the cameras on each route choice. No count is shown if they can't be loaded. */
    private fun loadPreviewCameras(place: Place, routes: List<Route>) {
        if (!Settings.cameras.value) return
        scope.launch {
            try {
                ensureCameras(withContext(Dispatchers.Default) {
                    routes.flatMapTo(LinkedHashSet()) { Cameras.tiles(it.points, it.cumulativeM) }
                })
                val known = knownCameras.values.toList()
                val found = withContext(Dispatchers.Default) { routes.map { Cameras.along(known, it.points, it.cumulativeM) } }
                _preview.value?.let { if (it.place === place && it.routes === routes) _preview.value = it.copy(cameras = found) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // server busy or no signal: the drive itself tries again
            }
        }
    }

    /** Ticks off the cameras you go by and keeps the ones ahead up to date. */
    private fun trackCameras(here: Point, r: Route) {
        if (walking) return
        // Turned off: drop the icons, but keep noting where you drive so turning it on counts the whole trip.
        val on = Settings.cameras.value
        if (!on && cameraJobRoute != null) clearCameras()
        if ((_location.value?.accuracy ?: 0f) < 40) {
            cameraTrip.move(knownCameras.values, here, r, routeAtM, onLine = offRouteCount == 0)
            if (cameraTrip.route === r) _tripCameras.value = cameraTrip.ahead
        }
        if (!on) return
        if (cameraJobRoute === r && (cameraJob?.isActive == true || camerasComplete || System.currentTimeMillis() < cameraRetryAt)) return
        cameraJob?.cancel()
        cameraJobRoute = r; camerasComplete = false
        cameraJob = scope.launch {
            try {
                val tiles = withContext(Dispatchers.Default) { Cameras.tiles(r.points, r.cumulativeM) }
                val loaded = cameraTiles.containsAll(tiles)
                placeCameras(r, complete = loaded) // what we know already, right away
                if (loaded) return@launch
                ensureCameras(tiles)
                placeCameras(r, complete = true)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                cameraRetryAt = System.currentTimeMillis() + 60_000
            }
        }
    }

    private suspend fun placeCameras(r: Route, complete: Boolean) {
        val trip = cameraTrip
        val known = knownCameras.values.toList(); val driven = trip.trail
        val (onRoute, behind) = withContext(Dispatchers.Default) {
            Cameras.along(known, r.points, r.cumulativeM) to Cameras.along(known, driven, Cameras.cumulative(driven))
        }
        if (_route.value !== r || trip !== cameraTrip) return
        trip.place(r, onRoute, behind, routeAtM)
        camerasComplete = complete
        _tripCameras.value = trip.ahead
    }

    private fun cameraCount(): CameraCount? =
        if (!Settings.cameras.value || walking || cameraTrip.route == null) null
        else CameraCount(cameraTrip.passedCount, cameraTrip.ahead.size, camerasComplete)

    /** What you turn at for the current step, e.g. LIGHT (null when it isn't clear-cut). */
    private fun signalAtTurn(r: Route): SignalKind? {
        if (signalRoute !== r || _signals.value.isEmpty()) return null
        val cut = dev.austin.gamemaps.map.RouteTrim.locate(r.points, r.steps[stepIndex].location, routeIndex) ?: return null
        return Signals.atTurn(_signals.value, routeAtM, metersAt(r, cut))
    }

    private fun metersAt(r: Route, cut: dev.austin.gamemaps.map.RouteTrim.Cut): Double {
        val cum = r.cumulativeM
        return cum[cut.segment] + cut.t * (cum[cut.segment + 1] - cum[cut.segment])
    }

    private fun updateTimeLeft(r: Route) {
        val total = r.cumulativeM.lastOrNull() ?: return
        val leftS = ((arrivalEpochMs - System.currentTimeMillis()) / 1000.0).coerceAtLeast(0.0)
        val level = if (!RouteClient.hasTraffic || walking) TrafficLevel.UNKNOWN
            else TimeLeft.level(leftS, TimeLeft.delayAhead(r, routeAtM))
        _timeLeft.value = TimeLeft(Math.round(leftS / 60).toInt().coerceAtLeast(1), (total - routeAtM).coerceAtLeast(0.0), level)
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
                if (reroutingBusy) continue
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

    /** GPS is unreliable right now (stacked interchange, tunnel, dropout): don't reroute or arrive on it. */
    private fun gpsUnsettled(): Boolean =
        android.os.SystemClock.elapsedRealtime() < degradedUntilMs || goodFixes < 3

    private fun track(loc: Location, r: Route) {
        val raw = loc.toPoint()
        val here = snap?.let { Point.fromLngLat(it.lon, it.lat) } ?: raw
        trackProgress(here, r)
        // Reached the next stop: tick it off and keep going.
        _stops.value.firstOrNull()?.let { stop ->
            if (distanceM(here, stop.point) < 60) {
                _stops.value = _stops.value.drop(1)
                _eta.value = formatEta(r)
                stopsMade++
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
        // Arrived: within ~30 m of the destination, or went past it and are slowing / stopped.
        val dest = destination ?: r.points.last()
        val toDest = distanceM(here, dest)
        if (toDest < minDestM) minDestM = toDest
        val cum = r.cumulativeM
        val leftM = if (cum.isNotEmpty()) cum.last() - cum[routeIndex.coerceIn(0, cum.lastIndex)] else toDest
        val passed = minDestM < 150 && toDest > minDestM + 10 && leftM < 80
        val arrived = arrivedFired || toDest < 30 ||
            (passed && loc.speed < 5f) || (stepIndex == r.steps.lastIndex && d < 30)
        _turnAt.value = signalAtTurn(r) // before the instruction, so voice and cards have it in time
        _instruction.value = if (arrived) "Arrived at ${destinationName ?: "your destination"}" else r.steps[stepIndex].text
        if (arrived && !arrivedFired) {
            arrivedFired = true
            if (walking) {
                // Back at the car: nothing to log, and the saved spot is done with.
                Parking.clear()
                _alerts.tryEmit("You're back at your car")
                clear(); ended = null
                return
            }
            val now = System.currentTimeMillis()
            val trip = TripSummary(destinationName, now - tripStartMs, tripMeters, tripTop,
                cameraCount()?.takeIf { it.complete }?.passed, endedAt = now, stops = stopsMade)
            Stats.record(trip)
            Replays.save(trail.finish(trip, now))
            Parking.save(here, auto = true)
            _arrived.tryEmit(trip)
            _alerts.tryEmit("Arrived at ${destinationName ?: "your destination"}")
            // Show "Arrived" briefly, then drop the route, trail and guidance: back to free drive.
            justArrived = true
            arrivalJob?.cancel()
            arrivalJob = scope.launch {
                delay(ARRIVED_SHOW_MS)
                if (_route.value === r) finishArrival()
            }
        }
        _distanceToNext.value = if (arrived) null else d
        if (arrived) return

        checkOffRoute(loc, raw, r)
    }

    private const val ARRIVED_SHOW_MS = 6_000L

    /** Clear the finished route for good (no undo). */
    fun finishArrival() {
        arrivalJob?.cancel(); arrivalJob = null
        if (_route.value == null && !justArrived) return
        clear(); ended = null
        justArrived = false
    }

    /**
     * Off route = more than ~40 m from the line for 3 checks in a row (one per second), driving
     * against the route's direction, or settled on a parallel carriageway the route doesn't use
     * (frontage road / TEXpress vs main lanes) for 6+ s. Decisions wait while GPS is unsettled
     * (stacked interchanges), and reroutes are at least 10 s apart.
     */
    private fun checkOffRoute(loc: Location, raw: Point, r: Route) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastOffCheckMs < 900) return
        lastOffCheckMs = now
        if (gpsUnsettled()) { offRouteCount = 0; wrongWayCount = 0; parallelSinceMs = 0L; return }

        val pr = Geo.projectDirected(raw.latitude(), raw.longitude(), r.points,
            (routeIndex - 5).coerceAtLeast(0), (routeIndex + 80).coerceAtMost(r.points.size - 1),
            heading.toDouble(), loc.speed.toDouble())
        val off = (pr?.distanceM ?: distanceToLineM(raw, r.points)) > OFF_ROUTE_M
        offRouteCount = if (off) offRouteCount + 1 else 0

        val wrongWay = pr != null && loc.speed > 4f && pr.distanceM < OFF_ROUTE_M &&
            kotlin.math.abs(Geo.angleDiff(heading.toDouble(), pr.bearing)) > 120
        wrongWayCount = if (wrongWay) wrongWayCount + 1 else 0

        val sn = snap
        val parallel = sn != null && !sn.onRoute && sn.facility != null && sn.offsetM < 30 &&
            (pr?.distanceM ?: 0.0) > 10
        parallelSinceMs = if (parallel) (if (parallelSinceMs == 0L) now else parallelSinceMs) else 0L

        val why = when {
            offRouteCount >= 3 -> "off"
            wrongWayCount >= 3 -> "wrong-way"
            parallelSinceMs != 0L && now - parallelSinceMs > 6_000 -> "parallel"
            else -> null
        } ?: return
        if (reroutingBusy || now - lastRerouteMs < REROUTE_COOLDOWN_MS) return
        if (why == "wrong-way") _alerts.tryEmit("Wrong direction")
        reroute(raw)
    }

    /** Updates [routeIndex], the speed limit and upcoming lanes from where you are on the line. */
    private fun trackProgress(here: Point, r: Route) {
        if (r.points.size < 2) return
        // Search a window around the last index (fast, and can't jump to a far loop of the route).
        // Heading-aware so a turnaround or a return leg beside you doesn't steal your position.
        val sp = (_location.value?.speed ?: 0f).toDouble()
        routeIndex = Geo.projectDirected(here.latitude(), here.longitude(), r.points,
            (routeIndex - 3).coerceAtLeast(0), (routeIndex + 80).coerceAtMost(r.points.size - 1),
            heading.toDouble(), sp)?.let { pr -> if (pr.t > 0.5) pr.index + 1 else pr.index } ?: routeIndex
        val i = routeIndex
        routeAtM = dev.austin.gamemaps.map.RouteTrim.locate(r.points, here, i.coerceAtMost(r.points.size - 2))
            ?.let { metersAt(r, it) } ?: r.cumulativeM[i]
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
        trackIncidents(routeAtM)
        trackSignals(r)
        trackCameras(here, r)
        trackWeather(r)
        updateTimeLeft(r)
        keepMap(r)

        val lookahead = if ((_location.value?.speed ?: 0f) > 20f) 3200.0 else 1600.0
        for (t in r.traffic) {
            val start = t.start.coerceIn(0, cum.lastIndex)
            if (start <= i) continue
            // Construction and closures come from the incident feed instead (with an icon on the map).
            if (incidentsLoaded && t.category in setOf("ROAD_WORK", "ROAD_CLOSURE")) continue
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

    /**
     * Drops incidents you've passed, and calls out the next one once: about half a mile ahead in town,
     * a mile at highway speed ("Right lane closed ahead in half a mile").
     */
    private fun trackIncidents(atM: Double) {
        val list = _incidents.value
        if (list.isEmpty()) return
        val left = list.filter { it.atM > atM - 30.0 }
        if (left.size != list.size) _incidents.value = left
        val lookahead = if ((_location.value?.speed ?: 0f) > 20f) 1600.0 else 800.0
        val next = left.firstOrNull { it.incident.id !in announcedIncidents && it.atM - atM in 0.0..lookahead } ?: return
        announcedIncidents += next.incident.id
        _alerts.tryEmit(Incidents.spoken(next.incident, spokenDistance(next.atM - atM)))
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
            cameras = cameraCount(),
            weather = RouteWeather.headline(tripWeather, now, Settings.metric.value),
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

    /**
     * New route from where you are, continuing the way you're driving on the road you're on
     * (never back to the turn you missed). On a toll road with "Avoid tolls" on, the route
     * leaves it at the next exit rather than turning around.
     */
    private fun reroute(from: Point) {
        val dest = destination ?: return
        val was = _route.value
        // Ended, or you changed the stops or destination while this was being worked out: that one wins.
        fun outdated() = destination !== dest || _route.value !== was
        reroutingBusy = true
        lastRerouteMs = android.os.SystemClock.elapsedRealtime()
        _rerouting.value = true
        _instruction.value = "Rerouting…"
        val sn = snap
        val start = sn?.let { Point.fromLngLat(it.lon, it.lat) } ?: from
        val dir = (sn?.roadBearing ?: heading.toDouble()).takeIf { (_location.value?.speed ?: 0f) > 2f }
        val onToll = sn?.toll == true || RoadSnap.facility == Facility.TOLL
        if (onToll && dev.austin.gamemaps.settings.Settings.avoidTolls.value && !walking) {
            _alerts.tryEmit("On a toll road: exiting at the next exit")
        }
        scope.launch {
            try {
                if (walking) setRoute(RouteClient.walkRoute(start, dest))
                else {
                    val ask = if (!OfflineMaps.online()) null else scope.async {
                        try {
                            RouteClient.route(start, dest, stopPoints(), dir)
                        } catch (e: Exception) {
                            // Avoid-tolls from a toll road can come back empty: allow tolls rather than U-turn.
                            if (onToll) RouteClient.route(start, dest, stopPoints(), dir, allowTolls = true) else throw e
                        }
                    }
                    // A weak signal can hang for half a minute, long past the next turn: don't wait for it.
                    val quick = ask?.let { a -> withTimeoutOrNull(REROUTE_WAIT_MS) { runCatching { a.await() }.getOrNull() } }
                    if (outdated()) { ask?.cancel(); return@launch }
                    if (quick != null) { signalWait?.cancel(); signalWait = null; setRoute(quick) }
                    else {
                        val back = rejoin(start, dir)
                        if (outdated()) { ask?.cancel(); return@launch }
                        if (back != null) {
                            ask?.cancel()
                            setRoute(back)
                            if (signalWait == null) _alerts.tryEmit("No signal. Using the saved map to get you back on route")
                            waitForSignal()
                        } else {
                            val late = (ask ?: error("No signal and no saved map here")).await()
                            if (!outdated()) setRoute(late)
                        }
                    }
                }
            } catch (_: Exception) {
                val now = System.currentTimeMillis()
                if (!walking && destination === dest && now - noMapToldMs > 120_000) {
                    noMapToldMs = now
                    _alerts.tryEmit("No signal, and no saved map here. Head back to your route when you can")
                }
                // keep old route; will retry on next off-route streak
                _route.value?.let { r -> _instruction.value = r.steps.getOrNull(stepIndex)?.text }
            } finally {
                offRouteCount = 0; wrongWayCount = 0; parallelSinceMs = 0L
                reroutingBusy = false
                _rerouting.value = false
            }
        }
    }

    private const val REROUTE_WAIT_MS = 7_000L

    /** The way back to the route over saved streets, never past the next stop. */
    private suspend fun rejoin(start: Point, dir: Double?): Route? {
        val r = _route.value ?: return null
        val at = routeIndex.coerceIn(0, (r.points.size - 2).coerceAtLeast(0))
        val limit = _stops.value.firstOrNull()?.let { nearestIndex(r.points, it.point, at, r.points.size).coerceAtLeast(at + 1) } ?: r.points.lastIndex
        return try { OfflineMaps.rejoin(start, dir, r, at, limit, Settings.avoidTolls.value) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    /** Once there's signal again, swap in a proper route from wherever you are. */
    private fun waitForSignal() {
        if (signalWait?.isActive == true) return
        signalWait = scope.launch {
            while (isActive) {
                delay(15_000)
                val dest = destination ?: break
                val here = _location.value?.toPoint() ?: continue
                if (reroutingBusy || !OfflineMaps.online()) continue
                val fresh = try { routeFrom(here, dest, stopPoints()) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { continue }
                if (destination !== dest || reroutingBusy) continue
                signalWait = null
                setRoute(fresh)
                android.util.Log.i("OfflineMaps", "Signal's back: route updated")
                _alerts.tryEmit("Signal's back. Route updated")
                break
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
