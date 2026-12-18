package dev.austin.gamemaps.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.maplibre.geojson.Point

class GeoTest {
    // An L-shaped road in Dallas: ~1 km north, then ~1 km east.
    private val line = listOf(
        Point.fromLngLat(-96.80, 32.78),
        Point.fromLngLat(-96.80, 32.789),
        Point.fromLngLat(-96.789, 32.789),
    )

    @Test fun bearings() {
        assertEquals(0.0, Geo.bearing(line[0], line[1]), 0.5)
        assertEquals(90.0, Geo.bearing(line[1], line[2]), 0.5)
        assertEquals(-20.0, Geo.angleDiff(350.0, 10.0), 1e-9)
    }

    @Test fun projectsOntoNearestSegment() {
        // 20 m east of the first leg, halfway up.
        val o = Geo.offset(32.7845, -96.80, 90.0, 20.0)
        val p = Geo.project(o[0], o[1], line)
        assertNotNull(p)
        assertEquals(0, p!!.index)
        assertEquals(20.0, p.distanceM, 0.5)
        assertEquals(0.5, p.t, 0.02)
    }

    @Test fun advanceFollowsTheCorner() {
        val leg = Geo.distance(line[0], line[1])
        // Start 100 m before the corner, go 300 m: should be 200 m along the second leg, heading east.
        val start = 1 - 100 / leg
        val a = Geo.advance(line, 0, start, 300.0)!!
        assertEquals(1, a[3].toInt())
        assertEquals(90.0, a[2], 0.5)
        assertEquals(200.0, Geo.distance(line[1].latitude(), line[1].longitude(), a[0], a[1]), 1.0)
    }

    // A turnaround: north 500 m, U-turn, back south on a parallel lane 15 m east.
    private val uTurn = listOf(
        Point.fromLngLat(-96.80, 32.780),
        Point.fromLngLat(-96.80, 32.7845),
        Point.fromLngLat(-96.79984, 32.7845),
        Point.fromLngLat(-96.79984, 32.780),
    )

    @Test fun headingPicksTheRightLegOfATurnaround() {
        // Halfway down, between the two lanes (slightly closer to the northbound one).
        val lat = 32.78225; val lon = -96.79993
        val south = Geo.projectDirected(lat, lon, uTurn, 0, uTurn.lastIndex, heading = 180.0, speed = 15.0)
        assertEquals(2, south!!.index)
        val north = Geo.projectDirected(lat, lon, uTurn, 0, uTurn.lastIndex, heading = 0.0, speed = 15.0)
        assertEquals(0, north!!.index)
    }
}
