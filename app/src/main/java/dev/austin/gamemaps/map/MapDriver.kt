package dev.austin.gamemaps.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import dev.austin.gamemaps.nav.Geo
import dev.austin.gamemaps.nav.Motion
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.RoadCandidate
import dev.austin.gamemaps.nav.RoadSnap
import dev.austin.gamemaps.settings.Settings
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp

/**
 * The player marker, drawn as a plain Android view on top of the map (above the route, POIs,
 * theme texture: nothing can cover it) at the screen spot of the interpolated vehicle position.
 *
 * The old marker was a symbol in the map style, moved once per GPS fix while the camera eased
 * on its own timer, so the two drifted apart and the arrow could end up off-frame or under
 * other layers. Now one per-frame pass places camera and marker from the same pose.
 */
class VehicleMarkerView(ctx: Context) : View(ctx) {
    private var bmp: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val m = Matrix()
    private var x = Float.NaN
    private var y = 0f
    private var rot = 0f
    private var squash = 1f

    init { isClickable = false; isFocusable = false }

    fun setLook(theme: MapTheme, vehicle: Vehicle) {
        bmp = VehicleArt.bitmap(context, vehicle, theme, resources.displayMetrics.density)
        invalidate()
    }

    /** Screen position, rotation (degrees, clockwise from screen-up) and camera tilt. */
    fun place(sx: Float, sy: Float, rotation: Float, tiltDeg: Double) {
        val sq = cos(Math.toRadians(tiltDeg)).toFloat().coerceIn(0.45f, 1f)
        if (sx == x && sy == y && rotation == rot && sq == squash) return
        x = sx; y = sy; rot = rotation; squash = sq
        invalidate()
    }

    fun hide() { if (!x.isNaN()) { x = Float.NaN; invalidate() } }

    override fun onDraw(c: Canvas) {
        val b = bmp ?: return
        if (x.isNaN()) return
        m.reset()
        m.postTranslate(-b.width / 2f, -b.height / 2f)
        m.postRotate(rot)
        // Lying flat on a tilted map: foreshortened along the screen's vertical.
        m.postScale(1f, squash)
        m.postTranslate(x, y)
        c.drawBitmap(b, m, paint)
    }
}

/**
 * Drives one map (phone or car) every display frame from [Motion]'s interpolated pose:
 *  - follow camera: heading-up, tilted and speed-zoomed while driving (closer in town, pulled
 *    back on the highway), all values smoothed so nothing snaps;
 *  - the vehicle marker;
 *  - the route trail, eaten behind the vehicle;
 *  - road geometry near the vehicle for snap-to-road ([RoadSnap.provider]).
 */
