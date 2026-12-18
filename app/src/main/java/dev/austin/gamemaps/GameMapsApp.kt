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
        Settings.init(this)
        dev.austin.gamemaps.nav.Favorites.init(this)
        dev.austin.gamemaps.nav.Places.init(this)
        dev.austin.gamemaps.nav.Stats.init(this)
        Voice.init(this)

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
