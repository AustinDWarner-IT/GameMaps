package dev.austin.gamemaps.offline

import dev.austin.gamemaps.nav.LaneInfo
import dev.austin.gamemaps.nav.LaneSection
import dev.austin.gamemaps.nav.NavStep
import dev.austin.gamemaps.nav.Route
import dev.austin.gamemaps.nav.SearchClient
import dev.austin.gamemaps.nav.SpeedSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.Point

/** A small made-up town: streets every 200 m, "1st St"… running north, "A St"… running east. */
class RejoinTest {
    private val lat0 = 32.8; private val lon0 = -96.8
    private val kx = Math.cos(Math.toRadians(lat0)) * 111_320.0
    private fun p(x: Double, y: Double): Point = Point.fromLngLat(lon0 + x / kx, lat0 + y / 110_540.0)

    private fun road(vararg xy: Double, cls: String = "minor", oneway: Int = 0, level: Int = 0, ramp: Boolean = false, gated: Boolean = false): RoadLine {
        val pts = xy.toList().chunked(2).map { (x, y) -> p(x, y) }
        return RoadLine(pts.map { it.latitude() }.toDoubleArray(), pts.map { it.longitude() }.toDoubleArray(), cls, ramp, false, oneway, level, gated = gated)
    }
    private fun named(r: RoadLine, name: String) = NameLine(r.lat, r.lon, name)

    private fun town(n: Int = 6, skip: (Boolean, Int) -> Boolean = { _, _ -> false }, extra: List<RoadLine> = emptyList()): RoadGraph {
        val roads = ArrayList<RoadLine>(); val names = ArrayList<NameLine>()
        for (i in 0 until n) {
            // Full-length lines that only cross mid-line: junctions have to be worked out.
            if (!skip(true, i)) road(i * 200.0, -50.0, i * 200.0, n * 200.0).let { roads += it; names += named(it, "North $i St") }
            if (!skip(false, i)) road(-50.0, i * 200.0, n * 200.0, i * 200.0).let { roads += it; names += named(it, "East $i St") }
        }
        return RoadGraph(listOf(RoadTile(roads + extra, names)))
    }

    /** East along "East 1", left onto "North 2", right onto "East 4", to x = 900. */
    private val route = Route(
        points = listOf(p(0.0, 200.0), p(400.0, 200.0), p(400.0, 800.0), p(900.0, 800.0)),
        steps = listOf(
            NavStep("Head out onto East 1 St", p(0.0, 200.0)), NavStep("Turn left onto North 2 St", p(400.0, 200.0)),
            NavStep("Turn right onto East 4 St", p(400.0, 800.0)), NavStep("Arrive at waypoint", p(900.0, 800.0)),
        ),
        distanceM = 1500.0, durationS = 150.0,
        speedLimits = listOf(SpeedSection(0, 1, 40), SpeedSection(2, 3, 60)),
        lanes = listOf(LaneSection(0, 1, listOf(LaneInfo(listOf("LEFT"), "LEFT")))),
    )

    @Test fun missingATurnGoesAroundAndPicksTheRouteBackUp() {
        // Missed the left at x = 400 and driving on east.
        val r = Rejoin.route(town(), p(500.0, 200.0), 90.0, route, 1, 3)!!
        assertEquals("Turn left onto North 3 St", r.steps[1].text)
        assertEquals(p(900.0, 800.0), r.points.last())
        assertEquals("Arrive at waypoint", r.steps.last().text)
        // 100 on, 600 up, 300 across: no doubling back.
        assertEquals(1000.0, r.distanceM, 15.0)
        assertEquals(r.cumulativeM.last(), r.distanceM, 5.0)
        assertFalse(r.steps.any { "U-turn" in it.text })
    }

    @Test fun turnsBehindYouAreGoneAndLimitsMoveWithTheLine() {
        val r = Rejoin.route(town(), p(500.0, 200.0), 90.0, route, 1, 3)!!
        assertFalse(r.steps.any { it.text == "Turn left onto North 2 St" })
        assertTrue(r.lanes.isEmpty())
        val s = r.speedLimits.single()
        assertEquals(60, s.kmh)
        assertEquals(r.points.lastIndex, s.end)
        assertTrue(s.start in 1 until s.end)
    }

    @Test fun sayingItRightAtTheTurnBackOntoTheRoute() {
        val r = Rejoin.route(town(), p(500.0, 200.0), 90.0, route, 1, 3)!!
        val back = r.steps.first { it.text == "Turn right onto East 4 St" }
        assertTrue(SearchClient.distance(back.location, p(600.0, 800.0)) < 5)
    }

    @Test fun oneWayStreetsAreRespected() {
        // North 3 only runs south: the next way up is North 4.
        val g = town(skip = { north, i -> north && i == 3 }, extra = listOf(road(600.0, -50.0, 600.0, 1200.0, oneway = -1)))
        val r = Rejoin.route(g, p(500.0, 200.0), 90.0, route, 1, 3)!!
        assertEquals("Turn left onto North 4 St", r.steps[1].text)
    }

