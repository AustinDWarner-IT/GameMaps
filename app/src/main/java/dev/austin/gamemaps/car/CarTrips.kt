package dev.austin.gamemaps.car

import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Place
import dev.austin.gamemaps.nav.TripPlan
import dev.austin.gamemaps.nav.TripPlans
import dev.austin.gamemaps.settings.Settings
import kotlinx.coroutines.launch

/** Head to [place] from a car list: route choices first (Compare routes first, on by default), or go now. */
internal fun Screen.startTrip(place: Place) {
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

/** Set off on a planned trip, stops and all. */
internal fun Screen.startPlan(plan: TripPlan) {
    lifecycleScope.launch {
        try {
            TripPlans.start(carContext.applicationContext, plan)
            screenManager.popToRoot()
        } catch (e: Exception) {
            CarToast.makeText(carContext, e.message ?: "Routing failed", CarToast.LENGTH_LONG).show()
        }
    }
}

/** Add [place] as a stop on the current route, then back to the map. */
internal fun Screen.addStop(place: Place) {
    lifecycleScope.launch {
        try {
            val added = NavState.addStop(place)
            CarToast.makeText(carContext, if (added >= 1) "Stop added · +$added min" else "Stop added", CarToast.LENGTH_SHORT).show()
            screenManager.popToRoot()
        } catch (e: Exception) {
            CarToast.makeText(carContext, e.message ?: "Couldn't add stop", CarToast.LENGTH_LONG).show()
        }
    }
}
