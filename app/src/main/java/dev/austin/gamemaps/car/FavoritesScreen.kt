package dev.austin.gamemaps.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.Favorites
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Place
import dev.austin.gamemaps.nav.Places
import dev.austin.gamemaps.nav.formatDistance
import kotlinx.coroutines.launch
import org.maplibre.geojson.Point

/** Home, Work, favorites and recent places on the car screen: one tap to go (no typing while driving). */
class FavoritesScreen(carContext: CarContext) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val limit = listLimit(carContext)
        val here = NavState.location.value?.let { Point.fromLngLat(it.longitude, it.latitude) }
        val home = Places.withDistance(Places.home.value, here)
        val work = Places.withDistance(Places.work.value, here)
        val favs = Favorites.withDistance(here)
        val recents = Places.recentsFor(here, favs + listOfNotNull(home, work))

        val rows = buildList {
            home?.let { add("Home" to it) }
            work?.let { add("Work" to it) }
            favs.forEach { add("★ ${it.name}" to it) }
            recents.forEach { add("↺ ${it.name}" to it) }
        }.take(limit)

        val items = ItemList.Builder()
        if (rows.isEmpty()) items.setNoItemsMessage("Set Home/Work or save places with ☆ on your phone")
        rows.forEach { (title, place) ->
            items.addItem(
                Row.Builder()
                    .setTitle(title)
                    .apply { detail(place)?.let { addText(it) } }
                    .setOnClickListener { go(place) }
                    .build()
            )
        }
        @Suppress("DEPRECATION")
        return ListTemplate.Builder()
            .setTitle("Places")
            .setHeaderAction(Action.BACK)
            .setSingleList(items.build())
            .build()
    }

    private fun go(place: Place) {
        // Compare routes first (on by default), or just go.
        if (dev.austin.gamemaps.settings.Settings.routePreview.value) {
            screenManager.push(RoutePreviewScreen(carContext, place))
            return
        }
        lifecycleScope.launch {
            try {
                NavState.navigateTo(place)
                screenManager.pop()
            } catch (e: Exception) {
                CarToast.makeText(carContext, e.message ?: "Routing failed", CarToast.LENGTH_LONG).show()
            }
        }
    }
}

internal fun detail(p: Place): String? = listOfNotNull(
    p.detourS?.let { "+${Math.ceil(it / 60.0).toInt()} min" },
    p.distanceM?.let(::formatDistance),
    p.address.ifBlank { null },
).joinToString(" · ").ifBlank { null }

internal fun listLimit(ctx: CarContext): Int =
    if (ctx.carAppApiLevel >= 2) {
        ctx.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
    } else 6
