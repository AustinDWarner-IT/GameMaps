package dev.austin.gamemaps.car

import android.content.Intent
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.ExternalNav
import kotlinx.coroutines.launch
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import dev.austin.gamemaps.nav.LocationService

class GameMapsCarAppService : CarAppService() {
    /**
     * Debug builds accept any host (the Desktop Head Unit, emulators). Release builds only talk
     * to the Android Auto / Automotive hosts Google signs (the library's published allowlist).
     */
    override fun createHostValidator(): HostValidator =
        if (dev.austin.gamemaps.BuildConfig.DEBUG) HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        else HostValidator.Builder(applicationContext)
            .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
            .build()

    override fun onCreateSession(): Session = GameMapsSession()
}

class GameMapsSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        LocationService.acquire(carContext)
        dev.austin.gamemaps.nav.CarLink.sessionStarted()
        // Back in the car: the saved parking spot is done with.
        dev.austin.gamemaps.nav.Parking.clear()
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                // Phone left Android Auto = the car is parked right here (if the GPS fix is fresh).
                dev.austin.gamemaps.nav.NavState.location.value
                    ?.takeIf { System.currentTimeMillis() - it.time < 3 * 60_000 }
                    ?.let { dev.austin.gamemaps.nav.Parking.save(org.maplibre.geojson.Point.fromLngLat(it.longitude, it.latitude), auto = true) }
                LocationService.release(carContext)
                dev.austin.gamemaps.nav.CarLink.sessionEnded()
            }
        })
        handle(intent)
        return NavScreen(carContext)
    }

    override fun onNewIntent(intent: Intent) = handle(intent)

    /** Assistant / Android Auto "navigate to": start the route right away. */
    private fun handle(intent: Intent) {
        if (intent.action != CarContext.ACTION_NAVIGATE) return
        val target = ExternalNav.parse(intent) ?: return
        lifecycleScope.launch {
            try {
                val name = ExternalNav.go(target)
                CarToast.makeText(carContext, "Heading to $name", CarToast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                CarToast.makeText(carContext, e.message ?: "Couldn't find that place", CarToast.LENGTH_LONG).show()
            }
        }
    }
}
