package dev.austin.gamemaps.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Place
import dev.austin.gamemaps.nav.SearchClient
import kotlinx.coroutines.launch
import org.maplibre.geojson.Point

/**
 * Car "Add stop": pick a kind of place, then one of the matches along your route
 * (each shows how many minutes it adds). Also lets you skip the next stop.
 */
class AddStopScreen(carContext: CarContext, private val category: String? = null) : Screen(carContext) {
    private var results: List<Place>? = null

    init {
        if (category != null) lifecycleScope.launch {
            val here = NavState.location.value?.let { Point.fromLngLat(it.longitude, it.latitude) }
            results = try {
                SearchClient.alongRoute(if (category == "EV charging") "ev" else category.lowercase(), NavState.routeAhead(), here)
            } catch (e: Exception) {
                CarToast.makeText(carContext, e.message ?: "Search failed", CarToast.LENGTH_LONG).show()
                emptyList()
            }
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val list = ListTemplate.Builder().setHeaderAction(Action.BACK)
        if (category == null) {
            list.setTitle("Add a stop")
            val items = ItemList.Builder()
            NavState.stops.value.firstOrNull()?.let { next ->
                items.addItem(Row.Builder().setTitle("Skip ${next.name}").setOnClickListener {
                    lifecycleScope.launch {
                        try { NavState.skipStop(); screenManager.pop() } catch (e: Exception) {
                            CarToast.makeText(carContext, e.message ?: "Couldn't skip", CarToast.LENGTH_LONG).show()
                        }
                    }
                }.build())
            }
            // Typed search for any place (parked only: Android Auto blocks the keyboard while moving).
            items.addItem(Row.Builder().setTitle("Search any place").setBrowsable(true)
                .setOnClickListener {
                    if (NavState.moving.value) CarToast.makeText(carContext, "Search is available when parked", CarToast.LENGTH_SHORT).show()
                    else screenManager.push(SearchScreen(carContext, forStop = true))
                }.build())
            listOf("Gas", "Food", "Coffee", "EV charging", "Parking", "Grocery").take(listLimit(carContext) - 2).forEach { c ->
                items.addItem(Row.Builder().setTitle(c).setBrowsable(true)
                    .setOnClickListener { screenManager.push(AddStopScreen(carContext, c)) }.build())
            }
            @Suppress("DEPRECATION")
            return list.setSingleList(items.build()).build()
        }

        list.setTitle("$category on your way")
        val r = results ?: return list.setLoading(true).build()
        val items = ItemList.Builder().setNoItemsMessage("Nothing along your route")
        r.take(listLimit(carContext)).forEach { place ->
            items.addItem(Row.Builder().setTitle(place.name)
                .apply { detail(place)?.let { addText(it) } }
                .setOnClickListener {
                    lifecycleScope.launch {
                        try {
                            val added = NavState.addStop(place)
                            CarToast.makeText(carContext,
                                if (added >= 1) "Stop added · +$added min" else "Stop added", CarToast.LENGTH_SHORT).show()
                            screenManager.popToRoot()
                        } catch (e: Exception) {
                            CarToast.makeText(carContext, e.message ?: "Couldn't add stop", CarToast.LENGTH_LONG).show()
                        }
                    }
                }.build())
        }
        @Suppress("DEPRECATION")
        return list.setSingleList(items.build()).build()
    }
}
