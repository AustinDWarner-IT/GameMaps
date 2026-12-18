package dev.austin.gamemaps.nav

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.geojson.Point

/** Home, Work and recent destinations. Stored on the phone only. */
object Places {
    private lateinit var prefs: SharedPreferences
    private const val MAX_RECENTS = 12

    private val _home = MutableStateFlow<Place?>(null)
    val home: StateFlow<Place?> = _home
    private val _work = MutableStateFlow<Place?>(null)
    val work: StateFlow<Place?> = _work
    private val _recents = MutableStateFlow<List<Place>>(emptyList())
    val recents: StateFlow<List<Place>> = _recents

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("places", Context.MODE_PRIVATE)
        _home.value = prefs.getString("home", null)?.let { runCatching { fromJson(JSONObject(it)) }.getOrNull() }
        _work.value = prefs.getString("work", null)?.let { runCatching { fromJson(JSONObject(it)) }.getOrNull() }
        _recents.value = runCatching {
            val arr = JSONArray(prefs.getString("recents", "[]"))
            (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun setHome(p: Place) { _home.value = p.copy(distanceM = null, detourS = null); prefs.edit().putString("home", toJson(p).toString()).apply() }
    fun setWork(p: Place) { _work.value = p.copy(distanceM = null, detourS = null); prefs.edit().putString("work", toJson(p).toString()).apply() }

    fun clearHome() { _home.value = null; prefs.edit().remove("home").apply() }
    fun clearWork() { _work.value = null; prefs.edit().remove("work").apply() }
    fun clearRecents() { _recents.value = emptyList(); saveRecents() }
    fun renameHome(name: String) { _home.value?.let { setHome(it.copy(name = name.trim().ifBlank { it.name })) } }
    fun renameWork(name: String) { _work.value?.let { setWork(it.copy(name = name.trim().ifBlank { it.name })) } }

    // --- Who gets "I'll be there at…" texts ---
    val etaName: String? get() = prefs.getString("eta_name", null)
    val etaNumber: String? get() = prefs.getString("eta_number", null)
    fun setEtaContact(name: String, number: String) =
        prefs.edit().putString("eta_name", name).putString("eta_number", number).apply()
    fun clearEtaContact() = prefs.edit().remove("eta_name").remove("eta_number").apply()

    /** Newest first; the same place moves to the top instead of repeating. */
    fun addRecent(p: Place) {
        val clean = p.copy(distanceM = null, detourS = null)
        _recents.value = (listOf(clean) + _recents.value.filterNot { same(it, clean) }).take(MAX_RECENTS)
        saveRecents()
    }

    fun removeRecent(p: Place) {
        _recents.value = _recents.value.filterNot { same(it, p) }
        saveRecents()
    }

    private fun same(a: Place, b: Place) =
        a.name.equals(b.name, ignoreCase = true) && SearchClient.distance(a.point, b.point) < 30 ||
            SearchClient.distance(a.point, b.point) < 10

    private fun saveRecents() {
        val arr = JSONArray(); _recents.value.forEach { arr.put(toJson(it)) }
        prefs.edit().putString("recents", arr.toString()).apply()
    }

    private fun toJson(p: Place) = JSONObject().put("name", p.name).put("address", p.address)
        .put("lat", p.point.latitude()).put("lon", p.point.longitude())

    private fun fromJson(o: JSONObject) = Place(
        o.getString("name"), o.optString("address"),
        Point.fromLngLat(o.getDouble("lon"), o.getDouble("lat")), null,
    )

    /** Recents with distance from [here], minus ones already shown as favorites/home/work. */
    fun recentsFor(here: Point?, exclude: List<Place>): List<Place> =
        _recents.value.filter { r -> exclude.none { same(it, r) } }
            .map { it.copy(distanceM = here?.let { h -> SearchClient.distance(h, it.point) }) }

    fun withDistance(p: Place?, here: Point?) =
        p?.copy(distanceM = here?.let { h -> SearchClient.distance(h, p.point) })
}
