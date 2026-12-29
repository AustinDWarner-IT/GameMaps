package dev.austin.gamemaps.nav

import dev.austin.gamemaps.settings.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.geojson.Point
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.cos

/**
 * Geocoding: Nominatim (OSM). Routing: OSRM public demo server.
 * Both are fine for light personal use. If you ever outgrow them,
 * point ROUTER_BASE at a self-hosted OSRM/Valhalla box.
 */
object RouteClient {
    private const val ROUTER_BASE = "https://router.project-osrm.org"
    private const val GEOCODER_BASE = "https://nominatim.openstreetmap.org"
    private const val OVERPASS = "https://overpass-api.de/api/interpreter"
    private const val USER_AGENT = "GameMapsPersonal/0.1 (personal sideload)"

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode} from $url")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Returns the closest match to [near]: searches ~10 mi around you, then ~35 mi, picking the
     * nearest hit; only if both are empty does it search nationwide (for far-off cities/addresses).
     * Nominatim allows 1 request/s, so fallbacks are spaced out.
     */
    suspend fun geocode(query: String, near: Point?): Point? = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query, "UTF-8")
        val base = "$GEOCODER_BASE/search?format=jsonv2&countrycodes=us&q=$q"
        if (near == null) return@withContext firstHit(get("$base&limit=1"))

        for ((i, deg) in listOf(0.15, 0.5).withIndex()) {
            if (i > 0) delay(1100)
            val hit = nearestHit(get("$base&limit=10&bounded=1&viewbox=${box(near, deg)}"), near)
            if (hit != null) return@withContext hit
        }
        delay(1100)
        firstHit(get("$base&limit=1&viewbox=${box(near, 1.0)}"))
    }

    private fun box(p: Point, deg: Double) =
        "${p.longitude() - deg},${p.latitude() + deg},${p.longitude() + deg},${p.latitude() - deg}"

    private fun hits(json: String): List<Point> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map {
            val h = arr.getJSONObject(it)
            Point.fromLngLat(h.getString("lon").toDouble(), h.getString("lat").toDouble())
        }
    }

    private fun firstHit(json: String): Point? = hits(json).firstOrNull()

    private fun nearestHit(json: String, near: Point): Point? {
        val k = cos(Math.toRadians(near.latitude()))
        return hits(json).minByOrNull {
            val dx = (it.longitude() - near.longitude()) * k
            val dy = it.latitude() - near.latitude()
            dx * dx + dy * dy
        }
    }

    private val tomtomKey = dev.austin.gamemaps.BuildConfig.TOMTOM_KEY
    val hasTraffic: Boolean get() = tomtomKey.isNotBlank()

    /**
     * Traffic-aware TomTom routing when a key is set, otherwise OSRM (no traffic).
     * [heading] = direction you're driving (degrees): the route then starts that way on the road
     * you're on instead of turning you around (TomTom `vehicleHeading`, OSRM `bearings`).
     * [allowTolls] overrides "Avoid tolls" (used when you're already on a toll road).
     */
    suspend fun route(
        from: Point, to: Point, via: List<Point> = emptyList(),
        heading: Double? = null, allowTolls: Boolean = false,
    ): Route =
        if (hasTraffic) tomtomRoute(from, to, via, heading, allowTolls) else osrmRoute(from, to, via, heading)

    /**
     * On-foot route (walking back to the parked car). TomTom's pedestrian profile with a key,
     * otherwise the OpenStreetMap community foot router.
     */
    suspend fun walkRoute(from: Point, to: Point): Route = withContext(Dispatchers.IO) {
        if (hasTraffic) {
            val locs = "${from.latitude()},${from.longitude()}:${to.latitude()},${to.longitude()}"
            val json = JSONObject(get(
                "https://api.tomtom.com/routing/1/calculateRoute/$locs/json" +
                    "?key=$tomtomKey&travelMode=pedestrian&instructionsType=text&language=en-US"
            ))
            parseTomTom(json.getJSONArray("routes").getJSONObject(0))
        } else {
            val coords = "${from.longitude()},${from.latitude()};${to.longitude()},${to.latitude()}"
            val json = JSONObject(get(
                "https://routing.openstreetmap.de/routed-foot/route/v1/foot/$coords?overview=full&geometries=geojson&steps=true"
            ))
            if (json.optString("code") != "Ok") error("Routing failed: ${json.optString("message")}")
            parseOsrm(json.getJSONArray("routes").getJSONObject(0))
        }
    }

    /**
     * Current TomTom incidents (construction, closures, crashes, hazards...) inside each box
     * ("minLon,minLat,maxLon,maxLat"), merged. Empty without a key.
     */
    suspend fun incidents(boxes: List<String>): List<Incident> = withContext(Dispatchers.IO) {
        if (!hasTraffic) return@withContext emptyList()
        val fields = URLEncoder.encode(Incidents.FIELDS, "UTF-8")
        val seen = LinkedHashMap<String, Incident>()
        for (box in boxes) {
            val json = get(
                "https://api.tomtom.com/traffic/services/5/incidentDetails?key=$tomtomKey&bbox=$box" +
                    "&fields=$fields&language=en-US&timeValidityFilter=present"
            )
            for (inc in Incidents.parse(json)) seen.putIfAbsent(inc.id, inc)
        }
        seen.values.toList()
    }

    /** Traffic lights and stop signs in [tiles] (OpenStreetMap; free, no key). Only the area is sent, not your route. */
    suspend fun signals(tiles: List<Signals.Tile>): List<RoadSignal> = Signals.parse(overpass(Signals.query(tiles)))

    /** License plate cameras in [tiles] (OpenStreetMap; free, no key). Only the area is sent, not your route. */
    suspend fun cameras(tiles: List<Signals.Tile>): List<PlateCamera> = Cameras.parse(overpass(Cameras.query(tiles)))

    /** One at a time: the free server turns away several requests at once. */
    private val overpassLock = kotlinx.coroutines.sync.Mutex()

    private suspend fun overpass(query: String): String = overpassLock.withLock { withContext(Dispatchers.IO) {
        val conn = URL(OVERPASS).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.connectTimeout = 10_000
        conn.readTimeout = 30_000
        conn.doOutput = true
        try {
            conn.outputStream.use { it.write("data=${URLEncoder.encode(query, "UTF-8")}".toByteArray()) }
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode} from Overpass")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    } }

    /**
     * Posted speed limit (km/h) of the road at [p], for when there's no route to read it from.
     * TomTom reverse geocode; null without a key or where the limit isn't known.
     */
    suspend fun speedLimitAt(p: Point): Int? = withContext(Dispatchers.IO) {
        if (!hasTraffic) return@withContext null
        val json = JSONObject(get(
            "https://api.tomtom.com/search/2/reverseGeocode/${p.latitude()},${p.longitude()}.json" +
                "?key=$tomtomKey&returnSpeedLimit=true"
        ))
        val raw = json.optJSONArray("addresses")?.optJSONObject(0)?.optJSONObject("address")
            ?.optString("speedLimit").orEmpty() // e.g. "25.00MPH" or "50.00KPH"
        val n = raw.takeWhile { it.isDigit() || it == '.' }.toDoubleOrNull() ?: return@withContext null
        if (raw.endsWith("MPH")) Math.round(n * 1.609344).toInt() else n.toInt()
    }

    /**
     * Up to 3 different ways to get there, fastest first (for the route preview).
     * TomTom and OSRM both only offer alternatives when there are no stops on the way.
     */
    suspend fun routes(from: Point, to: Point): List<Route> = withContext(Dispatchers.IO) {
        if (hasTraffic) {
            val json = JSONObject(get(tomtomUrl(listOf(from, to)) + "&maxAlternatives=2"))
            val arr = json.getJSONArray("routes")
            (0 until arr.length()).map { parseTomTom(arr.getJSONObject(it)) }
        } else {
            val json = JSONObject(get(osrmUrl(listOf(from, to)) + "&alternatives=2"))
            if (json.optString("code") != "Ok") error("Routing failed: ${json.optString("message")}")
            val arr = json.getJSONArray("routes")
            (0 until arr.length()).map { parseOsrm(arr.getJSONObject(it)) }
        }.sortedBy { it.durationS }
    }

    /**
     * Seconds to drive each leg of [points], to be at the last one at [arriveBy] after staying
     * [staysMin] at each stop. With a TomTom key every leg is asked for at the time you'd be on it
     * (working back from the end), so it expects the usual traffic; OSRM only knows clear roads.
     */
    suspend fun legs(points: List<Point>, staysMin: List<Int>, arriveBy: Long): List<Double> = withContext(Dispatchers.IO) {
        if (!hasTraffic) {
            val json = JSONObject(get(osrmUrl(points).replace("overview=full", "overview=false").replace("&steps=true", "")))
            if (json.optString("code") != "Ok") error("Routing failed: ${json.optString("message")}")
            val legs = json.getJSONArray("routes").getJSONObject(0).getJSONArray("legs")
            return@withContext (0 until legs.length()).map { legs.getJSONObject(it).getDouble("duration") }
        }
        val out = DoubleArray(points.size - 1)
        var at = arriveBy
        for (i in out.indices.reversed()) {
            fun ask(whenArg: String) = JSONObject(get(tomtomUrl(listOf(points[i], points[i + 1])) + whenArg))
                .getJSONArray("routes").getJSONObject(0).getJSONObject("summary").getDouble("travelTimeInSeconds")
            // Already due (or nearly): what it takes right now.
            out[i] = if (at < System.currentTimeMillis() + 10 * 60_000L) ask("")
            else try { ask("&arriveAt=" + URLEncoder.encode(rfc3339(at), "UTF-8")) } catch (_: Exception) { ask("") }
            at -= (out[i] * 1000).toLong() + (staysMin.getOrNull(i - 1) ?: 0) * 60_000L
        }
        out.toList()
    }

    private fun rfc3339(t: Long) = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US).format(java.util.Date(t))

    private fun tomtomUrl(stops: List<Point>, heading: Double? = null, allowTolls: Boolean = false): String {
        val locs = stops.joinToString(":") { "${it.latitude()},${it.longitude()}" }
        return "https://api.tomtom.com/routing/1/calculateRoute/$locs/json" +
            "?key=$tomtomKey&traffic=true&travelMode=car&routeType=fastest" +
            "&instructionsType=text&language=en-US&sectionType=lanes&sectionType=speedLimit&sectionType=traffic" + tomtomAvoid(allowTolls) +
            (heading?.let { "&vehicleHeading=${Math.round(it) % 360}" } ?: "")
    }

    private suspend fun tomtomRoute(
        from: Point, to: Point, via: List<Point>, heading: Double?, allowTolls: Boolean,
    ): Route = withContext(Dispatchers.IO) {
        val json = JSONObject(get(tomtomUrl(listOf(from) + via + to, heading, allowTolls)))
        parseTomTom(json.getJSONArray("routes").getJSONObject(0))
    }

    private fun parseTomTom(r: JSONObject): Route {
        val summary = r.getJSONObject("summary")

        val points = mutableListOf<Point>()
        val legs = r.getJSONArray("legs")
        for (l in 0 until legs.length()) {
            val pts = legs.getJSONObject(l).getJSONArray("points")
            for (i in 0 until pts.length()) {
                val p = pts.getJSONObject(i)
                points += Point.fromLngLat(p.getDouble("longitude"), p.getDouble("latitude"))
            }
        }

        val steps = mutableListOf<NavStep>()
        // Road driven after each instruction and how far along it starts, to name the route ("via I-75").
        val roads = mutableListOf<Pair<Double, String>>()
        r.optJSONObject("guidance")?.optJSONArray("instructions")?.let { ins ->
            for (i in 0 until ins.length()) {
                val s = ins.getJSONObject(i)
                val p = s.getJSONObject("point")
                steps += NavStep(
                    text = s.optString("message").ifBlank { "Continue" },
                    location = Point.fromLngLat(p.getDouble("longitude"), p.getDouble("latitude")),
                )
                val road = s.optJSONArray("roadNumbers")?.optString(0)?.ifBlank { null }
                    ?: s.optString("street").ifBlank { null }
                roads += s.optDouble("routeOffsetInMeters", 0.0) to (road ?: "")
            }
        }

        val limits = mutableListOf<SpeedSection>()
        val lanes = mutableListOf<LaneSection>()
        val traffic = mutableListOf<TrafficSection>()
        r.optJSONArray("sections")?.let { secs ->
            for (i in 0 until secs.length()) {
                val sec = secs.getJSONObject(i)
                val a = sec.optInt("startPointIndex"); val b = sec.optInt("endPointIndex")
                when (sec.optString("sectionType")) {
                    "SPEED_LIMIT" -> sec.optInt("maxSpeedLimitInKmh", 0).takeIf { it > 0 }
                        ?.let { limits += SpeedSection(a, b, it) }
                    "TRAFFIC" -> traffic += TrafficSection(
                        a, b, sec.optString("simpleCategory", "OTHER"),
                        sec.optInt("delayInSeconds", 0), sec.optInt("magnitudeOfDelay", 0),
                    )
                    "LANES" -> sec.optJSONArray("lanes")?.let { arr ->
                        lanes += LaneSection(a, b, (0 until arr.length()).map { j ->
                            val lane = arr.getJSONObject(j)
                            val dirs = lane.optJSONArray("directions")
                            LaneInfo(
                                (0 until (dirs?.length() ?: 0)).map { dirs!!.getString(it) },
                                lane.optString("follow").ifBlank { null },
                            )
                        })
                    }
                }
            }
        }

        val length = summary.getDouble("lengthInMeters")
        return Route(
            points = points,
            steps = steps,
            distanceM = length,
            durationS = summary.getDouble("travelTimeInSeconds"),
            trafficDelayS = summary.optDouble("trafficDelayInSeconds", 0.0),
            speedLimits = limits,
            lanes = lanes,
            traffic = traffic,
            via = mainRoads(roads, length),
        )
    }

    /** The one or two roads you spend the most distance on. */
    private fun mainRoads(roads: List<Pair<Double, String>>, total: Double): String? {
        val byRoad = HashMap<String, Double>()
        roads.forEachIndexed { i, (start, name) ->
            if (name.isBlank()) return@forEachIndexed
            val end = roads.getOrNull(i + 1)?.first ?: total
            byRoad[name] = (byRoad[name] ?: 0.0) + (end - start)
        }
        return byRoad.entries.sortedByDescending { it.value }.take(2).joinToString(", ") { it.key }.ifBlank { null }
    }

    /** Route preferences. Only TomTom honors them; the public OSRM server rejects `exclude`. */
    private fun tomtomAvoid(allowTolls: Boolean = false): String = buildString {
        if (Settings.avoidTolls.value && !allowTolls) append("&avoid=tollRoads")
        if (Settings.avoidHighways.value) append("&avoid=motorways")
        if (Settings.avoidFerries.value) append("&avoid=ferries")
    }

    private fun osrmUrl(stops: List<Point>, heading: Double? = null): String {
        val coords = stops.joinToString(";") { "${it.longitude()},${it.latitude()}" }
        // Only the start gets a bearing (±45°): leave the road you're on in the direction you're driving.
        val bearings = heading?.let { h ->
            "&bearings=${Math.round(h) % 360},45" + ";".repeat(stops.size - 1) + "&continue_straight=true"
        } ?: ""
        return "$ROUTER_BASE/route/v1/driving/$coords?overview=full&geometries=geojson&steps=true$bearings"
    }

    private suspend fun osrmRoute(from: Point, to: Point, via: List<Point>, heading: Double?): Route = withContext(Dispatchers.IO) {
        val json = JSONObject(runCatching { get(osrmUrl(listOf(from) + via + to, heading)) }
            // A bearing that matches no road nearby makes OSRM give up: retry without it.
            .getOrElse { if (heading != null) get(osrmUrl(listOf(from) + via + to)) else throw it })
        if (json.optString("code") != "Ok") error("Routing failed: ${json.optString("message")}")
        parseOsrm(json.getJSONArray("routes").getJSONObject(0))
    }

    private fun parseOsrm(r: JSONObject): Route {
        val coordArr = r.getJSONObject("geometry").getJSONArray("coordinates")
        val points = (0 until coordArr.length()).map {
            val c = coordArr.getJSONArray(it)
            Point.fromLngLat(c.getDouble(0), c.getDouble(1))
        }

        val steps = mutableListOf<NavStep>()
        val legs = r.getJSONArray("legs")
        for (l in 0 until legs.length()) {
            val s = legs.getJSONObject(l).getJSONArray("steps")
            for (i in 0 until s.length()) {
                val step = s.getJSONObject(i)
                val m = step.getJSONObject("maneuver")
                val loc = m.getJSONArray("location")
                steps += NavStep(
                    text = stepText(m.getString("type"), m.optString("modifier"), step.optString("name")),
                    location = Point.fromLngLat(loc.getDouble(0), loc.getDouble(1)),
                )
            }
        }
        // OSRM names the two most important roads of each leg, e.g. "Main Street, I 75".
        val via = legs.optJSONObject(0)?.optString("summary")?.ifBlank { null }
        return Route(points, steps, r.getDouble("distance"), r.getDouble("duration"), via = via)
    }

    private fun stepText(type: String, modifier: String, name: String): String {
        val onto = if (name.isNotBlank()) " onto $name" else ""
        val dir = when (modifier) {
            "left" -> "Turn left"
            "right" -> "Turn right"
            "slight left" -> "Bear left"
            "slight right" -> "Bear right"
            "sharp left" -> "Sharp left"
            "sharp right" -> "Sharp right"
            "uturn" -> "Make a U-turn"
            else -> "Continue"
        }
        return when (type) {
            "depart" -> "Head out$onto"
            "arrive" -> "Arrive at waypoint"
            "roundabout", "rotary" -> "Take the roundabout$onto"
            "on ramp" -> "Take the ramp$onto"
            "off ramp" -> "Take the exit$onto"
            "fork" -> "Keep ${modifier.substringAfter(' ').ifBlank { "straight" }}$onto"
            "merge" -> "Merge$onto"
            else -> "$dir$onto"
        }
    }
}
