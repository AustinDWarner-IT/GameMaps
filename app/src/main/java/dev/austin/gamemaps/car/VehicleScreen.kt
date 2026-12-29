package dev.austin.gamemaps.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import dev.austin.gamemaps.map.Vehicle
import dev.austin.gamemaps.settings.Settings

/** Pick the player marker on the car screen. Parked only. Saved like every other option. */
class VehicleScreen(carContext: CarContext) : Screen(carContext) {
    init { watchParked() }

    override fun onGetTemplate(): Template = parkedOnly("Vehicle") {
        val all = Vehicle.entries.take(listLimit(carContext))
        val list = ItemList.Builder()
        all.forEach { v -> list.addItem(Row.Builder().setTitle(v.label).build()) }
        list.setSelectedIndex(all.indexOf(Vehicle.current).coerceAtLeast(0))
        list.setOnSelectedListener { i ->
            all.getOrNull(i)?.let {
                Settings.vehicle.set(it.name)
                CarToast.makeText(carContext, "Driving as: ${it.label}", CarToast.LENGTH_SHORT).show()
            }
        }
        @Suppress("DEPRECATION")
        ListTemplate.Builder()
            .setTitle("Vehicle")
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}
