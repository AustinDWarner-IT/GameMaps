package dev.austin.gamemaps.nav

import dev.austin.gamemaps.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.geojson.Point
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A search result the user can pick. */
data class Place(
    val name: String,
    val address: String,
    val point: Point,
    val distanceM: Double?,
    /** Extra drive time if added as a stop (along-route results only). */
    val detourS: Double? = null,
)

/**
 * As-you-type place + address search, typo tolerant.
 *  - With a TomTom key: TomTom Fuzzy Search (typeahead mode) — POIs, categories, addresses.
 *  - Without: Photon (komoot, OSM data) biased to your location; category words like
 *    "gas" or "coffee" go to Nominatim's category search around you instead.
 */
object SearchClient {
    private const val PHOTON = "https://photon.komoot.io/api/"
    private const val NOMINATIM = "https://nominatim.openstreetmap.org/search"
    private const val USER_AGENT = "GameMapsPersonal/0.1 (personal sideload)"
    private val tomtomKey = BuildConfig.TOMTOM_KEY

    /** Plain words people type for a kind of place -> phrase Nominatim understands. */
    private val CATEGORIES = mapOf(
        "gas" to "gas station", "gas station" to "gas station", "gas stations" to "gas station",
        "fuel" to "gas station", "petrol" to "gas station",
        "coffee" to "cafe", "cafe" to "cafe", "coffee shop" to "cafe",
        "food" to "restaurant", "restaurant" to "restaurant", "restaurants" to "restaurant",
        "fast food" to "fast food", "parking" to "parking", "hospital" to "hospital",
        "er" to "hospital", "pharmacy" to "pharmacy", "atm" to "atm", "bank" to "bank",
        "grocery" to "supermarket", "groceries" to "supermarket", "supermarket" to "supermarket",
        "hotel" to "hotel", "motel" to "motel", "bar" to "bar", "bars" to "bar",
        "ev" to "charging station", "ev charging" to "charging station", "charger" to "charging station",
    )

    /** Remembers category lookups so typing doesn't re-hit Nominatim (1 req/s policy). */
    private val categoryCache = HashMap<String, List<Place>>()

