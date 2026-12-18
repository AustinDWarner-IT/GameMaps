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
    // Allow-all is fine for a personal sideloaded build. Tighten if you ever publish.
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

    override fun onCreateSession(): Session = GameMapsSession()
}

class GameMapsSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        LocationService.acquire(carContext)
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) = LocationService.release(carContext)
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
