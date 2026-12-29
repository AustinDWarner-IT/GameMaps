package dev.austin.gamemaps.nav

import android.location.Location
import android.os.SystemClock
import android.view.Choreographer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/**
 * Smooth vehicle motion between GPS fixes, evaluated every display frame (~60 fps).
 *
 * GPS chips deliver 1-10 fixes a second, each a little off. Drawing them directly makes the
 * marker and camera hop. Here each frame:
 *  - the position is dead-reckoned forward from the last (snapped) fix using its speed and
 *    heading, following the route line's curves while on the route;
 *  - a new fix doesn't teleport the marker: the gap between where it was drawn and the new
 *    prediction is eased out over ~300 ms;
 *  - the heading is low-pass filtered (time constant ~0.35 s) and held while stopped;
 *  - under stacked interchanges (GPS lost or wild) the last motion is held for up to 45 s.
 */
object Motion {
    class Pose(
        val lat: Double,
        val lon: Double,
        /** Smoothed heading, degrees. */
        val heading: Double,
        /** m/s */
        val speed: Double,
        /** Route segment and fraction the pose sits on (-1 when not on the route). */
        val routeIndex: Int,
        val routeT: Double,
        /** True while coasting without a usable GPS fix. */
        val deadReckoning: Boolean,
    )

    private const val EASE_MS = 300.0
    private const val HEADING_TAU_S = 0.35
    private const val NORMAL_HOLD_S = 3.0
    private const val DECK_HOLD_S = 45.0

    private var has = false
    private var fixLat = 0.0
    private var fixLon = 0.0
    private var fixNs = 0L
    private var fixSpeed = 0.0
    private var fixHeading = 0.0
    private var fixRoute: Route? = null
    private var fixRouteIndex = -1
    private var fixRouteT = 0.0
    private var holdS = NORMAL_HOLD_S
    private var yawRate = 0.0
    private var prevHeading = Double.NaN
    private var lastFixNs = 0L

    // Correction being eased out: drawn position minus predicted position at the moment of the fix.
    private var corrLat = 0.0
    private var corrLon = 0.0
    private var corrNs = 0L

    private var shownHeading = Double.NaN
    private var lastFrameNs = 0L

    /** Pose for the current frame (null before the first fix). */
    var pose: Pose? = null
        private set

    private val listeners = LinkedHashSet<(Pose) -> Unit>()
    private var ticking = false
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (listeners.isEmpty()) { ticking = false; return }
            val p = evaluate(SystemClock.elapsedRealtimeNanos())
            if (p != null) for (l in listeners.toList()) l(p)
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** Get called every frame with the interpolated pose. Main thread. */
    fun addFrameListener(l: (Pose) -> Unit) {
        listeners += l
        if (!ticking) { ticking = true; Choreographer.getInstance().postFrameCallback(frame) }
    }

    fun removeFrameListener(l: (Pose) -> Unit) { listeners -= l }

    /**
     * A new fix (already snapped). [heading] is the travel direction to use (road bearing when
     * snapped). [holdLonger] when GPS is unreliable here (stacked interchange) so a dropout is coasted through.
     */
    fun onFix(loc: Location, snap: Snap, heading: Double, route: Route?, holdLonger: Boolean) {
        val now = SystemClock.elapsedRealtimeNanos()
        val speed = if (loc.hasSpeed()) loc.speed.toDouble() else 0.0
        val drawn = if (has) evaluate(now) else null
        holdS = if (holdLonger) DECK_HOLD_S else NORMAL_HOLD_S

        // Parked or crawling: GPS wanders a few meters. Don't chase it.
        if (drawn != null && speed < 0.7 &&
            Geo.distance(drawn.lat, drawn.lon, snap.lat, snap.lon) < loc.accuracy.coerceIn(4f, 15f)
        ) {
            fixLat = drawn.lat; fixLon = drawn.lon; fixNs = now; fixSpeed = 0.0
            corrLat = 0.0; corrLon = 0.0
            fixRouteIndex = drawn.routeIndex; fixRouteT = drawn.routeT; fixRoute = route
            return
        }

        fixLat = snap.lat; fixLon = snap.lon; fixNs = now; fixSpeed = speed
        if (speed > 1.0) fixHeading = heading
        fixRoute = route
        // Turning rate from the last two fixes, so between fixes the vehicle follows the curve of a
        // turn or turnaround instead of shooting straight ahead and snapping back.
        // Measured over at least 0.4 s so 10 Hz heading noise doesn't read as turning.
        val dtFix = if (lastFixNs == 0L) 0.0 else (now - lastFixNs) / 1e9
        val newHeading = if (speed > 1.0) heading else fixHeading
        if (speed <= 2.0 || dtFix > 2.5 || prevHeading.isNaN()) {
            yawRate = 0.0; prevHeading = newHeading; lastFixNs = now
        } else if (dtFix >= 0.4) {
            val r = Geo.angleDiff(newHeading, prevHeading) / dtFix
            yawRate = if (kotlin.math.abs(r) < 3.0) 0.0 else (yawRate * 0.3 + r * 0.7).coerceIn(-45.0, 45.0)
            prevHeading = newHeading; lastFixNs = now
        }

        fixRouteIndex = if (route != null && snap.onRoute && snap.routeIndex >= 0) snap.routeIndex else -1
        fixRouteT = snap.routeT

        if (drawn == null || Geo.distance(drawn.lat, drawn.lon, snap.lat, snap.lon) > 80.0) {
            corrLat = 0.0; corrLon = 0.0 // first fix or a real jump: go straight there
            if (drawn == null) shownHeading = fixHeading
        } else {
            corrLat = drawn.lat - snap.lat; corrLon = drawn.lon - snap.lon
        }
        corrNs = now
        has = true
    }

