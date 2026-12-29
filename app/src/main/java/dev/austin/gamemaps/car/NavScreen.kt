package dev.austin.gamemaps.car

import android.Manifest
import android.content.pm.PackageManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat
import dev.austin.gamemaps.R
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.formatDistance
import dev.austin.gamemaps.settings.Settings
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Car screen. Google's NavigationTemplate draws the turn card + buttons;
 * CarMapRenderer draws our game-styled map underneath.
 */
class NavScreen(carContext: CarContext) : Screen(carContext) {
    private val renderer = CarMapRenderer(carContext, lifecycle)
    private var text: String? = null
    private var dist: String? = null

    init {
        // Zoom <-> Re-center swap on the map strip.
        renderer.onViewChanged = { invalidate() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Mute button icon follows the voice setting (phone or car can change it).
                launch { Settings.voice.flow.collect { invalidate() } }
                launch {
                    NavState.rerouting.collect { on ->
                        if (on) CarToast.makeText(carContext, "Rerouting…", CarToast.LENGTH_SHORT).show()
                    }
                }
                launch {
                    // Trip summary on the car screen when you get there.
                    NavState.arrived.collect { trip ->
                        delay(6_000) // let the camera circle the destination first
                        if (NavState.route.value != null && !NavState.justArrived) return@collect // already off again
                        screenManager.popToRoot()
                        screenManager.push(ArrivalScreen(carContext, trip))
                    }
                }
                launch {
                    NavState.alerts.collect {
                        CarToast.makeText(carContext, it, CarToast.LENGTH_LONG).show()
                    }
                }
                combine(
                    NavState.guidance, NavState.distanceToNext, NavState.eta, Settings.metric.flow,
                ) { t, d, e, _ ->
                    t to listOfNotNull(d?.let(::formatDistance), e).joinToString(" · ").ifBlank { null }
                }
                    .collect { (t, d) ->
                        if (t != text || d != dist) {
                            text = t; dist = d
                            invalidate()
                        }
                    }
            }
        }
    }

    override fun onGetTemplate(): Template {
        val granted = ContextCompat.checkSelfPermission(
            carContext, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return MessageTemplate.Builder("Open Game Maps on your phone once to allow location.")
                .setTitle("Game Maps")
                .build()
        }

        val strip = ActionStrip.Builder()
        if (NavState.route.value != null) {
            strip.addAction(
                Action.Builder()
                    .setTitle("End")
                    .setOnClickListener { NavState.clear() }
                    .build()
            )
            strip.addAction(
                Action.Builder()
                    .setTitle("+ Stop")
                    .setOnClickListener { screenManager.push(AddStopScreen(carContext)) }
                    .build()
            )
            strip.addAction(
                Action.Builder()
                    .setTitle("Faster?")
                    .setOnClickListener {
                        lifecycleScope.launch {
                            // Result is announced via NavState.alerts (CarToast + voice).
                            try { NavState.checkFaster() } catch (e: Exception) {
                                CarToast.makeText(carContext, e.message ?: "Couldn't check routes", CarToast.LENGTH_LONG).show()
                            }
                        }
                    }
                    .build()
            )
        } else {
            // No route: Home/Work/favorites/recents (the strip holds at most 4 actions).
            strip.addAction(
                Action.Builder()
                    .setTitle("Places")
                    .setOnClickListener { screenManager.push(FavoritesScreen(carContext)) }
                    .build()
            )
        }
        // While routing the strip is full, so Options moves into "More" (with Text ETA + trip numbers).
        val routing = NavState.route.value != null
        strip
            .addAction(
                Action.Builder()
                    .setTitle(if (routing) "More" else "Options")
                    .setOnClickListener {
                        screenManager.push(if (routing) TripScreen(carContext) else OptionsScreen(carContext))
                    }
                    .build()
            )

        // Map buttons (Android Auto can't tap icons on the map itself): at most 4.
        //  Voice search, Zoom (or Re-center once zoomed out), Nearby places, Mute.
        // (The vehicle picker only works parked, so it lives in Options.)
        fun icon(res: Int) = CarIcon.Builder(IconCompat.createWithResource(carContext, res)).build()
        val mapStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setIcon(icon(R.drawable.ic_mic))
                    .setOnClickListener { screenManager.push(VoiceSearchScreen(carContext)) }
                    .build()
            )
            .addAction(
                if (renderer.isDefaultView) Action.Builder()
                    .setIcon(icon(R.drawable.ic_zoom))
                    .setOnClickListener { renderer.toggleZoom() }
                    .build()
                else Action.Builder()
                    .setIcon(icon(R.drawable.ic_recenter))
                    .setOnClickListener { renderer.recenter() }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(icon(R.drawable.ic_search))
                    .setOnClickListener { screenManager.push(NearbyScreen(carContext)) }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(icon(if (Settings.voice.value) R.drawable.ic_volume_on else R.drawable.ic_volume_off))
                    .setOnClickListener {
                        Settings.voice.set(!Settings.voice.value)
                        CarToast.makeText(carContext, if (Settings.voice.value) "Voice on" else "Muted", CarToast.LENGTH_SHORT).show()
                    }
                    .build()
            )
            .build()
        val builder = NavigationTemplate.Builder().setActionStrip(strip.build()).setMapActionStrip(mapStrip)

        text?.let { t ->
            val info = MessageInfo.Builder(t)
            dist?.let { info.setText(it) }
            builder.setNavigationInfo(info.build())
        }
        return builder.build()
    }
}
