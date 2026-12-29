package dev.austin.gamemaps.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.Point

class SignalsTest {
    // Heading north from (34.000, -118.000), one point every ~110 m, ~2.2 km long.
    private val route = (0..20).map { Point.fromLngLat(-118.0, 34.0 + it * 0.001) }
    private val cum = DoubleArray(route.size) { it * 110.54 }

    private val north = RoadAt(0.0, 500.0, 500.0)
    private val east = RoadAt(90.0, 500.0, 500.0)
    private var nextId = 1L

    private fun light(lat: Double, vararg roads: RoadAt, lon: Double = -118.0) =
        RoadSignal(nextId++, SignalKind.LIGHT, Point.fromLngLat(lon, lat), null, false, roads.toList())

    private fun stop(lat: Double, road: RoadAt, direction: String?, allWay: Boolean = false, lon: Double = -118.0) =
        RoadSignal(nextId++, SignalKind.STOP, Point.fromLngLat(lon, lat), direction, allWay, listOf(road))

    private fun along(vararg s: RoadSignal) = Signals.along(s.toList(), route, cum)

    @Test fun oneIntersectionWithSeveralLightsIsOneIcon() {
        val got = along(light(34.00490, north), light(34.00500, north, east), light(34.00510, north), light(34.0100, north))
        assertEquals(2, got.size)
        assertEquals(5 * 110.54, got[0].atM, 1.0)
    }

    @Test fun lightOnARoadPassingUnderneathIsSkipped() {
        assertTrue(along(light(34.005, east)).isEmpty())
    }

    @Test fun stopSignsOnlyCountInYourDirection() {
        assertEquals(1, along(stop(34.005, north, "forward")).size)
        assertTrue(along(stop(34.005, north, "backward")).isEmpty()) // oncoming traffic
        assertTrue(along(stop(34.005, east, "forward")).isEmpty()) // cross street
        val drawnSouth = RoadAt(180.0, 500.0, 500.0)
        assertEquals(1, along(stop(34.005, drawnSouth, "backward")).size)
    }

    @Test fun stopSignWithNoDirectionUsesTheNearestJunction() {
        assertEquals(1, along(stop(34.005, RoadAt(0.0, 300.0, 8.0), null)).size) // road ends just past it
        assertTrue(along(stop(34.005, RoadAt(0.0, 8.0, 300.0), null)).isEmpty()) // guards the end behind you
        assertTrue(along(stop(34.005, north, null)).isEmpty()) // can't tell
        assertEquals(1, along(stop(34.005, north, null, allWay = true)).size)
    }

    @Test fun mentionsTheLightOnlyWhenItIsTheNextOne() {
        val a = RouteSignal(SignalKind.LIGHT, route[4], 400.0)
        val b = RouteSignal(SignalKind.LIGHT, route[7], 700.0)
        assertEquals(SignalKind.LIGHT, Signals.atTurn(listOf(a, b), hereM = 100.0, turnM = 410.0))
        assertNull(Signals.atTurn(listOf(a, b), hereM = 250.0, turnM = 710.0)) // another light first
        assertEquals(SignalKind.LIGHT, Signals.atTurn(listOf(b), hereM = 450.0, turnM = 710.0))
        assertNull(Signals.atTurn(listOf(a), hereM = 100.0, turnM = 550.0)) // no light at the turn
        assertNull(Signals.atTurn(listOf(b), hereM = 0.0, turnM = 710.0)) // too far to say yet
    }

    @Test fun onlyTurnsGetTheLight() {
        assertEquals("At the light, turn left onto Main St", Signals.phrase("Turn left onto Main St", SignalKind.LIGHT))
        assertEquals("At the stop sign, bear right", Signals.phrase("Bear right", SignalKind.STOP))
        assertEquals("Turn left", Signals.phrase("Turn left", null))
        assertEquals("Take the exit onto I-10", Signals.phrase("Take the exit onto I-10", SignalKind.LIGHT))
        assertEquals("You have arrived", Signals.phrase("You have arrived", SignalKind.LIGHT))
    }

    @Test fun parsesOverpassNodesAndTheirRoads() {
        val got = Signals.parse("""{"elements":[
            {"type":"node","id":7,"lat":34.001,"lon":-118.0,"tags":{"highway":"stop","direction":"forward","stop":"all"}},
            {"type":"way","id":9,"nodes":[5,7,8],"geometry":[{"lat":34.0,"lon":-118.0},{"lat":34.001,"lon":-118.0},{"lat":34.0012,"lon":-118.0}]}
        ]}""")
        assertEquals(1, got.size)
        assertEquals(SignalKind.STOP, got[0].kind)
        assertEquals("forward", got[0].direction)
        assertTrue(got[0].allWay)
        assertEquals(0.0, got[0].roads.single().bearing, 0.01)
        assertEquals(110.5, got[0].roads.single().toStartM, 0.5)
        assertEquals(22.1, got[0].roads.single().toEndM, 0.5)
    }

    @Test(expected = IllegalStateException::class) fun overpassTimeoutIsAFailure() {
        Signals.parse("""{"elements":[],"remark":"runtime error: Query timed out"}""")
    }

    @Test fun tilesFollowTheRouteWithoutRepeats() {
        val t = Signals.tiles(route, cum, 0.0, 5000.0)
        assertEquals(t.size, t.toSet().size)
        assertTrue(Signals.Tile(-5900, 1700) in t)
        assertTrue("34.00,-118.00,34.02,-117.98" in Signals.query(t))
    }

    // --- time left ---

    private fun routeWith(vararg t: TrafficSection, delay: Double = 0.0) =
        Route(route, emptyList(), cum.last(), 600.0, delay, traffic = t.toList())

    @Test fun trafficBehindYouNoLongerCounts() {
        val r = routeWith(TrafficSection(5, 10, "JAM", 300, 3), delay = 300.0)
        val c = r.cumulativeM
        assertEquals(300.0, TimeLeft.delayAhead(r, 0.0), 0.1)
        assertEquals(150.0, TimeLeft.delayAhead(r, (c[5] + c[10]) / 2), 1.0)
        assertEquals(0.0, TimeLeft.delayAhead(r, c[12]), 0.1)
    }

    @Test fun colorsFollowTheDelay() {
        assertEquals(TrafficLevel.CLEAR, TimeLeft.level(1200.0, 0.0))
        assertEquals(TrafficLevel.CLEAR, TimeLeft.level(300.0, 90.0)) // under 2 min never alarms
        assertEquals(TrafficLevel.CLEAR, TimeLeft.level(7200.0, 200.0)) // 3 min on a 2 h drive
        assertEquals(TrafficLevel.SLOW, TimeLeft.level(1500.0, 240.0))
        assertEquals(TrafficLevel.HEAVY, TimeLeft.level(1800.0, 600.0))
        assertEquals(TrafficLevel.HEAVY, TimeLeft.level(10800.0, 1300.0))
    }

    @Test fun formatsTime() {
        assertEquals("24 min", TimeLeft.format(24))
        assertEquals("1 h", TimeLeft.format(60))
        assertEquals("2 h 5 min", TimeLeft.format(125))
    }
}