    @Test fun bridgesDontConnectToTheRoadBelow() {
        val over = RoadGraph(listOf(RoadTile(listOf(road(0.0, 0.0, 400.0, 0.0), road(200.0, -200.0, 200.0, 200.0, level = 1)), emptyList())))
        assertEquals(2, over.edges.size)
        val flat = RoadGraph(listOf(RoadTile(listOf(road(0.0, 0.0, 400.0, 0.0), road(200.0, -200.0, 200.0, 200.0)), emptyList())))
        assertEquals(4, flat.edges.size)
        // A bridge does connect where it lands.
        val lands = RoadGraph(listOf(RoadTile(listOf(road(0.0, 0.0, 200.0, 0.0), road(200.0, 0.0, 400.0, 0.0, level = 1)), emptyList())))
        assertEquals(1, lands.exits(lands.end(0)).count { it != 1 })
    }

    @Test fun neverSkipsTheNextStop() {
        // The stop is at the corner of North 2 and East 4 (route point 2).
        val r = Rejoin.route(town(), p(500.0, 200.0), 90.0, route, 1, 2)!!
        assertTrue(r.points.any { SearchClient.distance(it, p(400.0, 800.0)) < 5 })
    }

    @Test fun gatedStreetsOnlyWhenNothingElseWorks() {
        val shortcut = road(600.0, 200.0, 600.0, 800.0, gated = true)
        val r = Rejoin.route(town(skip = { north, i -> north && i == 3 }, extra = listOf(shortcut)), p(500.0, 200.0), 90.0, route, 1, 3)!!
        assertEquals("Turn left onto North 4 St", r.steps[1].text)
        val only = Rejoin.route(town(skip = { north, i -> north && i >= 2 }, extra = listOf(shortcut)), p(550.0, 200.0), 90.0, route, 1, 3)
        assertNotNull(only)
    }

    @Test fun nothingSavedMeansNoGuessing() {
        assertNull(Rejoin.route(RoadGraph(emptyList()), p(500.0, 200.0), 90.0, route, 1, 3))
        assertNull(Rejoin.route(town(), p(5000.0, 5000.0), 90.0, route, 1, 3))
    }

    @Test fun savesTheStreetsAlongTheRouteAndAroundItsTurns() {
        val long = Route(listOf(p(0.0, 0.0), p(60_000.0, 0.0), p(60_000.0, 30_000.0)), listOf(NavStep("Turn left", p(60_000.0, 0.0))), 90_000.0, 3_600.0)
        fun cover(a: Double, b: Double) = RouteCorridor.cover(long.points, long.cumulativeM, long.steps.map { it.location }, a, b)
        val all = cover(0.0, 100_000.0)
        assertTrue("${all.size}", all.size in 60..150)
        assertTrue(all.all { it.z == 14 } && all.toSet().size == all.size)
        // Starts where you are and stops where asked.
        assertEquals(all.first(), cover(0.0, 5_000.0).first())
        assertTrue(cover(0.0, 5_000.0).size < 12)
        assertTrue(cover(50_000.0, 55_000.0).none { it in cover(0.0, 5_000.0) })
        // The turn gets a wider patch than the straight.
        assertTrue(cover(59_000.0, 61_000.0).size > cover(20_000.0, 22_000.0).size)
    }

    @Test fun readsStreetsOutOfAMapSquare() {
        // One square with a two-way street that runs off the right edge, a one-way bridge, a footpath and a name.
        fun vi(v: Int): ByteArray { var x = v; val o = ArrayList<Byte>(); while (x > 127) { o += ((x and 127) or 128).toByte(); x = x ushr 7 }; o += x.toByte(); return o.toByteArray() }
        fun f(field: Int, b: ByteArray) = vi(field shl 3 or 2) + vi(b.size) + b
        fun n(field: Int, v: Int) = vi(field shl 3) + vi(v)
        fun z(v: Int) = vi((v shl 1) xor (v shr 31))
        fun line(tags: List<Int>, x0: Int, y0: Int, x1: Int, y1: Int) = f(2, f(2, tags.map(::vi).reduce(ByteArray::plus)) + n(3, 2) +
            f(4, vi(9) + z(x0) + z(y0) + vi(10) + z(x1 - x0) + z(y1 - y0)))
        fun s(v: String) = f(4, f(1, v.toByteArray()))
        fun i(v: Int) = f(4, n(4, v))
        val roads = f(3, f(1, "transportation".toByteArray()) +
            line(listOf(0, 0), 2048, 2048, 4200, 2048) + line(listOf(0, 1, 1, 3, 2, 4), 1000, 0, 1000, 4096) + line(listOf(0, 2), 0, 0, 100, 100) +
            listOf("class", "brunnel", "oneway").map { f(3, it.toByteArray()) }.reduce(ByteArray::plus) + s("minor") + s("motorway") + s("path") + s("bridge") + i(1) + n(5, 4096))
        val names = f(3, f(1, "transportation_name".toByteArray()) + line(listOf(0, 0), 2048, 2048, 4000, 2048) + f(3, "name".toByteArray()) + s("Elm Street") + n(5, 4096))
        val t = RoadTiles.read(TileId(14, 3786, 6611), roads + names)
        assertEquals(listOf("minor", "motorway"), t.roads.map { it.cls })
        assertEquals(1, t.roads[1].oneway); assertEquals(1, t.roads[1].level)
        // Cut exactly at the edge, where the next square picks it up.
        assertEquals(3787 / 16384.0 * 360 - 180, t.roads[0].lon.last(), 1e-9)
        val g = RoadGraph(listOf(t))
        assertTrue(g.edges.any { it.name == "Elm Street" })
    }
}
