package dev.austin.gamemaps.nav

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.geojson.Point

/** Saved places, newest first. Stored on the phone only (SharedPreferences). */
object Favorites {
    private lateinit var prefs: SharedPreferences
    private val _list = MutableStateFlow<List<Place>>(emptyList())
    val list: StateFlow<List<Place>> = _list

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("favorites", Context.MODE_PRIVATE)
        _list.value = runCatching {
            val arr = JSONArray(prefs.getString("items", "[]"))
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Place(o.getString("name"), o.optString("address"),
                    Point.fromLngLat(o.getDouble("lon"), o.getDouble("lat")), null)
            }
        }.getOrDefault(emptyList())
    }

    /** Same spot = within ~30 m with the same name (search results move slightly between providers). */
    private fun same(a: Place, b: Place) =
        a.name.equals(b.name, ignoreCase = true) && SearchClient.distance(a.point, b.point) < 30

    fun contains(p: Place) = _list.value.any { same(it, p) }

    /** Adds or removes; returns true if it's now a favorite. */
    fun toggle(p: Place): Boolean {
        val now = if (contains(p)) _list.value.filterNot { same(it, p) }
        else listOf(p.copy(distanceM = null)) + _list.value
        _list.value = now
        save()
        return contains(p)
    }

    fun remove(p: Place) {
        _list.value = _list.value.filterNot { same(it, p) }
        save()
    }

    /** Rename (keeps position). */
    fun rename(p: Place, name: String) {
        _list.value = _list.value.map { if (same(it, p)) it.copy(name = name.trim().ifBlank { it.name }) else it }
        save()
    }

    /** Move one step up/down in the list. */
    fun move(p: Place, by: Int) {
        val l = _list.value.toMutableList()
        val i = l.indexOfFirst { same(it, p) }
        val j = (i + by).coerceIn(0, l.lastIndex)
        if (i < 0 || i == j) return
        l.add(j, l.removeAt(i))
        _list.value = l
        save()
    }

    private fun save() {
        val arr = JSONArray()
        _list.value.forEach {
            arr.put(JSONObject().put("name", it.name).put("address", it.address)
                .put("lat", it.point.latitude()).put("lon", it.point.longitude()))
        }
        prefs.edit().putString("items", arr.toString()).apply()
    }

    /** Favorites with distance from [here] filled in. */
    fun withDistance(here: Point?): List<Place> =
        _list.value.map { it.copy(distanceM = here?.let { h -> SearchClient.distance(h, it.point) }) }
}
