package dev.austin.gamemaps.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.EtaShare
import dev.austin.gamemaps.nav.Cameras
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Places
import dev.austin.gamemaps.nav.displaySpeed
import dev.austin.gamemaps.nav.formatDistance
import dev.austin.gamemaps.settings.Settings
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Car "More" while navigating: text your ETA, live ride numbers, and Options. */
class TripScreen(carContext: CarContext) : Screen(carContext) {
    private var ticker: Job? = null

    init {
        // Refresh the numbers every few seconds while this screen is showing.
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                ticker = lifecycleScope.launch { while (true) { delay(5000); invalidate() } }
            }
            override fun onStop(owner: LifecycleOwner) { ticker?.cancel() }
        })
    }

    override fun onGetTemplate(): Template {
        val t = NavState.liveTrip()
        val list = ListTemplate.Builder().setHeaderAction(Action.BACK).setTitle("Trip")
        val items = ItemList.Builder()
        val unit = if (Settings.metric.value) "km/h" else "mph"
        if (t != null) {
            val at = SimpleDateFormat("h:mm a", Locale.US).format(Date(t.arrivalEpochMs))
            items.addItem(Row.Builder()
                .setTitle(Places.etaName?.let { "Text $it my ETA" } ?: "Text my ETA")
                .addText("Arriving $at · ${formatDistance(t.remainingM)} left")
                .setOnClickListener { screenManager.push(EtaConfirmScreen(carContext)) }
                .build())
            items.addItem(Row.Builder()
                .setTitle("Driving ${minutes(t.elapsedMs)} · ${formatDistance(t.drivenM)}")
                .addText("Avg ${displaySpeed(t.avgSpeedMs)} $unit · top ${displaySpeed(t.topSpeedMs)} $unit")
                .build())
            // One row for stops and traffic: cars allow six rows, and Options has to fit.
            val delay = if (t.trafficDelayS >= 60) "Traffic +${(t.trafficDelayS / 60).toInt()} min" else null
            if (t.stops.isNotEmpty()) {
                items.addItem(Row.Builder().setTitle("Stops (${t.stops.size}): change or reorder").setBrowsable(true)
                    .addText(listOfNotNull("Next: ${t.stops.first().name}", delay).joinToString(" · "))
                    .setOnClickListener { screenManager.push(StopsScreen(carContext)) }.build())
            } else if (delay != null) items.addItem(Row.Builder().setTitle(delay).addText("No stops").build())
        }
        t?.weather?.let { w ->
            items.addItem(Row.Builder().setTitle(w.substringBefore("  ·")).addText(w.substringAfter("·  ").replaceFirstChar { it.uppercase() }).build())
        }
        if (t != null && Settings.cameras.value) {
            items.addItem(Row.Builder()
                .setTitle("Plate cameras passed: ${Cameras.progress(t.cameras)}")
                .addText("Ones mapped on OpenStreetMap; there may be more")
                .build())
        }
        items.addItem(Row.Builder().setTitle("Options").setBrowsable(true)
            .setOnClickListener { screenManager.push(OptionsScreen(carContext)) }.build())
        @Suppress("DEPRECATION")
        return list.setSingleList(items.build()).build()
    }

    private fun minutes(ms: Long): String {
        val m = (ms / 60_000).toInt()
        return if (m < 60) "$m min" else "${m / 60} h ${m % 60} min"
    }
}

/** Shows the exact text and who gets it; nothing is sent until you press Send. */
class EtaConfirmScreen(carContext: CarContext) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val name = Places.etaName
        if (name == null) {
            return MessageTemplate.Builder("Pick who gets your ETA in Game Maps on your phone: Menu › Saved places.")
                .setTitle("Text my ETA").setHeaderAction(Action.BACK).build()
        }
        val msg = EtaShare.message()
        if (!EtaShare.canSendDirectly(carContext)) {
            return MessageTemplate.Builder("To text from the car, open Saved places on your phone and tap \"Send without opening Messages\".")
                .setTitle("Text $name").setHeaderAction(Action.BACK).build()
        }
        return MessageTemplate.Builder(msg)
            .setTitle("Text $name?")
            .setHeaderAction(Action.BACK)
            .addAction(Action.Builder().setTitle("Send").setFlags(Action.FLAG_PRIMARY).setOnClickListener {
                val ctx = carContext
                val tried = EtaShare.send(ctx, msg) { fail ->
                    CarToast.makeText(ctx, if (fail == null) "Sent to $name" else "Text not sent: $fail", CarToast.LENGTH_LONG).show()
                }
                if (!tried) CarToast.makeText(ctx, "Couldn't send. Check texting in Saved places on your phone", CarToast.LENGTH_LONG).show()
                screenManager.pop()
            }.build())
            .addAction(Action.Builder().setTitle("Cancel").setOnClickListener { screenManager.pop() }.build())
            .build()
    }
}
