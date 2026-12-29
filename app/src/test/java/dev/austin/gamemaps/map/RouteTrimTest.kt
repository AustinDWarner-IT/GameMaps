package dev.austin.gamemaps.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.Point

class RouteTrimTest {
    // A straight road heading north from (lat 34.0000, lng -118.0000); 0.001° lat ≈ 110 m.
    private val road = (0..10).map { Point.fromLngLat(-118.0, 34.0 + it * 0.001) }

    @Test fun lineStartsUnderTheArrowMidSegment() {
        val here = Point.fromLngLat(-118.0, 34.0035)
        val cut = RouteTrim.locate(road, here)!!
        val ahead = RouteTrim.ahead(road, here, cut)
        assertEquals(34.0035, ahead.first().latitude(), 1e-7)
        assertEquals(road[4], ahead[1])
        assertEquals(road.last(), ahead.last())
    }

    @Test fun arrowBesideTheRoadIsProjectedOntoIt() {
        val here = Point.fromLngLat(-117.99990, 34.0052) // ~9 m east of the line
        val cut = RouteTrim.locate(road, here)!!
        val start = RouteTrim.ahead(road, here, cut).first()
        assertEquals(-118.0, start.longitude(), 1e-9)
        assertEquals(34.0052, start.latitude(), 1e-7)
        assertTrue(cut.distanceM in 8.0..10.0)
    }

    @Test fun freshRouteStartingJustAheadIsJoinedToTheArrow() {
        val here = Point.fromLngLat(-118.0, 33.9997) // ~33 m behind the route's first point
        val cut = RouteTrim.locate(road, here)!!
        val ahead = RouteTrim.ahead(road, here, cut)
        assertEquals(here, ahead.first())
        assertEquals(road.first(), ahead[1])
    }

    @Test fun routeStartingFarAheadIsNotJoined() {
        val here = Point.fromLngLat(-118.0, 33.9980) // ~220 m behind
        val ahead = RouteTrim.ahead(road, here, RouteTrim.locate(road, here)!!)
        assertEquals(road, ahead)
    }

    @Test fun hintKeepsALoopingRouteOnTheCurrentPass() {
        // Out and back on the same road: points 0..10 north, then 11..20 back south.
        val loop = road + road.reversed().drop(1)
        val here = Point.fromLngLat(-118.0, 34.0025)
        val outbound = RouteTrim.locate(loop, here, hint = 2)!!
        val inbound = RouteTrim.locate(loop, here, hint = 17)!!
        assertEquals(2, outbound.segment)
        assertEquals(17, inbound.segment)
    }

    @Test fun lostHintFallsBackToWholeLine() {
        // Long road (200 points, ~22 km); GPS reappears far past the search window around the hint.
        val long = (0..200).map { Point.fromLngLat(-118.0, 34.0 + it * 0.001) }
        val here = Point.fromLngLat(-118.0, 34.1505)
        assertEquals(150, RouteTrim.locate(long, here, hint = 0)!!.segment)
    }

    @Test fun prefixCutsTheLineAtADistance() {
        val part = RouteTrim.prefix(road, 165.81) // 1.5 segments of ~110.54 m
        assertEquals(3, part.size)
        assertEquals(34.0015, part.last().latitude(), 1e-6)
        assertEquals(road, RouteTrim.prefix(road, 1e9))
        assertEquals(1, RouteTrim.prefix(road, 0.0).size)
        assertEquals(1105.4, RouteTrim.lengthM(road), 0.5)
    }

    @Test fun pastTheEndLeavesNothingToDraw() {
        val here = Point.fromLngLat(-118.0, 34.0105)
        val ahead = RouteTrim.ahead(road, here, RouteTrim.locate(road, here)!!)
        assertTrue(ahead.size < 2)
    }

    // --- near / far pieces ---

    private val long = List(501) { Point.fromLngLat(-96.8, 32.0 + it * 0.001) } // ~110 m a point, 55 km
    private val cum = DoubleArray(long.size).also { for (i in 1 until long.size) it[i] = it[i - 1] + 110.54 }

    @Test fun nearPieceIsShortAndMovesOnBeforeYouReachItsEnd() {
        var split = -1; var changes = 0
        for (seg in 0 until long.size - 1) {
            val cut = RouteTrim.Cut(seg, 0.5, long[seg], 0.0)
            val s = RouteTrim.split(cum, long.size, cut, split)
            if (s != split) changes++
            split = s
            assertTrue(split > seg)
            assertTrue(split == long.size - 1 || cum[split] - cum[seg] > 500)
            assertTrue(cum[split] - cum[seg] < 5000)
        }
        assertTrue("$changes redraws", changes in 10..40)
    }

    @Test fun splitHandlesShortRoutesAndMissingDistances() {
        assertEquals(road.size - 1, RouteTrim.split(DoubleArray(0), road.size, null, -1))
        assertEquals(1, RouteTrim.split(doubleArrayOf(0.0, 40.0), 2, null, -1))
    }
}