    suspend fun suggest(query: String, near: Point?): List<Place> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.length < 2) return@withContext emptyList()
        val category = CATEGORIES[q.lowercase()]
        if (tomtomKey.isNotBlank()) {
            // Bare category words ("gas") go to category search so you get the nearest gas stations.
            if (category != null && near != null) {
                val hits = tomtom("categorySearch", category, near, "&radius=20000")
                    .sortedBy { it.distanceM }
                if (hits.isNotEmpty()) return@withContext hits
            }
            return@withContext tomtom("search", q, near, "&typeahead=true")
        }
        if (category != null && near != null) {
            val key = "$category@${"%.2f".format(near.latitude())},${"%.2f".format(near.longitude())}"
            categoryCache[key]?.let { return@withContext it }
            val hits = nominatimCategory(category, near)
            if (hits.isNotEmpty()) { categoryCache[key] = hits; return@withContext hits }
        }
        photon(q, near)
    }

    /**
     * Places along the rest of your route ("gas", "coffee"...), each with how much time it adds.
     * TomTom only; without a key this falls back to a nearby search with no detour times.
     */
    suspend fun alongRoute(query: String, ahead: List<Point>, here: Point?): List<Place> = withContext(Dispatchers.IO) {
        if (tomtomKey.isBlank() || ahead.size < 2) return@withContext suggest(query, here)
        // TomTom wants a modest point count; sample the remaining route evenly.
        val step = maxOf(1, ahead.size / 150)
        val sampled = ahead.filterIndexed { i, _ -> i % step == 0 } + ahead.last()
        val body = JSONObject().put("route", JSONObject().put("points", JSONArray().apply {
            sampled.forEach { put(JSONObject().put("lat", it.latitude()).put("lon", it.longitude())) }
        }))
        val phrase = CATEGORIES[query.trim().lowercase()] ?: query.trim()
        val url = "https://api.tomtom.com/search/2/searchAlongRoute/${enc(phrase).replace("+", "%20")}.json" +
            "?key=$tomtomKey&maxDetourTime=900&limit=10&spreadingMode=auto"
        val conn = URL(url).openConnection() as HttpURLConnection
        val text = try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.connectTimeout = 8_000; conn.readTimeout = 12_000
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode !in 200..299) error("Search failed (HTTP ${conn.responseCode})")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
        val results = JSONObject(text).optJSONArray("results") ?: return@withContext emptyList()
        (0 until results.length()).mapNotNull { i ->
            val r = results.getJSONObject(i)
            val pos = r.optJSONObject("position") ?: return@mapNotNull null
            val p = Point.fromLngLat(pos.getDouble("lon"), pos.getDouble("lat"))
            val name = r.optJSONObject("poi")?.optString("name").orEmpty().ifBlank { phrase }
            val addr = r.optJSONObject("address")?.optString("freeformAddress").orEmpty()
            Place(name, addr, p, here?.let { distance(it, p) }, r.optDouble("detourTime", Double.NaN).takeIf { !it.isNaN() })
        }.sortedBy { it.detourS ?: Double.MAX_VALUE }
    }

    /** Street address for a point (for map icons, which only carry a name). */
    suspend fun reverse(p: Point): String? = withContext(Dispatchers.IO) {
        if (tomtomKey.isNotBlank()) {
            val json = JSONObject(get("https://api.tomtom.com/search/2/reverseGeocode/${p.latitude()},${p.longitude()}.json?key=$tomtomKey&language=en-US"))
            json.optJSONArray("addresses")?.optJSONObject(0)?.optJSONObject("address")
                ?.optString("freeformAddress")?.ifBlank { null }
        } else {
            val json = JSONObject(get("https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=18&lat=${p.latitude()}&lon=${p.longitude()}"))
            val a = json.optJSONObject("address") ?: return@withContext null
            listOf(listOf(a.optString("house_number"), a.optString("road")).filter { it.isNotBlank() }.joinToString(" "),
                a.optString("city").ifBlank { a.optString("town") })
                .filter { it.isNotBlank() }.joinToString(", ").ifBlank { null }
        }
    }

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.connectTimeout = 8_000
        conn.readTimeout = 10_000
        try {
            if (conn.responseCode !in 200..299) error("Search failed (HTTP ${conn.responseCode})")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // --- TomTom Fuzzy Search ---------------------------------------------------------------

    /** [endpoint] = "search" (fuzzy) or "categorySearch". */
    private fun tomtom(endpoint: String, q: String, near: Point?, extra: String): List<Place> {
        val bias = near?.let { "&lat=${it.latitude()}&lon=${it.longitude()}" } ?: ""
        val url = "https://api.tomtom.com/search/2/$endpoint/${enc(q).replace("+", "%20")}.json" +
            "?key=$tomtomKey&limit=8&countrySet=US&language=en-US$bias$extra"
        val results = JSONObject(get(url)).optJSONArray("results") ?: return emptyList()
        return (0 until results.length()).mapNotNull { i ->
            val r = results.getJSONObject(i)
            val pos = r.optJSONObject("position") ?: return@mapNotNull null
            val p = Point.fromLngLat(pos.getDouble("lon"), pos.getDouble("lat"))
            val addr = r.optJSONObject("address")
            val freeform = addr?.optString("freeformAddress").orEmpty()
            val poiName = r.optJSONObject("poi")?.optString("name").orEmpty()
            val name = poiName.ifBlank { freeform.substringBefore(",") }
            val address = if (poiName.isBlank()) freeform.substringAfter(", ", "") else freeform
            Place(name, address, p, near?.let { distance(it, p) })
        }
    }

    // --- Photon (free, typo tolerant) ------------------------------------------------------

    private fun photon(q: String, near: Point?): List<Place> {
        val bias = near?.let { "&lat=${it.latitude()}&lon=${it.longitude()}&location_bias_scale=0.1&zoom=14" } ?: ""
        val json = JSONObject(get("$PHOTON?q=${enc(q)}&limit=8&lang=en$bias"))
        val feats = json.optJSONArray("features") ?: return emptyList()
        val seen = HashSet<String>()
        return (0 until feats.length()).mapNotNull { i ->
            val f = feats.getJSONObject(i)
            val c = f.getJSONObject("geometry").getJSONArray("coordinates")
            val p = Point.fromLngLat(c.getDouble(0), c.getDouble(1))
            val pr = f.getJSONObject("properties")
            val street = listOf(pr.optString("housenumber"), pr.optString("street"))
                .filter { it.isNotBlank() }.joinToString(" ")
            val place = listOf(pr.optString("city"), pr.optString("state"))
                .filter { it.isNotBlank() }.joinToString(", ")
            val name = pr.optString("name").ifBlank { street }.ifBlank { place }
            if (name.isBlank()) return@mapNotNull null
            val address = listOf(if (name == street) "" else street, place)
                .filter { it.isNotBlank() }.joinToString(", ")
            if (!seen.add("$name|$address")) return@mapNotNull null // Photon repeats some places
            Place(name, address, p, near?.let { distance(it, p) })
        }
    }

    // --- Nominatim category search ("gas station" near me) --------------------------------

    private fun nominatimCategory(phrase: String, near: Point): List<Place> {
        val deg = 0.12
        val box = "${near.longitude() - deg},${near.latitude() + deg},${near.longitude() + deg},${near.latitude() - deg}"
        val arr = JSONArray(get("$NOMINATIM?format=jsonv2&addressdetails=1&limit=12&bounded=1&viewbox=$box&q=${enc(phrase)}"))
        return (0 until arr.length()).map { i ->
            val h = arr.getJSONObject(i)
            val p = Point.fromLngLat(h.getString("lon").toDouble(), h.getString("lat").toDouble())
            val a = h.optJSONObject("address")
            val street = listOfNotNull(a?.optString("house_number"), a?.optString("road"))
                .filter { it.isNotBlank() }.joinToString(" ")
            val city = a?.optString("city").orEmpty().ifBlank { a?.optString("town").orEmpty() }
            val name = h.optString("name").ifBlank { phrase.replaceFirstChar { it.uppercase() } }
            Place(name, listOf(street, city).filter { it.isNotBlank() }.joinToString(", "), p, distance(near, p))
        }.sortedBy { it.distanceM }.take(8)
    }

    /** Great-circle distance in meters. */
    fun distance(a: Point, b: Point): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(b.latitude() - a.latitude())
        val dLon = Math.toRadians(b.longitude() - a.longitude())
        val h = sin(dLat / 2).let { it * it } +
            cos(Math.toRadians(a.latitude())) * cos(Math.toRadians(b.latitude())) * sin(dLon / 2).let { it * it }
        return 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }
}
