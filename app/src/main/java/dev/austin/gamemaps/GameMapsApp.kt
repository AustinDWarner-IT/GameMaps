package dev.austin.gamemaps

import android.app.Application
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Voice
import dev.austin.gamemaps.settings.Settings
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre

class GameMapsApp : Application() {
    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
        dev.austin.gamemaps.offline.OfflineMaps.init(this)
        Settings.init(this)
        dev.austin.gamemaps.nav.Favorites.init(this)
        dev.austin.gamemaps.nav.Places.init(this)
        dev.austin.gamemaps.nav.Stats.init(this)
        dev.austin.gamemaps.nav.Replays.init(this)
        dev.austin.gamemaps.nav.Parking.init(this)
        dev.austin.gamemaps.nav.Commute.init(this)
        dev.austin.gamemaps.nav.TripPlans.init(this)
        Voice.init(this)
        // Live clouds and weather (only fetches while a theme with live weather is picked).
        dev.austin.gamemaps.weather.Weather.start(MainScope())

        // Commute heads-up: keep the alarms armed, and re-arm when its switches change.
        MainScope().launch {
            combine(Settings.commuteMorning.flow, Settings.commuteEvening.flow) { a, b -> a to b }
                .collect { dev.austin.gamemaps.nav.Commute.schedule(this@GameMapsApp) }
        }

        // A route keeps GPS + the navigation notification alive; arriving / ending it lets go.
        MainScope().launch {
            NavState.route.collect { r ->
                dev.austin.gamemaps.nav.LocationService.setNavigating(this@GameMapsApp, r != null)
            }
        }

        // Changing a route option mid-trip re-routes right away.
        MainScope().launch {
            combine(
                Settings.avoidTolls.flow, Settings.avoidHighways.flow, Settings.avoidFerries.flow
            ) { a, b, c -> Triple(a, b, c) }
                .drop(1)
                .collect { NavState.recalculate() }
        }
    }
}
