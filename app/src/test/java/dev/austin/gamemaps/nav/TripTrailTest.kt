package dev.austin.gamemaps.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripTrailTest {
    private fun summary(m: Double) = TripSummary("Target", 600_000, m, 35.0)
    /** Drives north at 10 fixes a second, fastest in the middle. */
    private fun drive(trail: TripTrail, seconds: Int) {
        var lat = 32.0
        for (i in 0 until seconds * 10) {
            val v = 10 + 25 * kotlin.math.sin(Math.PI * i / (seconds * 10))
            lat += v * 0.1 / 110_540
            trail.add(lat, -96.8, v)
        }
    }

    @Test fun recordsTheDriveAndItsTopSpeed() {
        val t = TripTrail(); drive(t, 300)
        val r = t.finish(summary(7000.0), 123)!!
        assertEquals(35.0, r.top!!.speedMs, 0.01)
        assertEquals(0.5, r.topAtM!! / r.lengthM, 0.03)
        assertTrue("${r.points.size}", r.points.size in 200..600)
    }

    @Test fun longDrivesThinThemselvesOut() {
        val t = TripTrail(maxPoints = 200); drive(t, 3600)
        assertTrue("${t.size}", t.size in 90..200)
        val r = t.finish(summary(90_000.0), 1)!!
        // Still covers the whole way (within one spacing of the end).
        assertEquals(94_000.0, r.lengthM, 3_000.0)
        assertEquals(35.0, r.top!!.speedMs, 0.01)
    }

    @Test fun aHopAcrossTheParkingLotIsNotADrive() {
        val t = TripTrail(); drive(t, 10)
        assertNull(t.finish(summary(100.0), 1))
        assertNull(TripTrail().finish(summary(0.0), 1))
    }

    @Test fun survivesSavingAndLoading() {
        val t = TripTrail(); drive(t, 120)
        val r = t.finish(summary(3000.0), 987)!!
        val b = Replay.fromJson(r.toJson())
        assertEquals(987, b.endedAt); assertEquals("Target", b.destination)
        assertEquals(r.points.size, b.points.size)
        assertEquals(r.points[7].lat, b.points[7].lat, 1e-5)
        assertEquals(r.lengthM, b.lengthM, 30.0)
        assertEquals(35.0, b.top!!.speedMs, 0.1)
    }
}
