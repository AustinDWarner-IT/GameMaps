package dev.austin.gamemaps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import dev.austin.gamemaps.nav.Favorites
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Place
import dev.austin.gamemaps.nav.Places
import dev.austin.gamemaps.nav.TripPlans
import dev.austin.gamemaps.nav.formatDistance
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
        }.take(limit - 1)

        val plans = TripPlans.soon().take(2)
        val items = ItemList.Builder()
        items.addItem(
            Row.Builder()
                .setTitle("🎤 Search by voice")
                .addText(if (rows.isEmpty()) "Or set Home/Work and save places with ☆ on your phone" else "Say a place, or “take me home”")
                .setOnClickListener { screenManager.push(VoiceSearchScreen(carContext)) }
                .build()
        )
        plans.forEach { p ->
            items.addItem(
                Row.Builder()
                    .setTitle("🗓 ${p.to.name}")
                    .addText(listOfNotNull(p.leaveBy?.let { "Leave by ${TripPlans.time(it)}" }, p.stopsText, "be there by ${TripPlans.time(p.arriveBy)}").joinToString(" · "))
                    .setOnClickListener { startPlan(p) }
                    .build()
            )
        }
        rows.take(limit - 1 - plans.size).forEach { (title, place) ->
            items.addItem(
                Row.Builder()
                    .setTitle(title)
                    .apply { detail(place)?.let { addText(it) } }
                    .setOnClickListener { startTrip(place) }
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
