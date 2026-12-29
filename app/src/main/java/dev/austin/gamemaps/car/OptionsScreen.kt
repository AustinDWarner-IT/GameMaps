package dev.austin.gamemaps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import dev.austin.gamemaps.map.MapTheme
import dev.austin.gamemaps.settings.Settings

/** Car-screen toggles. Hosts cap list length while driving, so most-used come first. */
class OptionsScreen(carContext: CarContext) : Screen(carContext) {
    init { watchParked() }

    private val options = listOf(
        "Voice guidance" to Settings.voice,
        "3D driving view" to Settings.drivingView,
        "Eye-level view at turns" to Settings.turnView,
        "3D buildings all the time" to Settings.buildings3d,
        "Keep map clear of turn card" to Settings.carClearOfCard,
        "Arrow near bottom" to Settings.carArrowLow,
        "Show traffic" to Settings.traffic,
        "Traffic lights & stop signs" to Settings.signals,
        "License plate cameras" to Settings.cameras,
        "Weather on your route" to Settings.routeWeather,
        "North up" to Settings.northUp,
        "Compare routes first" to Settings.routePreview,
        "Avoid tolls" to Settings.avoidTolls,
        "Avoid highways" to Settings.avoidHighways,
        "Auto-zoom with speed" to Settings.autoZoom,
        "Metric units" to Settings.metric,
    )

    override fun onGetTemplate(): Template = parkedOnly("Options") { build() }

    private fun build(): Template {
        val limit = if (carContext.carAppApiLevel >= 2) {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        } else 6

        val list = ItemList.Builder()
        // Tap to cycle themes: City -> Frontier -> Nordic -> ...
        list.addItem(
            Row.Builder()
                .setTitle("Map theme")
                .addText(MapTheme.current.label)
                .setOnClickListener {
                    Settings.theme.set(MapTheme.next(MapTheme.current).name)
                    invalidate()
                }
                .build()
        )
        list.addItem(
            Row.Builder()
                .setTitle("Your vehicle")
                .addText(dev.austin.gamemaps.map.Vehicle.current.label)
                .setOnClickListener { screenManager.push(VehicleScreen(carContext)) }
                .build()
        )
        // Tap to nudge the arrow left/right, for wide screens where it looks off-center.
        list.addItem(
            Row.Builder()
                .setTitle("Arrow position")
                .addText(Settings.carCenterLabel())
                .setOnClickListener { Settings.cycleCarCenter(); invalidate() }
                .build()
        )
        options.take((limit - 3).coerceAtLeast(0)).forEach { (title, s) ->
            list.addItem(
                Row.Builder()
                    .setTitle(title)
                    .setToggle(
                        Toggle.Builder { checked -> s.set(checked); invalidate() }
                            .setChecked(s.value)
                            .build()
                    )
                    .build()
            )
        }
        @Suppress("DEPRECATION")
        return ListTemplate.Builder()
            .setTitle("Options")
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}
