package dev.austin.gamemaps.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.Point

class CamerasTest {
    private val m = 1 / 110_540.0 // one meter of latitude
    private fun at(northM: Double, eastM: Double = 0.0) = Point.fromLngLat(-118.0 + eastM / 92_286.0, 34.0 + northM * m)
    private fun cam(id: Long, northM: Double, eastM: Double = 12.0) = PlateCamera(id, at(northM, eastM))

    /** Straight north, 3 km. */
    private val route = (0..30).map { at(it * 100.0) }
    private val cum = Cameras.cumulative(route)
    private val cams = listOf(cam(1, 500.0), cam(2, 520.0), cam(3, 1500.0), cam(4, 2500.0), cam(5, 1500.0, 80.0))

    private fun place(t: CameraTrip, key: Any, line: List<Point>, known: List<PlateCamera>, atM: Double) = t.place(
        key, Cameras.along(known, line, Cameras.cumulative(line)), Cameras.along(known, t.trail, Cameras.cumulative(t.trail)), atM,
    )

    @Test fun countsCamerasBesideTheRoadOnly() {
        assertEquals(listOf(1L, 2L, 3L, 4L), Cameras.along(cams, route, cum).map { it.id }) // 5 is on another street
        assertEquals(500.0, Cameras.along(cams, route, cum).first().atM, 2.0)
    }

    @Test fun passedPlusAheadStaysTheTotal() {
        val t = CameraTrip()
        t.move(cams, route[0], "a", 0.0, true)
        place(t, "a", route, cams, 0.0)
        for (d in 25..1600 step 25) {
            t.move(cams, at(d.toDouble()), "a", d.toDouble(), true)
            assertEquals(4, t.passedCount + t.ahead.size)
        }
        assertEquals(3, t.passedCount)
        assertEquals(listOf(4L), t.ahead.map { it.id })
    }

    @Test fun newRouteNeitherResetsNorDoubleCounts() {
        val t = CameraTrip()
        t.move(cams, route[0], "a", 0.0, true)
        place(t, "a", route, cams, 0.0)
        for (d in 25..510 step 25) t.move(cams, at(d.toDouble()), "a", d.toDouble(), true)
        assertEquals(2, t.passedCount)
        // Refresh: a new route starting right here, with cameras 1 and 2 at its first meters.
        val fresh = route.drop(5)
        place(t, "b", fresh, cams, 0.0)
        assertEquals(2, t.passedCount)
        assertEquals(listOf(3L, 4L), t.ahead.map { it.id })
        // Turned off and on again keeps it too.
        t.unplace(); place(t, "b", fresh, cams, 0.0)
        assertEquals(2, t.passedCount)
    }

    @Test fun camerasThatLoadLateStillCount() {
        val t = CameraTrip()
        for (d in 0..1000 step 25) t.move(emptyList(), at(d.toDouble()), "a", d.toDouble(), true)
        assertEquals(0, t.passedCount)
        place(t, "a", route, cams, 1000.0)
        assertEquals(2, t.passedCount)
        assertEquals(2, t.ahead.size)
    }

    @Test fun detoursCountAndGpsJumpsDoNot() {
        val t = CameraTrip()
        val side = listOf(cam(9, 100.0, 510.0))
        t.move(side, at(100.0, 480.0), "a", 0.0, false)
        t.move(side, at(100.0, 520.0), "a", 0.0, false)
        assertEquals(1, t.passedCount)

        val j = CameraTrip()
        j.move(cams, route[0], "a", 0.0, true)
        place(j, "a", route, cams, 0.0)
        j.move(cams, at(5.0), "a", 2000.0, true) // barely moved, but matched far down the route
        assertEquals(0, j.passedCount)
    }

    @Test fun gapInATunnelStillCounts() {
        val t = CameraTrip()
        t.move(cams, route[0], "a", 0.0, true)
        place(t, "a", route, cams, 0.0)
        t.move(cams, at(1000.0), "a", 1000.0, true)
        assertEquals(2, t.passedCount)
    }

    @Test fun queryAndParse() {
        val q = Cameras.query(Cameras.tiles(route, cum))
        assertTrue(q, "\"ALPR\"](34.0,-118.0,34.1,-117.9);" in q)
        val got = Cameras.parse("""{"elements":[{"type":"node","id":7,"lat":34.001,"lon":-118.0}]}""")
        assertEquals(listOf(PlateCamera(7, Point.fromLngLat(-118.0, 34.001))), got)
    }

    @Test fun wording() {
        assertEquals("1 plate camera", Cameras.label(1))
        assertEquals("2 of 6", Cameras.progress(CameraCount(2, 4, true)))
        assertEquals("None mapped", Cameras.progress(CameraCount(0, 0, true)))
        assertEquals("2 so far", Cameras.progress(CameraCount(2, 0, false)))
        assertEquals("Checking…", Cameras.progress(null))
    }
}