class MapDriver(
    private val map: MapLibreMap,
    private val marker: VehicleMarkerView,
    /** Camera padding l, t, r, b in px (where the vehicle sits on screen). */
    private val padding: () -> DoubleArray?,
    /** False while the user looks around (panned) or a preview frames the routes. */
    private val following: () -> Boolean,
    private val zoomBias: () -> Double = { 0.0 },
) {
    var style: Style? = null
        set(v) { field = v; trailP = -1.0 }

    private var zoom = Double.NaN
    private var tilt = 0.0
    private var bearing = Double.NaN
    private var lastFrameNs = 0L
    private var animatingUntilMs = 0L
    private var lastLat = 0.0
    private var lastLon = 0.0
    private var trailP = -1.0
    private var trailRoute: Any? = null
    private var drivingMode = false
    private var nearTurn = false
    private var closeUp = false
    private var closeUpStep: String? = null
    private val density = marker.resources.displayMetrics.density

    /** True when the tilted, close driving camera is in use (callers size their padding by it). */
    val driving: Boolean get() = drivingMode

    private val onFrame: (Motion.Pose) -> Unit = { frame(it) }
    private val roads: (Double, Double, Double) -> List<RoadCandidate> = { lat, lon, r -> queryRoads(lat, lon, r) }
    private val flow: (Double, Double) -> Double? = { lat, lon -> queryTraffic(lat, lon) }

    fun start() {
        drivers[map] = this
        Motion.addFrameListener(onFrame)
        RoadSnap.provider = roads
        RoadSnap.trafficProvider = flow
    }

    fun stop() {
        Motion.removeFrameListener(onFrame)
        if (RoadSnap.provider === roads) RoadSnap.provider = null
        if (RoadSnap.trafficProvider === flow) RoadSnap.trafficProvider = null
        drivers.remove(map)
        marker.hide()
    }

    /** Glide back onto the vehicle (Re-center, end of a route preview), then follow per frame again. */
    fun recenter() {
        val p = Motion.pose ?: run { zoom = Double.NaN; return }
        val target = target(p, smooth = false)
        animatingUntilMs = android.os.SystemClock.uptimeMillis() + 850
        map.animateCamera(CameraUpdateFactory.newCameraPosition(target), 800)
    }

    private fun frame(p: Motion.Pose) {
        val s = style
        val now = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016 else ((now - lastFrameNs) / 1e9).coerceIn(0.0, 0.25)
        lastFrameNs = now

        if (following() && NavState.preview.value == null &&
            android.os.SystemClock.uptimeMillis() > animatingUntilMs
        ) {
            val cam = target(p, smooth = true, dt = dt)
            val cur = map.cameraPosition
            val moved = Geo.distance(lastLat, lastLon, p.lat, p.lon)
            // Parked and settled: skip redundant camera moves (saves battery, keeps labels still).
            if (moved > 0.02 || abs(cam.zoom - cur.zoom) > 0.001 || abs(cam.tilt - cur.tilt) > 0.05 ||
                abs(Geo.angleDiff(cam.bearing, cur.bearing)) > 0.05 || !cur.padding.contentEquals(cam.padding)
            ) {
                map.moveCamera(CameraUpdateFactory.newCameraPosition(cam))
                lastLat = p.lat; lastLon = p.lon
            }
        }

        if (s == null) { marker.hide(); return }
        // Marker at the pose's screen spot, rotated relative to the map.
        val pt = map.projection.toScreenLocation(LatLng(p.lat, p.lon))
        val cp = map.cameraPosition
        marker.place(pt.x, pt.y, (p.heading - cp.bearing).toFloat(), cp.tilt)

        updateTrail(s, p)
    }

    private fun isJunction(text: String?): Boolean {
        val t = text?.lowercase() ?: return false
        if (t.startsWith("arrived") || t.startsWith("continue") || t.startsWith("head ")) return false
        return JUNCTION.containsMatchIn(t)
    }

    /** Where the follow camera wants to be for pose [p]. */
    private fun target(p: Motion.Pose, smooth: Boolean, dt: Double = 0.0): CameraPosition {
        val routing = NavState.route.value != null
        val mph = p.speed * 2.236936
        // Driving view: on a route, or free-driving above ~10 mph (with hysteresis).
        drivingMode = Settings.drivingView.value && (routing || if (drivingMode) mph > 5 else mph > 10)
        val toTurn = NavState.distanceToNext.value
        nearTurn = routing && toTurn != null && if (nearTurn) toTurn < 260.0 else toTurn < 160.0 && mph < 55

        // Speed-based zoom like Google Maps: close in town, pulled back on the highway.
        val base = when {
            !Settings.autoZoom.value -> if (drivingMode) 16.8 else 16.0
            drivingMode -> interp(mph, doubleArrayOf(0.0, 15.0, 30.0, 45.0, 60.0, 75.0), doubleArrayOf(18.0, 17.6, 17.0, 16.5, 16.0, 15.6))
            else -> interp(mph, doubleArrayOf(0.0, 25.0, 50.0, 70.0), doubleArrayOf(17.0, 16.5, 15.8, 15.4))
        }
        // Close-up at turns and exits (like Apple Maps): drop low behind the vehicle and zoom in
        // so the ramp or turn reads at road level. Starts ~10 s out (at least 120 m), holds until
        // the step changes or we're well past the trigger distance.
        val step = NavState.instruction.value
        val reach = (p.speed * 10.0).coerceIn(120.0, 450.0)
        closeUp = drivingMode && routing && Settings.junctionView.value && toTurn != null && isJunction(step) &&
            if (closeUp && step == closeUpStep) toTurn < reach * 1.3 else toTurn < reach
        closeUpStep = if (closeUp) step else null

        val zTarget = base + zoomBias() + when {
            closeUp -> 1.3
            nearTurn -> 0.4
            else -> 0.0
        }
        val tTarget = when {
            closeUp -> 60.0 // MapLibre's tilt limit on Android
            drivingMode -> 55.0
            else -> 0.0
        }
        val bTarget = if (Settings.northUp.value) 0.0 else p.heading

        if (!smooth || zoom.isNaN()) {
            zoom = zTarget; tilt = tTarget; bearing = bTarget
        } else {
            zoom += (zTarget - zoom) * (1 - exp(-dt / 1.2))
            tilt += (tTarget - tilt) * (1 - exp(-dt / 0.6))
            bearing = Geo.norm(bearing + Geo.angleDiff(bTarget, bearing) * (1 - exp(-dt / 0.2)))
        }
        val b = CameraPosition.Builder()
            .target(LatLng(p.lat, p.lon)).zoom(zoom).tilt(tilt).bearing(bearing)
        padding()?.let { b.padding(it) }
        return b.build()
    }

    private fun interp(x: Double, xs: DoubleArray, ys: DoubleArray): Double {
        if (x <= xs[0]) return ys[0]
        for (i in 1 until xs.size) if (x <= xs[i]) {
            val f = (x - xs[i - 1]) / (xs[i] - xs[i - 1])
            return ys[i - 1] + f * (ys[i] - ys[i - 1])
        }
        return ys.last()
    }

    /** Eat the route behind the vehicle: only the part still ahead is drawn. */
    private fun updateTrail(s: Style, p: Motion.Pose) {
        val r = NavState.route.value
        val previewing = NavState.preview.value != null
        val frac = if (r == null || previewing) 0.0 else MapStyler.routeFraction(r, p)
        if (trailRoute !== r || abs(frac - trailP) > 2e-6) {
            trailRoute = r; trailP = frac
            MapStyler.setRouteProgress(s, frac)
        }
    }

    // --- snap-to-road inputs from the tiles this map is drawing ---

    private fun queryRoads(lat: Double, lon: Double, radiusM: Double): List<RoadCandidate> {
        val rect = rectAround(lat, lon, radiusM) ?: return emptyList()
        val feats = map.queryRenderedFeatures(rect, *MapStyler.ROAD_LAYERS)
        val out = ArrayList<RoadCandidate>(feats.size)
        for (f in feats) {
            val lines: List<List<Point>> = when (val g = f.geometry()) {
                is LineString -> listOf(g.coordinates())
                is MultiLineString -> g.coordinates()
                else -> continue
            }
            fun num(k: String) = if (f.hasNonNullValueForProperty(k)) runCatching { f.getNumberProperty(k).toInt() }.getOrNull() else null
            fun str(k: String) = if (f.hasNonNullValueForProperty(k)) runCatching { f.getStringProperty(k) }.getOrNull() else null
            val cls = str("class") ?: continue
            val bridge = str("brunnel") == "bridge"
            for (line in lines) {
                if (line.size < 2) continue
                out += RoadCandidate(
                    line = line, cls = cls,
                    ramp = num("ramp") == 1,
                    toll = num("toll") == 1,
                    oneway = num("oneway") ?: 0,
                    bridgeLayer = if (bridge) (num("layer") ?: 1) else 0,
                    name = str("name"),
                )
            }
        }
        return out
    }

    /** Relative speed of the slowest freeway flow near you (1.0 = free flow; null = no traffic layer). */
    private fun queryTraffic(lat: Double, lon: Double): Double? {
        if (!Settings.traffic.value || style?.getLayer(MapStyler.TRAFFIC_LAYER) == null) return null
        val rect = rectAround(lat, lon, 80.0) ?: return null
        val feats = map.queryRenderedFeatures(rect, MapStyler.TRAFFIC_LAYER)
        // The traffic layer only draws slow roads; nothing drawn here = flowing freely.
        return feats.mapNotNull { f ->
            if (!f.hasNonNullValueForProperty("relative_speed")) null
            else runCatching { f.getNumberProperty("relative_speed").toDouble() }.getOrNull()
        }.minOrNull() ?: 1.0
    }

    private fun rectAround(lat: Double, lon: Double, radiusM: Double): RectF? {
        val pt = map.projection.toScreenLocation(LatLng(lat, lon))
        val w = marker.width.takeIf { it > 0 } ?: return null
        val h = marker.height.takeIf { it > 0 } ?: return null
        if (pt.x < 0 || pt.y < 0 || pt.x > w || pt.y > h) return null
        val mpp = map.projection.getMetersPerPixelAtLatitude(lat).takeIf { it > 0 } ?: return null
        val rPx = (radiusM / mpp * density).toFloat().coerceIn(24f, 320f)
        return RectF(pt.x - rPx, pt.y - rPx, pt.x + rPx, pt.y + rPx)
    }

    companion object {
        private val drivers = WeakHashMap<MapLibreMap, MapDriver>()
        fun of(map: MapLibreMap): MapDriver? = drivers[map]
        private val JUNCTION = Regex("\\b(turn|exit|ramp|keep|merge|fork|u-turn|make a u|roundabout|take)\\b")
    }
}
