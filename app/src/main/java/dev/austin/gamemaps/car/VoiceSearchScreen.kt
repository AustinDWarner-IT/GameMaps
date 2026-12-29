package dev.austin.gamemaps.car

import android.Manifest
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.R
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Places
import dev.austin.gamemaps.nav.VoiceCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Car 🎤: listens for one phrase, then acts on it like the phone's mic does —
 * "take me home", "go to work", "add a stop for gas", "faster route", "end route", or any place.
 */
class VoiceSearchScreen(carContext: CarContext) : Screen(carContext) {
    /** Null while listening; otherwise why we stopped (shown with Try again). */
    private var problem: String? = null
    private var job: Job? = null

    init {
        listen()
    }

    private fun listen() {
        job?.cancel()
        problem = null
        invalidate()
        if (!CarSpeech.hasMic(carContext)) {
            // First time only: Android asks on the phone. Best done parked; the phone app also asks at startup.
            carContext.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO)) { granted, _ ->
                if (Manifest.permission.RECORD_AUDIO in granted) listen()
                else fail("Voice search needs the microphone. Allow it in Game Maps on your phone.")
            }
            problem = "Allow the microphone on your phone to use voice search"
            invalidate()
            return
        }
        job = lifecycleScope.launch {
            val text = try {
                CarSpeech.listen(carContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e.message ?: "Voice search failed"); return@launch
            }
            if (text.isNullOrBlank()) fail("Didn't catch that") else act(text)
        }
    }

    private fun fail(why: String) {
        problem = why
        invalidate()
    }

    private fun act(said: String) {
        val routing = NavState.route.value != null
        when (val c = VoiceCommand.parse(said, routing)) {
            VoiceCommand.Home -> Places.home.value?.let { replaceWith { startTrip(it) } } ?: fail("Set Home on your phone first")
            VoiceCommand.Work -> Places.work.value?.let { replaceWith { startTrip(it) } } ?: fail("Set Work on your phone first")
            VoiceCommand.EndRoute -> {
                NavState.clear()
                CarToast.makeText(carContext, "Route ended", CarToast.LENGTH_SHORT).show()
                screenManager.popToRoot()
            }
            VoiceCommand.Faster -> {
                if (!routing) { fail("No route to speed up"); return }
                val manager = screenManager
                manager.popToRoot()
                // This screen is gone now, so run the check on the map screen's scope.
                // The answer is announced through NavState.alerts (toast + voice), like the Faster? button.
                val map = manager.top
                map.lifecycleScope.launch {
                    try { NavState.checkFaster() } catch (e: Exception) {
                        CarToast.makeText(map.carContext, e.message ?: "Couldn't check routes", CarToast.LENGTH_LONG).show()
                    }
                }
            }
            is VoiceCommand.AddStop -> replaceWith {
                if (c.category != null) screenManager.push(AddStopScreen(carContext, carStopKind(c.category)))
                else screenManager.push(SearchResultsScreen(carContext, c.query.orEmpty(), asStop = true))
            }
            is VoiceCommand.Search ->
                if (c.query.isBlank()) fail("Didn't catch a place — try again")
                else replaceWith { screenManager.push(SearchResultsScreen(carContext, c.query)) }
        }
    }

    /** Swap this screen for the next one, so Back goes to the map rather than to "Listening…". */
    private fun replaceWith(next: Screen.() -> Unit) {
        val manager = screenManager
        manager.pop()
        manager.top.next()
    }

    override fun onGetTemplate(): Template {
        val mic = CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_mic)).build()
        val why = problem
        val routing = NavState.route.value != null
        val msg = MessageTemplate.Builder(
            why ?: if (routing) "Say a place, “add a stop for gas”, or “end route”" else "Say a place, or “take me home”"
        )
            .setTitle(if (why == null) "Listening…" else "Voice search")
            .setHeaderAction(Action.BACK)
            .setIcon(mic)
        if (why != null) {
            msg.addAction(
                Action.Builder().setTitle("Try again").setBackgroundColor(CarColor.BLUE)
                    .setOnClickListener { listen() }.build()
            )
        }
        msg.addAction(Action.Builder().setTitle("Cancel").setOnClickListener { screenManager.pop() }.build())
        return msg.build()
    }
}

/** The phone's stop kinds -> the car's "Add a stop" list labels. */
internal fun carStopKind(kind: String) = if (kind == "EV") "EV charging" else kind
