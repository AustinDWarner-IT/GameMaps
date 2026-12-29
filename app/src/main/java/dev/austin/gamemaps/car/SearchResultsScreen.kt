package dev.austin.gamemaps.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Place
import dev.austin.gamemaps.nav.SearchClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.maplibre.geojson.Point

/**
 * Search results on the car screen, opened from the 🎤 with what you said already filled in.
 * Tap one to go (or, from "add a stop at…", to add it as a stop). When parked, the search box
 * can also be typed in — Android Auto turns the keyboard off while driving.
 */
class SearchResultsScreen(
    carContext: CarContext,
    initialQuery: String,
    private val asStop: Boolean = false,
) : Screen(carContext) {
    private var query = initialQuery
    private var results: List<Place>? = null
    private var job: Job? = null

    init {
        search(initialQuery, debounceMs = 0)
    }

    private fun search(q: String, debounceMs: Long) {
        query = q
        job?.cancel()
        if (q.trim().length < 2) {
            results = emptyList()
            invalidate()
            return
        }
        job = lifecycleScope.launch {
            delay(debounceMs) // typing: wait for a pause (Nominatim allows 1 request/s)
            val here = NavState.location.value?.let { Point.fromLngLat(it.longitude, it.latitude) }
            results = try {
                SearchClient.suggest(q, here)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CarToast.makeText(carContext, e.message ?: "Search failed", CarToast.LENGTH_LONG).show()
                emptyList()
            }
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val template = SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) {
                if (searchText != query) search(searchText, debounceMs = 700)
            }
            override fun onSearchSubmitted(searchText: String) = search(searchText, debounceMs = 0)
        })
            .setInitialSearchText(query)
            .setSearchHint(if (asStop) "Add a stop" else "Where to?")
            .setHeaderAction(Action.BACK)
            .setShowKeyboardByDefault(false)

        val r = results ?: return template.setLoading(true).build()
        val items = ItemList.Builder().setNoItemsMessage("No places found for “$query”")
        r.take(listLimit(carContext)).forEach { place ->
            items.addItem(
                Row.Builder()
                    .setTitle(place.name)
                    .apply { detail(place)?.let { addText(it) } }
                    .setOnClickListener { if (asStop && NavState.route.value != null) addStop(place) else startTrip(place) }
                    .build()
            )
        }
        return template.setItemList(items.build()).build()
    }
}
