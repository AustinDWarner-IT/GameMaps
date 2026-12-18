package dev.austin.gamemaps.car

import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.austin.gamemaps.nav.NavState
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Driving restrictions: settings, the vehicle picker and keyboard search only while parked.
 * (Android Auto also limits list lengths and disables typing on its own while moving.)
 * Call [watchParked] once from the screen's init so it refreshes when you stop or pull away.
 */
internal fun Screen.watchParked() {
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            NavState.moving.drop(1).collect { invalidate() }
        }
    }
}

internal fun parkedOnly(title: String, build: () -> Template): Template =
    if (NavState.moving.value) {
        MessageTemplate.Builder("Available when parked")
            .setTitle(title)
            .setHeaderAction(Action.BACK)
            .build()
    } else build()