    /** Forget everything (e.g. location permission lost). */
    fun reset() { has = false; pose = null; shownHeading = Double.NaN }

    private fun evaluate(now: Long): Pose? {
        if (!has) return null
        val dt = ((now - fixNs) / 1e9).coerceAtLeast(0.0)
        val coast = min(dt, holdS)
        val dist = fixSpeed * coast

        var lat: Double; var lon: Double
        var along = fixHeading
        var ri = -1; var rt = 0.0
        val r = fixRoute
        val onRouteNow = r != null && r === NavState.route.value && fixRouteIndex >= 0
        val adv = if (onRouteNow) Geo.advance(r!!.points, fixRouteIndex, fixRouteT, dist) else null
        if (adv != null) {
            lat = adv[0]; lon = adv[1]; along = adv[2]; ri = adv[3].toInt(); rt = adv[4]
        } else if (yawRate != 0.0 && coast > 0) {
            // Arc: integrate heading = h0 + rate*t in small steps (only the first 1.5 s; then straight).
            val turnS = min(coast, 1.5)
            val steps = 6
            var la = fixLat; var lo = fixLon
            for (k in 0 until steps) {
                val tMid = (k + 0.5) * turnS / steps
                val o = Geo.offset(la, lo, fixHeading + yawRate * tMid, fixSpeed * turnS / steps)
                la = o[0]; lo = o[1]
            }
            along = Geo.norm(fixHeading + yawRate * turnS)
            if (coast > turnS) { val o = Geo.offset(la, lo, along, fixSpeed * (coast - turnS)); la = o[0]; lo = o[1] }
            lat = la; lon = lo
        } else {
            val o = Geo.offset(fixLat, fixLon, fixHeading, dist)
            lat = o[0]; lon = o[1]
        }

        // Ease the leftover correction to zero (smoothstep over EASE_MS).
        val e = ((now - corrNs) / 1e6 / EASE_MS).coerceIn(0.0, 1.0)
        val k = 1 - e * e * (3 - 2 * e)
        lat += corrLat * k; lon += corrLon * k

        // Low-pass the heading toward the road / course direction; hold it while stopped.
        val target = if ((adv != null || yawRate != 0.0) && fixSpeed > 1.0) along else fixHeading
        val frameDt = if (lastFrameNs == 0L) 0.016 else ((now - lastFrameNs) / 1e9).coerceIn(0.0, 0.1)
        lastFrameNs = now
        shownHeading = when {
            shownHeading.isNaN() -> target
            fixSpeed < 1.0 -> shownHeading
            else -> {
                val a = 1 - exp(-frameDt / HEADING_TAU_S)
                Geo.norm(shownHeading + Geo.angleDiff(target, shownHeading) * a)
            }
        }
        val p = Pose(lat, lon, shownHeading, fixSpeed, ri, rt, dt > 1.5)
        pose = p
        return p
    }

    /** True when the heading is still settling after a turn (for camera damping). */
    fun turning(): Boolean = abs(Geo.angleDiff(fixHeading, shownHeading.takeUnless { it.isNaN() } ?: fixHeading)) > 10
}
