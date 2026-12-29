package dev.austin.gamemaps.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** User options, persisted in SharedPreferences and observable by phone + car UI. */
object Settings {
    private lateinit var prefs: SharedPreferences
    private val loaders = mutableListOf<() -> Unit>()

    /** Bumps on every change so map renderers can re-apply everything in one place. */
    private val _changed = MutableStateFlow(0)
    val changed: StateFlow<Int> = _changed

    class Toggle internal constructor(val key: String, private val default: Boolean) {
        private val _flow = MutableStateFlow(default)
        val flow: StateFlow<Boolean> = _flow
        val value: Boolean get() = _flow.value

        fun set(v: Boolean) {
            if (v == _flow.value) return
            _flow.value = v
            prefs.edit().putBoolean(key, v).apply()
            _changed.value++
        }

        internal fun load() { _flow.value = prefs.getBoolean(key, default) }
    }

    /** A pick-one setting stored as a string (e.g. the map theme's enum name). */
    class Choice internal constructor(val key: String, private val default: String) {
        private val _flow = MutableStateFlow(default)
        val flow: StateFlow<String> = _flow
        val value: String get() = _flow.value

        fun set(v: String) {
            if (v == _flow.value) return
            _flow.value = v
            prefs.edit().putString(key, v).apply()
            _changed.value++
        }

        internal fun load() { _flow.value = prefs.getString(key, default) ?: default }
    }

    private fun toggle(key: String, default: Boolean) =
        Toggle(key, default).also { t -> loaders += { t.load() } }

    private fun choice(key: String, default: String) =
        Choice(key, default).also { c -> loaders += { c.load() } }

    // Look
    val theme = choice("theme", "CITY")
    /** Player marker: the theme's arrow or a vehicle (map/Vehicle.kt enum name). */
    val vehicle = choice("vehicle", "ARROW")

    // Guidance
    val voice = toggle("voice", true)
    val metric = toggle("metric", false)
    val speedometer = toggle("speedometer", true)

    // Route (TomTom only; the free OSRM server ignores these)
    val avoidTolls = toggle("avoid_tolls", false)
    val avoidHighways = toggle("avoid_highways", false)
    val avoidFerries = toggle("avoid_ferries", false)

    // Map
    val traffic = toggle("traffic", true)
    val northUp = toggle("north_up", false)
    val autoZoom = toggle("auto_zoom", true)
    /** Traffic lights and stop signs along the route, and "At the light, turn left". */
    val signals = toggle("signals", true)
    /** License plate cameras (Flock etc.) along the route, and how many. Shown only, never announced. */
    val cameras = toggle("plate_cameras", true)
    /** Tilted, closer camera that looks down the road while navigating. */
    val drivingView = toggle("driving_view", true)
    /** Coming up on a turn or exit: tilt all the way, swoop in, and raise the buildings (needs drivingView). */
    val turnView = toggle("turn_view", true)
    /** Live clouds, rain and snow on themes that support it (Nordic). */
    val liveWeather = toggle("live_weather", true)

    /** Rain, snow, ice, storms and fog where you'll be when you get there. */
    val routeWeather = toggle("route_weather", true)

    /** Keep the streets along each route on the phone, so a missed turn with no signal can still be fixed. */
    val saveRouteMap = toggle("save_route_map", true)

    // Starting a route
    /** Show the different ways there (and pick one) before driving. */
    val routePreview = toggle("route_preview", true)

    // Car screen
    val carClearOfCard = toggle("car_clear_of_card", true)
    val carArrowLow = toggle("car_arrow_low", true)
    /** Where the arrow sits across the car screen: "auto" (re-centered on wide screens) or a % shift, -10..10. */
    val carCenter = choice("car_center", "auto")
    val carCenterSteps = listOf("auto", "-10", "-5", "0", "5", "10")
    fun carCenterLabel(v: String = carCenter.value) = when (v) {
        "auto" -> "Auto (re-centered on wide screens)"
        "0" -> "Middle of uncovered area"
        else -> v.toInt().let { if (it < 0) "${-it}% left" else "$it% right" }
    }
    fun cycleCarCenter() = carCenter.set(carCenterSteps[(carCenterSteps.indexOf(carCenter.value) + 1) % carCenterSteps.size])

    /** 3D buildings whenever zoomed in, not just in the eye-level turn view. */
    val buildings3d = toggle("buildings_3d", false)

    // Commute heads-up notifications (times and days live in nav/Commute)
    val commuteMorning = toggle("commute_morning", true)
    val commuteEvening = toggle("commute_evening", true)

    // Phone
    /** After arriving, play the drive back on the phone's map. */
    val tripReplay = toggle("trip_replay", true)
    val keepScreenOn = toggle("keep_screen_on", true)

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        loaders.forEach { it() }
    }
}
