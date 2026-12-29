package dev.austin.gamemaps.car

import android.app.Presentation
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.austin.gamemaps.map.LanesView
import dev.austin.gamemaps.map.SpeedView
import dev.austin.gamemaps.map.TimeLeftView
import kotlinx.coroutines.flow.combine
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import dev.austin.gamemaps.map.MapOverlayView
import dev.austin.gamemaps.map.MapStyler
import dev.austin.gamemaps.map.MapTheme
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

/**
 * Renders a normal MapLibre MapView onto the Android Auto surface by putting it in a
 * Presentation on a VirtualDisplay backed by that surface.
 */
class CarMapRenderer(
    private val carContext: CarContext,
    lifecycle: Lifecycle,
) : SurfaceCallback {

    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var mapView: MapView? = null
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var scope: CoroutineScope? = null
    private var zoomBias = CAR_CLOSER
    /** False while something else holds the camera (kept for Re-center). */
    private var following = true
    private var driver: dev.austin.gamemaps.map.MapDriver? = null
    private var marker: dev.austin.gamemaps.map.VehicleMarkerView? = null

    /** Called when the view leaves / returns to the default follow view (the map strip swaps Zoom for Re-center). */
    var onViewChanged: (() -> Unit)? = null

    /** Following the vehicle at the normal zoom. */
    val isDefaultView: Boolean get() = following && zoomBias == CAR_CLOSER && CarHighlights.selected.value < 0
    private var surfaceW = 0
    private var surfaceH = 0
    /** Part of the surface not covered by the turn card / action strip (from the host). */
    private var visibleArea: Rect? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(this@CarMapRenderer)
            }
        })
    }

    override fun onSurfaceAvailable(container: SurfaceContainer) {
        val surface = container.surface ?: return
        teardown()

        val dm = carContext.getSystemService(DisplayManager::class.java)
        val vd = dm.createVirtualDisplay(
            "GameMapsCar", container.width, container.height, container.dpi,
            surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
        )
        virtualDisplay = vd
        surfaceW = container.width
        surfaceH = container.height

        val pres = Presentation(carContext, vd.display)
        val mv = MapView(pres.context)
        // Map + the theme's texture overlay (paper / frost / vignette).
        val overlay = MapOverlayView(pres.context).apply { setTheme(MapTheme.current) }
        val weather = dev.austin.gamemaps.weather.WeatherOverlayView(pres.context, inCar = true)
        // Speedometer + lane arrows sit inside the part of the screen the host leaves uncovered.
        val pc = pres.context
        val d = pc.resources.displayMetrics.density
        val speed = SpeedView(pc).apply { setTheme(MapTheme.current); visibility = View.GONE }
        val lanes = LanesView(pc).apply { setTheme(MapTheme.current); visibility = View.GONE }
        val time = TimeLeftView(pc).apply { setTheme(MapTheme.current); visibility = View.GONE }
        // Time left sits on top of the speedometer: the car's own map buttons are on the other side.
        val corner = LinearLayout(pc).apply {
            orientation = LinearLayout.VERTICAL
            addView(time, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = (6 * d).toInt(); bottomMargin = (4 * d).toInt() })
            addView(speed, LinearLayout.LayoutParams(-2, -2))
        }
        val hud = FrameLayout(pc).apply {
            addView(corner, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = (4 * d).toInt(); bottomMargin = (8 * d).toInt()
            })
            addView(lanes, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = (8 * d).toInt()
            })
        }
        // Car screens run from 800x480 up to wide 1920x720 panels at very different dpi:
        // size the speedometer and lane arrows to the screen's short side.
        val shortDp = minOf(container.width, container.height) / d
        val hudScale = (shortDp / 420f).coerceIn(0.7f, 1.3f)
        corner.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            v.pivotX = 0f; v.pivotY = v.height.toFloat(); v.scaleX = hudScale; v.scaleY = hudScale
        }
        lanes.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            v.pivotX = v.width / 2f; v.pivotY = 0f; v.scaleX = hudScale; v.scaleY = hudScale
        }
        // The vehicle marker sits above the map and its texture, under the HUD: never hidden by a layer.
        val mk = dev.austin.gamemaps.map.VehicleMarkerView(pc).apply {
            setLook(MapTheme.current, dev.austin.gamemaps.map.Vehicle.current)
        }
        marker = mk
        pres.setContentView(FrameLayout(pc).apply {
            addView(mv); addView(overlay); addView(weather); addView(mk); addView(hud)
        })
        carOverlay = overlay
        carSpeed = speed; carLanes = lanes; carTime = time; carHud = hud
        placeHud()
        mv.onCreate(null)
        mv.onStart()
        mv.onResume()
        pres.show()
        presentation = pres
        mapView = mv

        val sc = MainScope()
        scope = sc
        mv.getMapAsync { m ->
            map = m
            weather.map = m
            m.addOnCameraMoveListener { weather.invalidate() }
            driver = dev.austin.gamemaps.map.MapDriver(m, mk, ::padding,
                following = { following && CarHighlights.selected.value < 0 }, zoomBias = { zoomBias }, highwayZoom = CAR_HIGHWAY_ZOOM).also { it.start() }
            sc.launch {
                NavState.route.combine(NavState.stops) { r, _ -> r }
                    .collect { r -> style?.let { MapStyler.updateRoute(it, r) } }
            }
            // Route choices: draw them all and frame them; back to following you when done.
            sc.launch {
                NavState.preview.collect { p ->
                    val s = style; val mm = map ?: return@collect
                    s?.let { MapStyler.updateRoute(it, NavState.route.value) }
                    if (p != null) {
                        if (p.place !== framed) {
                            framed = p.place
                            // Fit into the part of the screen the route list card leaves uncovered.
                            val v = va()
                            val e = (32 * d).toInt()
                            MapStyler.showOverview(mm, p.routes.flatMap { it.points }, intArrayOf(
                                (v?.left ?: 0) + e, (v?.top ?: 0) + e,
                                (if (v != null) surfaceW - v.right else 0).coerceAtLeast(0) + e,
                                (if (v != null) surfaceH - v.bottom else 0).coerceAtLeast(0) + e,
                            ))
                        }
                    } else if (framed != null) {
                        framed = null
                        MapStyler.resetCamera(mm)
                    }
                }
            }
            sc.launch { NavState.incidents.collect { list -> style?.let { MapStyler.updateIncidents(it, list) } } }
            sc.launch { NavState.signals.collect { list -> style?.let { MapStyler.updateSignals(it, list) } } }
            sc.launch { NavState.cameras.collect { list -> style?.let { MapStyler.updateCameras(it, list) } } }
            sc.launch { NavState.weather.collect { list -> style?.let { MapStyler.updateWeather(it, list) } } }
            sc.launch {
                NavState.timeLeft.combine(Settings.metric.flow) { t, _ -> t }.collect { t ->
                    carTime?.apply { update(t); visibility = if (t != null) View.VISIBLE else View.GONE }
                }
            }
            // New trip: line draws out, camera swoops down behind the arrow. Arrival: circle the destination.
            sc.launch {
                NavState.tripStarted.collect { r ->
                    val s = style ?: return@collect; val mm = map ?: return@collect
                    MapStyler.revealRoute(s, r)
                    MapStyler.playIntro(mm)
                }
            }
            sc.launch {
                NavState.arrived.collect {
                    val mm = map ?: return@collect
                    NavState.route.value?.points?.lastOrNull()?.let { d -> MapStyler.playArrival(mm, d) }
                }
            }
            sc.launch { NavState.location.collect { refreshSpeed() } }
            sc.launch {
                Settings.vehicle.flow.collect { marker?.setLook(MapTheme.current, dev.austin.gamemaps.map.Vehicle.current) }
            }
            // Places listed on the Nearby screen: markers, and the highlighted one framed on the map.
            sc.launch {
                CarHighlights.places.combine(CarHighlights.selected) { ps, sel -> ps to sel }.collect { (ps, sel) ->
                    val st = style ?: return@collect
                    MapStyler.updateNearby(st, ps, sel)
                    val mm = map ?: return@collect
                    val pick = ps.getOrNull(sel)
                    if (pick != null) {
                        MapStyler.lookAt(mm, pick.point, 15.5)
                    } else if (ps.isEmpty()) {
                        driver?.recenter()
                    }
                }
            }
            sc.launch { NavState.speedLimitKmh.collect { refreshSpeed() } }
            sc.launch { Settings.speedometer.flow.collect { refreshSpeed() } }
            sc.launch {
                NavState.lanes.collect { l ->
                    carLanes?.apply { setLanes(l); visibility = if (l != null) View.VISIBLE else View.GONE }
                }
            }
            sc.launch {
                Settings.changed.collect {
                    style?.let { MapStyler.applySettings(it) }
                }
            }
            sc.launch {
                kotlinx.coroutines.flow.combine(dev.austin.gamemaps.weather.Weather.now, Settings.changed) { w, _ -> w }
                    .collect { weather.refresh() }
            }
            sc.launch {
                dev.austin.gamemaps.weather.Clouds.mosaic.collect { style?.let { MapStyler.updateClouds(it) } }
            }
            // Theme picked in Options (phone or car): reload the style when it changes.
            sc.launch { Settings.theme.flow.collect { if (MapTheme.current != loadedTheme) loadStyle() } }
        }
    }

    private var loadedTheme: MapTheme? = null
    /** Destination whose route choices the camera is framing. */
    private var framed: dev.austin.gamemaps.nav.Place? = null
    private fun va() = visibleArea?.takeIf { !it.isEmpty }
    private var carOverlay: MapOverlayView? = null
    private var carSpeed: SpeedView? = null
    private var carLanes: LanesView? = null
    private var carTime: TimeLeftView? = null
    private var carHud: FrameLayout? = null

    private fun refreshSpeed() {
        val v = carSpeed ?: return
        val loc = NavState.location.value
        v.update(loc?.takeIf { it.hasSpeed() }?.speed?.toDouble() ?: loc?.let { 0.0 }, NavState.speedLimitKmh.value)
        v.visibility = if (Settings.speedometer.value && loc != null) View.VISIBLE else View.GONE
    }

    /** Fit the HUD layer to the uncovered area so the host's cards never hide it. */
    private fun placeHud() {
        val hud = carHud ?: return
        val va = visibleArea
        val lp = FrameLayout.LayoutParams(-1, -1)
        if (va != null && !va.isEmpty && surfaceW > 0) {
            lp.setMargins(va.left, va.top, (surfaceW - va.right).coerceAtLeast(0), (surfaceH - va.bottom).coerceAtLeast(0))
        }
        hud.layoutParams = lp
    }

    private fun loadStyle() {
        val m = map ?: return
        val ctx = presentation?.context ?: return
        val theme = MapTheme.current
        loadedTheme = theme
        carOverlay?.setTheme(theme)
        carSpeed?.setTheme(theme); carLanes?.setTheme(theme); carTime?.setTheme(theme)
        marker?.setLook(theme, dev.austin.gamemaps.map.Vehicle.current)
        style = null
        MapStyler.load(ctx, m, theme) { s ->
            style = s
            driver?.style = s
            MapStyler.resetCamera(m)
            MapStyler.updateRoute(s, NavState.route.value)
            MapStyler.updateIncidents(s, NavState.incidents.value)
            MapStyler.updateSignals(s, NavState.signals.value)
            MapStyler.updateCameras(s, NavState.cameras.value)
            MapStyler.updateWeather(s, NavState.weather.value)
            MapStyler.updateNearby(s, CarHighlights.places.value, CarHighlights.selected.value)
        }
    }

    override fun onSurfaceDestroyed(container: SurfaceContainer) = teardown()

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        this.visibleArea = Rect(visibleArea)
        placeHud()
    }

    /** Zoom button: wider overview, or back to the usual close-in view. */
    fun toggleZoom() {
        zoomBias = if (zoomBias == CAR_CLOSER) CAR_CLOSER - 1.5 else CAR_CLOSER
        onViewChanged?.invoke()
    }

    /** Back to following the vehicle at normal zoom. */
    fun recenter() {
        following = true
        CarHighlights.selected.value = -1
        zoomBias = CAR_CLOSER
        map?.let { MapStyler.resetCamera(it) }
        onViewChanged?.invoke()
    }

    /**
     * Camera padding so the player arrow is centered in the part of the screen the turn card
     * doesn't cover, and optionally pushed toward the bottom to show more road ahead.
     */
    private fun padding(): DoubleArray {
        var l = 0.0; var t = 0.0; var r = 0.0; var b = 0.0
        val va = visibleArea
        if (Settings.carClearOfCard.value && va != null && !va.isEmpty && surfaceW > 0) {
            l = va.left.toDouble()
            t = va.top.toDouble()
            r = (surfaceW - va.right).toDouble().coerceAtLeast(0.0)
            b = (surfaceH - va.bottom).toDouble().coerceAtLeast(0.0)
        }
        val shift = Settings.carCenter.value
        if (surfaceW > 0 && surfaceH > 0) {
            // Wide dash screens (e.g. GMC/Chevy 2026 with the info panel) leave a big uncovered strip
            // right of the turn card; centering in it pushes the arrow far right. Pull it back toward
            // the middle of the whole screen, but never under the card.
            if (shift == "auto" && surfaceW.toDouble() / surfaceH >= 1.9) {
                l *= 0.35; r *= 0.35
            }
            shift.toIntOrNull()?.takeIf { it != 0 }?.let { pct ->
                val d = surfaceW * pct / 100.0 * 2   // moving the center by x needs 2x padding
                if (d > 0) l += d else r += -d
            }
        }
        if (Settings.carArrowLow.value) t += (surfaceH - t - b).coerceAtLeast(0.0) * 0.35
        return doubleArrayOf(l, t, r, b)
    }

    private fun teardown() {
        driver?.stop(); driver = null; marker = null
        scope?.cancel(); scope = null
        mapView?.apply { onPause(); onStop(); onDestroy() }
        mapView = null; map = null; style = null; loadedTheme = null; carOverlay = null
        carSpeed = null; carLanes = null; carTime = null; carHud = null
        presentation?.dismiss(); presentation = null
        virtualDisplay?.release(); virtualDisplay = null
    }
}

/** The truck screen sits a bit closer than the phone at every speed... */
private const val CAR_CLOSER = 0.3
/** ...and never pulls back past this in the driving view (the phone goes out to 15.6 on the highway). */
private const val CAR_HIGHWAY_ZOOM = 16.5
