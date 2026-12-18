package dev.austin.gamemaps.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarLocation
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.Metadata
import androidx.car.app.model.PlaceMarker
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.PlaceListNavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Place
import dev.austin.gamemaps.nav.SearchClient
import dev.austin.gamemaps.settings.Settings
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.maplibre.geojson.Point

/**
 * Nearby places on the car screen, replacing tapping map icons (Android Auto can't do that).
 * The list shows numbered places that also appear as numbered markers on the map.
 * Tap a row once to highlight it on the map, tap it again to get routes there.
 * Works while driving (the host shortens the list); keyboard search is parked-only.
 *
 * [query] set = results for a typed search instead of a category.
 */
class NearbyScreen(carContext: CarContext, private val query: String? = null) : Screen(carContext) {

    private val categories = listOf(
        "Gas" to "gas", "Food" to "food", "Coffee" to "coffee",
        "Parking" to "parking", "EV charging" to "ev", "Groceries" to "grocery",
    )
    private var cat = 0
    private var results: List<Place>? = null
    private var job: Job? = null

    init {
        load()
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) = CarHighlights.clear()
        })
    }

    private fun load() {
        results = null
        CarHighlights.clear()
        job?.cancel()
        job = lifecycleScope.launch {
            val here = NavState.location.value?.let { Point.fromLngLat(it.longitude, it.latitude) }
            val found = try {
                SearchClient.suggest(query ?: categories[cat].second, here)
            } catch (e: Exception) {
                CarToast.makeText(carContext, e.message ?: "Search failed", CarToast.LENGTH_LONG).show()
                emptyList()
            }
            val list = found.map { p -> if (p.distanceM == null && here != null) p.copy(distanceM = SearchClient.distance(here, p.point)) else p }
                .sortedBy { it.distanceM ?: Double.MAX_VALUE }
                .take(listLimit(carContext))
            results = list
            CarHighlights.places.value = list
            CarHighlights.selected.value = -1
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val title = query?.let { "\"$it\"" } ?: "Nearby ${categories[cat].first.lowercase()}"
        val b = PlaceListNavigationTemplate.Builder().setHeaderAction(Action.BACK)
        @Suppress("DEPRECATION")
        b.setTitle(title)

        val strip = ActionStrip.Builder()
        if (query == null) {
            val next = categories[(cat + 1) % categories.size].first
            strip.addAction(Action.Builder().setTitle(next).setOnClickListener {
                cat = (cat + 1) % categories.size
                load(); invalidate()
            }.build())
        }
        strip.addAction(Action.Builder().setTitle("Search").setOnClickListener {
            if (NavState.moving.value) CarToast.makeText(carContext, "Search is available when parked", CarToast.LENGTH_SHORT).show()
            else screenManager.push(SearchScreen(carContext))
        }.build())
        b.setActionStrip(strip.build())

        val list = results ?: return b.setLoading(true).build()
        val items = ItemList.Builder()
        if (list.isEmpty()) items.setNoItemsMessage("Nothing found nearby")
        val sel = CarHighlights.selected.value
        list.forEachIndexed { i, p ->
            val marker = PlaceMarker.Builder().setLabel("${i + 1}").build()
            items.addItem(
                Row.Builder()
                    .setTitle(if (i == sel) "▶ ${p.name}" else p.name)
                    .addText(spanned(DistanceSpan.create(carDistance(p.distanceM ?: 0.0)),
                        if (i == sel) "Tap again for routes" else p.address.ifBlank { null }))
                    .setMetadata(Metadata.Builder().setPlace(
                        androidx.car.app.model.Place.Builder(CarLocation.create(p.point.latitude(), p.point.longitude()))
                            .setMarker(marker).build()
                    ).build())
                    .setOnClickListener {
                        if (CarHighlights.selected.value == i) go(p)
                        else { CarHighlights.selected.value = i; invalidate() }
                    }
                    .build()
            )
        }
        return b.setItemList(items.build()).build()
    }

    private fun go(place: Place) {
        if (Settings.routePreview.value) {
            screenManager.push(RoutePreviewScreen(carContext, place))
            return
        }
        lifecycleScope.launch {
            try {
                NavState.navigateTo(place)
                screenManager.popToRoot()
            } catch (e: Exception) {
                CarToast.makeText(carContext, e.message ?: "Routing failed", CarToast.LENGTH_LONG).show()
            }
        }
    }
}
