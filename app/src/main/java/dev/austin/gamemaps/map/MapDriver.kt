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
 *  - eye-level view coming up on a turn ([TurnView]), the start-of-trip swoop and the arrival circle;
 *  - the route line, starting right under the vehicle;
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
    /** Driving view never pulls back past this on the highway (before [zoomBias]). 0 = no limit. */
    private val highwayZoom: Double = 0.0,
) {
    var style: Style? = null
        set(v) { field = v; trailRoute = null; eye = -1.0 }

    private var zoom = Double.NaN
    private var tilt = 0.0
    private var bearing = Double.NaN
    private var lastFrameNs = 0L
    /** Something else is moving the camera (arrival circle, trip replay) until then. */
    private var heldUntilMs = 0L
    private var glide: Glide? = null
    private var glideStartMs = 0L
    private var glidePadding: DoubleArray? = null
    /** Was following you on the last frame; false until the first one. */
    private var wasActive = false
    private var everFollowed = false
    /** Eye-level turn view: where it began (latched), last distance seen, current amount 0..1. */
    private var turnStart = Double.NaN
    private var lastToTurn = Double.NaN
    private var eye = -1.0
    private var lastLat = 0.0
    private var lastLon = 0.0
    private var trailRoute: Any? = null
    private var trailLat = 0.0
    private var trailLon = 0.0
    private var trailMs = 0L
    private var drivingMode = false
    private var nearTurn = false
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
        if (glide == null && everFollowed) startGlide()
    }

    private fun startGlide(ms: Long = 0, lift: Double = 0.0) {
        val c = map.cameraPosition
        val at = c.target ?: return
        glidePadding = c.padding?.copyOf()
        // Coming down from far out (route choices) takes longer than a nudge back.
        val far = zoom.isNaN() || c.zoom < zoom - 2.0
        glide = Glide(Cam(at.latitude, at.longitude, c.zoom, c.tilt, c.bearing), if (ms > 0) ms else if (far) 1600 else 900, lift)
        glideStartMs = android.os.SystemClock.uptimeMillis()
    }

    /**
     * Start of a trip: rise up over your spot (flat, turned a little off your heading), then swoop
     * down behind the vehicle. Coming from the route choices it's one long swoop down.
     */
    fun playIntro() {
        heldUntilMs = 0L
        if (!everFollowed) return
        val rise = zoom.isNaN() || map.cameraPosition.zoom > zoom - 2.0
        startGlide(if (rise) 2700 else 2200, if (rise) 2.4 else 0.0)
    }

    /** Leave the camera alone for [ms] (0 = take it back now, gliding onto the vehicle). */
    fun hold(ms: Long) {
        heldUntilMs = if (ms > 0) android.os.SystemClock.uptimeMillis() + ms else 0L
        glide = null
    }

    /**
     * You've arrived: glide in over the destination with the 3D buildings up, then slowly circle it.
     * Following resumes by itself afterwards (or at once when a new trip starts).
     */
    fun playArrival(p: Point) {
        hold(ARRIVAL_MS)
        style?.takeIf { it.isFullyLoaded }?.let { MapStyler.setBuildings3d(it, 1.0); eye = 1.0 }
        val now = map.cameraPosition
        val over = CameraPosition.Builder()
            .target(LatLng(p.latitude(), p.longitude()))
            .zoom(kotlin.math.max(now.zoom, 17.0)).tilt(55.0).bearing(now.bearing)
        now.padding?.let { over.padding(it) }
        val first = over.build()
        val until = heldUntilMs
        map.easeCamera(CameraUpdateFactory.newCameraPosition(first), 1300, true, object : MapLibreMap.CancelableCallback {
            override fun onFinish() {
                if (heldUntilMs != until) return
                val around = CameraPosition.Builder(first).bearing(first.bearing + 70.0).build()
                map.easeCamera(CameraUpdateFactory.newCameraPosition(around), (ARRIVAL_MS - 1300).toInt(), false)
            }
            override fun onCancel() {}
        })
    }

    private fun frame(p: Motion.Pose) {
        val s = style
        val now = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016 else ((now - lastFrameNs) / 1e9).coerceIn(0.0, 0.25)
        lastFrameNs = now

        val ms = android.os.SystemClock.uptimeMillis()
        val active = following() && NavState.preview.value == null && ms >= heldUntilMs
        if (active) {
            // Back from looking around, the route choices or an arrival: glide, don't snap.
            if (!wasActive && everFollowed && glide == null) startGlide()
            everFollowed = true
            var cam = target(p, smooth = true, dt = dt)
            glide?.let { g ->
                val t = ms - glideStartMs
                if (g.done(t)) glide = null else cam = blend(g, t, cam)
            }
            val cur = map.cameraPosition
            val moved = Geo.distance(lastLat, lastLon, p.lat, p.lon)
            // Parked and settled: skip redundant camera moves (saves battery, keeps labels still).
            if (glide != null || moved > 0.02 || abs(cam.zoom - cur.zoom) > 0.001 || abs(cam.tilt - cur.tilt) > 0.05 ||
                abs(Geo.angleDiff(cam.bearing, cur.bearing)) > 0.05 || !cur.padding.contentEquals(cam.padding)
            ) {
                map.moveCamera(CameraUpdateFactory.newCameraPosition(cam))
                lastLat = p.lat; lastLon = p.lon
            }
        } else if (ms >= heldUntilMs) glide = null
        wasActive = active

        if (s == null) { marker.hide(); return }
        // Marker at the pose's screen spot, rotated relative to the map.
        val pt = map.projection.toScreenLocation(LatLng(p.lat, p.lon))
        val cp = map.cameraPosition
        marker.place(pt.x, pt.y, (p.heading - cp.bearing).toFloat(), cp.tilt)

        updateTrail(s, p)
    }

    private fun blend(g: Glide, t: Long, to: CameraPosition): CameraPosition {
        val at = to.target ?: return to
        val c = g.at(t, Cam(at.latitude, at.longitude, to.zoom, to.tilt, to.bearing))
        val b = CameraPosition.Builder().target(LatLng(c.lat, c.lon)).zoom(c.zoom).tilt(c.tilt).bearing(c.bearing)
        val end = to.padding ?: return b.build()
        val start = glidePadding?.takeIf { it.size == end.size } ?: end
        val e = (t.toDouble() / g.durationMs).coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }
        return b.padding(DoubleArray(end.size) { start[it] + (end[it] - start[it]) * e }).build()
    }

    /** How far into the eye-level turn view we are; also raises the 3D buildings with it. */
    private fun turnAmount(speed: Double): Double {
        val toTurn = NavState.distanceToNext.value
        val instruction = NavState.instruction.value
        // A jump in distance means a new step (turn done) or a reroute: start over.
        if (toTurn == null || (!lastToTurn.isNaN() && toTurn > lastToTurn + 60.0)) turnStart = Double.NaN
        lastToTurn = toTurn ?: Double.NaN
        val on = drivingMode && NavState.route.value != null && Settings.turnView.value
        if (on && turnStart.isNaN() && toTurn != null && TurnView.isTurn(instruction) &&
            toTurn < TurnView.startM(speed)
        ) turnStart = TurnView.startM(speed)
        val now = if (on) TurnView.amount(toTurn, turnStart, instruction) else 0.0
        val up = if (Settings.buildings3d.value) 1.0 else now // kept up all the time, or just for turns
        if (up != eye) style?.takeIf { it.isFullyLoaded }?.let { MapStyler.setBuildings3d(it, up); eye = up }
        return now
    }

    /** Where the follow camera wants to be for pose [p]. */
    private fun target(p: Motion.Pose, smooth: Boolean, dt: Double = 0.0): CameraPosition {
        val routing = NavState.route.value != null
        val mph = p.speed * 2.236936
        // Driving view: on a route, or free-driving above ~10 mph (with hysteresis).
        drivingMode = Settings.drivingView.value && (routing || if (drivingMode) mph > 5 else mph > 10)
        val toTurn = NavState.distanceToNext.value
        val turn = turnAmount(p.speed)
        // Without the eye-level view: a smaller nudge in for the last stretch before a turn.
        nearTurn = routing && !Settings.turnView.value && toTurn != null && if (nearTurn) toTurn < 260.0 else toTurn < 160.0 && mph < 55

        // Speed-based zoom like Google Maps: close in town, pulled back on the highway.
        val base = when {
            !Settings.autoZoom.value -> if (drivingMode) 16.8 else 16.0
            drivingMode -> interp(mph, doubleArrayOf(0.0, 15.0, 30.0, 45.0, 60.0, 75.0), doubleArrayOf(18.0, 17.6, 17.0, 16.5, 16.0, 15.6))
            else -> interp(mph, doubleArrayOf(0.0, 25.0, 50.0, 70.0), doubleArrayOf(17.0, 16.5, 15.8, 15.4))
        }
        val floor = if (drivingMode) highwayZoom else highwayZoom - 0.6
        val zTarget = base.coerceAtLeast(floor) + zoomBias() + (if (nearTurn) 0.4 else 0.0) + TurnView.EXTRA_ZOOM * turn
        val tTarget = if (drivingMode) 55.0 + TurnView.EXTRA_TILT * turn else 0.0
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

    /** Keep the route line starting right under the vehicle: the part behind you is gone. */
    private fun updateTrail(s: Style, p: Motion.Pose) {
        val r = NavState.route.value
        if (r == null || NavState.preview.value != null || !s.isFullyLoaded) { trailRoute = null; return }
        val now = android.os.SystemClock.uptimeMillis()
        // Up to ~12 times a second: between two updates you move less than the marker's own length.
        if (trailRoute === r && (now - trailMs < 80 || Geo.distance(trailLat, trailLon, p.lat, p.lon) < 0.3)) return
        trailRoute = r; trailMs = now; trailLat = p.lat; trailLon = p.lon
        MapStyler.drawDriven(s, r, p.lat, p.lon)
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
        private const val ARRIVAL_MS = 8_000L
        private val drivers = WeakHashMap<MapLibreMap, MapDriver>()
        fun of(map: MapLibreMap): MapDriver? = drivers[map]
    }
}
