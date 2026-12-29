package dev.austin.gamemaps.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.Cameras
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Place
import dev.austin.gamemaps.nav.formatDistance
import kotlinx.coroutines.launch

/**
 * Route choices on the car screen: the map shows every way there, the list picks one
 * (highlighted on the map), Go starts it. Back drops the preview.
 */
class RoutePreviewScreen(carContext: CarContext, private val place: Place) : Screen(carContext) {

    init {
        lifecycleScope.launch {
            try {
                NavState.previewTo(place)
            } catch (e: Exception) {
                CarToast.makeText(carContext, e.message ?: "Routing failed", CarToast.LENGTH_LONG).show()
                screenManager.pop()
                return@launch
            }
            invalidate()
        }
        lifecycleScope.launch { NavState.preview.collect { invalidate() } }
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            // Backed out without starting: stop previewing.
            override fun onDestroy(owner: LifecycleOwner) {
                if (NavState.preview.value?.place == place) NavState.cancelPreview()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val p = NavState.preview.value?.takeIf { it.place == place }
        val b = RoutePreviewNavigationTemplate.Builder().setHeaderAction(Action.BACK)
        @Suppress("DEPRECATION")
        b.setTitle(place.name)
        if (p == null) return b.setLoading(true).build()

        val fastest = p.routes.first().durationS
        val list = ItemList.Builder()
        p.routes.forEachIndexed { i, r ->
            val mins = Math.round(r.durationS / 60.0).toInt().coerceAtLeast(1)
            val slower = Math.round((r.durationS - fastest) / 60.0).toInt()
            val tag = when {
                r.trafficDelayS >= 120 -> "+${Math.round(r.trafficDelayS / 60).toInt()} min traffic"
                i == 0 && p.routes.size > 1 -> "Fastest"
                slower >= 1 -> "+$slower min"
                else -> null
            }
            list.addItem(
                Row.Builder()
                    .setTitle(listOfNotNull(if (mins < 60) "$mins min" else "${mins / 60} h ${mins % 60} min", tag).joinToString("  ·  "))
                    .addText(listOfNotNull(formatDistance(r.distanceM), r.via?.let { "via $it" }).joinToString("  ·  "))
                    .apply { p.cameras?.getOrNull(i)?.let { addText(Cameras.label(it.size)) } }
                    .build()
            )
        }
        list.setSelectedIndex(p.selected)
        list.setOnSelectedListener { NavState.selectPreview(it) }

        return b.setItemList(list.build())
            .setNavigateAction(
                Action.Builder()
                    .setTitle("Go")
                    .setOnClickListener {
                        NavState.startPreview()
                        screenManager.popToRoot()
                    }
                    .build()
            )
            .build()
    }
}
