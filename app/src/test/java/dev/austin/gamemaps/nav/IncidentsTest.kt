package dev.austin.gamemaps.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.Point

class IncidentsTest {
    // Route heading north from (34.000, -118.000), one point every ~110 m, ~2.2 km long.
    private val route = (0..20).map { Point.fromLngLat(-118.0, 34.0 + it * 0.001) }
    private val cum = DoubleArray(route.size) { it * 110.54 }

    private fun inc(kind: IncidentKind, vararg lnglat: Pair<Double, Double>, id: String = kind.name, desc: String = "") =
        Incident(id, kind, desc, "", "", 0, null, lnglat.map { Point.fromLngLat(it.first, it.second) })

    @Test fun parsesTomTomIncidentDetails() {
        val json = """
            {"incidents":[
              {"type":"Feature","geometry":{"type":"LineString","coordinates":[[-118.0,34.003],[-118.0,34.005]]},
               "properties":{"id":"abc","iconCategory":7,"events":[{"description":"Right lane closed","code":701}],
                 "endTime":"2026-12-29T23:00:00Z","from":"Main St","to":"3rd St","delay":95}},
              {"type":"Feature","geometry":{"type":"Point","coordinates":[-118.0,34.010]},
               "properties":{"id":"def","iconCategory":6,"events":[{"description":"Stationary traffic"}]}},
              {"type":"Feature","geometry":{"type":"Point","coordinates":[-118.0,34.012]},
               "properties":{"id":"ghi","iconCategory":14,"endTime":null,"from":null,"to":null}}
            ]}
        """.trimIndent()
        val list = Incidents.parse(json)
        assertEquals(2, list.size) // the jam (6) is left to the traffic warnings
        val lane = list[0]
        assertEquals(IncidentKind.LANE_CLOSED, lane.kind)
        assertEquals("Right lane closed", lane.description)
        assertEquals("Main St", lane.from)
        assertEquals(95, lane.delayS)
        assertEquals("2026-12-29T23:00:00Z", lane.endTime)
        assertEquals(2, lane.points.size)
        assertEquals(IncidentKind.BROKEN_DOWN, list[1].kind)
        assertNull(list[1].endTime)
        assertEquals("", list[1].from)
    }

    @Test fun keepsIncidentsOnTheRouteInOrder() {
        val works = inc(IncidentKind.ROAD_WORKS, -118.0 to 34.012, -118.0 to 34.014)
        val crash = inc(IncidentKind.ACCIDENT, -118.00005 to 34.0045) // ~5 m off the line
        val ahead = Incidents.along(listOf(works, crash), route, cum)
        assertEquals(listOf(IncidentKind.ACCIDENT, IncidentKind.ROAD_WORKS), ahead.map { it.incident.kind })
        assertEquals(4.5 * 110.54, ahead[0].atM, 1.0)
        assertEquals(12 * 110.54, ahead[1].atM, 1.0)
    }

    @Test fun skipsTheOtherSideOfTheHighway() {
        // Same road, but the closure's line runs south: traffic going the other way.
        val southbound = inc(IncidentKind.LANE_CLOSED, -118.0002 to 34.009, -118.0002 to 34.006)
        assertTrue(Incidents.along(listOf(southbound), route, cum).isEmpty())
    }

    @Test fun skipsCrossStreetsAndFarAwayIncidents() {
        // East-west closure crossing the route at one point.
        val cross = inc(IncidentKind.ROAD_CLOSED, -118.003 to 34.008, -118.0 to 34.008, -117.997 to 34.008)
        val far = inc(IncidentKind.ACCIDENT, -118.01 to 34.005) // ~900 m away
        assertTrue(Incidents.along(listOf(cross, far), route, cum).isEmpty())
    }

    @Test fun mergesOneClosureReportedInPieces() {
        val a = inc(IncidentKind.ROAD_WORKS, -118.0 to 34.003, -118.0 to 34.004, id = "a")
        val b = inc(IncidentKind.ROAD_WORKS, -118.0 to 34.004, -118.0 to 34.0045, id = "b")
        val ahead = Incidents.along(listOf(a, b), route, cum)
        assertEquals(listOf("a"), ahead.map { it.incident.id })
    }

    @Test fun speaksTomTomWordingWhenItIsSpecific() {
        val lane = inc(IncidentKind.LANE_CLOSED, -118.0 to 34.0, desc = "right lane closed")
        assertEquals("Right lane closed ahead in half a mile", Incidents.spoken(lane, "half a mile"))
        val works = inc(IncidentKind.ROAD_WORKS, -118.0 to 34.0, desc = "Roadworks")
        assertEquals("Road work ahead in 500 feet", Incidents.spoken(works, "500 feet"))
        val junk = inc(IncidentKind.HAZARD, -118.0 to 34.0, desc = "Object on the road")
        assertEquals("Object on the road ahead in 300 feet", Incidents.spoken(junk, "300 feet"))
    }

    @Test fun boxesCoverTheRouteAheadInPieces() {
        val long = (0..400).map { Point.fromLngLat(-118.0, 34.0 + it * 0.001) } // ~44 km
        val longCum = DoubleArray(long.size) { it * 110.54 }
        val boxes = Incidents.boxes(long, longCum, stepM = 10_000.0)
        assertEquals(5, boxes.size)
        val first = boxes.first().split(",").map { it.toDouble() }
        assertTrue(first[1] <= 34.0 && first[3] >= 34.09)
        // From 30 km in, only what's left.
        assertEquals(2, Incidents.boxes(long, longCum, fromM = 30_000.0, stepM = 10_000.0).size)
        assertEquals(3, Incidents.boxes(long, longCum, stepM = 10_000.0, maxBoxes = 3).size)
    }
}
