package dev.austin.gamemaps.car

import androidx.car.app.CarContext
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.maplibre.geojson.Point

/** Typed search on the car screen. Parked only (Android Auto blocks the keyboard while moving anyway). */
class SearchScreen(carContext: CarContext, private val forStop: Boolean = false) : Screen(carContext) {
    private var hits: List<Place> = emptyList()
    private var typing: Job? = null

    init { watchParked() }

    override fun onGetTemplate(): Template = parkedOnly("Search") {
        val items = ItemList.Builder()
        hits.take(listLimit(carContext)).forEach { p ->
            items.addItem(
                Row.Builder().setTitle(p.name).apply { detail(p)?.let { addText(it) } }
                    .setOnClickListener {
                        if (forStop) addAsStop(p) else screenManager.push(NearbyScreen(carContext, p.name))
                    }
                    .build()
            )
        }
        SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) = search(searchText, debounce = true)
            override fun onSearchSubmitted(searchText: String) {
                if (forStop) { search(searchText, debounce = false); return }
                if (searchText.isNotBlank()) screenManager.push(NearbyScreen(carContext, searchText.trim()))
            }
        })
            .setHeaderAction(Action.BACK)
            .setSearchHint(if (forStop) "Add a stop: place or address" else "Place or address")
            .setShowKeyboardByDefault(true)
            .setItemList(items.build())
            .build()
    }

    private fun addAsStop(p: Place) {
        lifecycleScope.launch {
            try {
                val added = NavState.addStop(p)
                androidx.car.app.CarToast.makeText(carContext,
                    if (added >= 1) "Stop added · +$added min" else "Stop added", androidx.car.app.CarToast.LENGTH_SHORT).show()
                screenManager.popToRoot()
            } catch (e: Exception) {
                androidx.car.app.CarToast.makeText(carContext, e.message ?: "Couldn't add stop", androidx.car.app.CarToast.LENGTH_LONG).show()
            }
        }
    }

    private fun search(text: String, debounce: Boolean) {
        typing?.cancel()
        typing = lifecycleScope.launch {
            if (debounce) delay(350)
            val here = NavState.location.value?.let { Point.fromLngLat(it.longitude, it.latitude) }
            hits = runCatching { SearchClient.suggest(text, here) }.getOrDefault(emptyList())
            invalidate()
        }
    }
}
