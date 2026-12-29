package dev.austin.gamemaps.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow

class GlideTest {
    private val overview = Cam(32.90, -96.90, 9.0, 0.0, 0.0)
    private val car = Cam(32.78, -96.80, 17.3, 55.0, 300.0)

    /** Distance from the camera's center to the car, in screen widths-ish units. */
    private fun offScreen(c: Cam, to: Cam) = hypot(c.lat - to.lat, c.lon - to.lon) * 2.0.pow(c.zoom)

    @Test fun startsWhereTheCameraIsAndEndsOnTheCar() {
        for (lift in listOf(0.0, 2.4)) {
            val g = Glide(overview, 1600, lift)
            val a = g.at(0, car); val b = g.at(1600, car)
            assertEquals(overview.lat, a.lat, 1e-9); assertEquals(overview.zoom, a.zoom, 1e-9)
            assertEquals(car.lat, b.lat, 1e-9); assertEquals(car.lon, b.lon, 1e-9)
            assertEquals(car.zoom, b.zoom, 1e-9); assertEquals(car.tilt, b.tilt, 1e-9); assertEquals(car.bearing, b.bearing, 1e-9)
        }
    }

    @Test fun carNeverSwingsOffScreenWhileZoomingIn() {
        val g = Glide(overview, 1600)
        var last = Double.MAX_VALUE
        for (t in 0..1600L step 16) {
            val d = offScreen(g.at(t, car), car)
            assertTrue("at $t", d <= last + 1e-6); last = d
        }
    }

    @Test fun noJumpAtTheEndWhileDrivingFast() {
        // 30 m/s north: the last glide frame sits within a frame's travel of the car.
        val g = Glide(car, 2700, 2.4)
        fun at(t: Long) = car.copy(lat = car.lat + 30.0 * t / 1000 / 110_540)
        val c = g.at(2690, at(2690))
        assertTrue(abs(c.lat - at(2700).lat) * 110_540 < 1.0)
        assertTrue(abs(c.zoom - car.zoom) < 0.05)
    }

    @Test fun turnsTheShortWayRound() {
        val g = Glide(car.copy(bearing = 350.0), 1000)
        val mid = g.at(500, car.copy(bearing = 10.0)).bearing
        assertTrue("$mid", mid > 355 || mid < 5)
    }

    @Test fun swoopRisesInTheMiddle() {
        val g = Glide(car, 2700, 2.4)
        val mid = g.at(1350, car)
        assertEquals(car.zoom - 2.4, mid.zoom, 0.01)
        assertTrue(mid.tilt < 10)
    }
}
