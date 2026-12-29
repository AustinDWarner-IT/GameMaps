package dev.austin.gamemaps.map

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** A camera position in plain numbers. */
data class Cam(val lat: Double, val lon: Double, val zoom: Double, val tilt: Double, val bearing: Double)

/**
 * One camera move onto a target that keeps moving (your vehicle), worked out fresh every frame, so
 * it lands exactly on the follow view with no jump at the end however fast you're driving.
 * Plain Kotlin so it's unit-tested.
 */
class Glide(
    private val from: Cam,
    val durationMs: Long,
    /** Zoom levels to rise by on the way (the start-of-trip swoop); 0 = straight there. */
    private val lift: Double = 0.0,
) {
    /** The camera [elapsedMs] into the move, with the follow view currently at [to]. */
    fun at(elapsedMs: Long, to: Cam): Cam {
        val u = (elapsedMs.toDouble() / durationMs).coerceIn(0.0, 1.0)
        val e = u * u * (3 - 2 * u)
        val hump = if (lift > 0) sin(PI * u) else 0.0
        val zoom = from.zoom + (to.zoom - from.zoom) * e - lift * hump
        // Shrink the on-screen distance to the target steadily, so zooming in on the way
        // can't throw the vehicle off the edge of the screen.
        val k = (1 - e) * 2.0.pow(min(0.0, from.zoom - zoom))
        return Cam(
            lat = to.lat + (from.lat - to.lat) * k,
            lon = to.lon + (from.lon - to.lon) * k,
            zoom = zoom,
            tilt = (from.tilt + (to.tilt - from.tilt) * e) * (1 - 0.9 * hump),
            bearing = norm(from.bearing + diff(to.bearing, from.bearing) * e - 45.0 * hump),
        )
    }

    fun done(elapsedMs: Long) = elapsedMs >= durationMs

    private fun diff(a: Double, b: Double): Double = ((a - b + 540.0) % 360.0) - 180.0
    private fun norm(d: Double): Double = ((d % 360.0) + 360.0) % 360.0
}
