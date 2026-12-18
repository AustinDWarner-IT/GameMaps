package dev.austin.gamemaps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.TripSummary
import dev.austin.gamemaps.nav.displaySpeed
import dev.austin.gamemaps.nav.formatDistance
import dev.austin.gamemaps.settings.Settings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** "Arrived at …" with the trip's numbers. Done (or 30 s) goes back to the map in free drive. */
class ArrivalScreen(carContext: CarContext, private val trip: TripSummary) : Screen(carContext) {
    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                lifecycleScope.launch { delay(30_000); if (screenManager.top === this@ArrivalScreen) screenManager.pop() }
            }
        })
    }

    override fun onGetTemplate(): Template {
        val unit = if (Settings.metric.value) "km/h" else "mph"
        val mins = (trip.durationMs / 60_000).toInt().coerceAtLeast(1)
        val dur = if (mins >= 60) "${mins / 60} h ${mins % 60} min" else "$mins min"
        val at = if (trip.arrivedAtMs > 0) SimpleDateFormat("h:mm a", Locale.US).format(Date(trip.arrivedAtMs)) else null
        val pane = Pane.Builder()
            .addRow(Row.Builder().setTitle("$dur · ${formatDistance(trip.distanceM)}")
                .addText(listOfNotNull(at?.let { "Arrived $it" },
                    if (trip.stops > 0) "${trip.stops} stop${if (trip.stops == 1) "" else "s"}" else null).joinToString(" · ").ifBlank { "Trip time · distance" })
                .build())
            .addRow(Row.Builder().setTitle("Average ${displaySpeed(trip.avgSpeedMs)} $unit")
                .addText("Top speed ${displaySpeed(trip.topSpeedMs)} $unit").build())
            .addRow(Row.Builder().setTitle("Parking spot saved").addText("Find it later from the phone's Menu").build())
            .addAction(Action.Builder().setTitle("Done").setFlags(Action.FLAG_PRIMARY)
                .setOnClickListener { screenManager.pop() }.build())
            .build()
        @Suppress("DEPRECATION")
        return PaneTemplate.Builder(pane)
            .setTitle("Arrived at ${trip.destination ?: "your destination"}")
            .setHeaderAction(Action.BACK)
            .build()
    }
}
