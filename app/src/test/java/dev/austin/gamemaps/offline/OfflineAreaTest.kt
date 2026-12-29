package dev.austin.gamemaps.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineAreaTest {
    private fun dallas(mi: Int) = OfflineArea(1, "Dallas", 32.78, -96.80, mi * 1609.344)

    @Test fun everySizeFitsTheMapServersLimit() {
        // Same counts as an independent calculation: 113, 338 and 1174.
        assertEquals(listOf(113, 338, 1174), OfflineArea.SIZES_MI.map { dallas(it).cover().size })
        // Squares shrink toward the poles, so check the far north too.
        for (lat in listOf(0.0, 32.8, 49.0)) for (mi in OfflineArea.SIZES_MI) {
            val n = OfflineArea(1, "", lat, -100.0, mi * 1609.344).cover().size
            assertTrue("$lat $mi: $n", n <= OfflineArea.MAX_TILES)
        }
    }

    @Test fun coversTheMiddleFirstAndHasNoRepeats() {
        val t = dallas(10).cover()
        assertEquals(t.size, t.toSet().size)
        assertEquals(TileId(0, 0, 0), t.first())
        assertTrue(t.zipWithNext().all { (a, b) -> a.z <= b.z })
        // Downtown Dallas is in square 3786/6611 at the closest level.
        assertEquals(TileId(14, 3786, 6611), t.first { it.z == 14 })
    }

    @Test fun squaresAnswerForEveryWeeklyVersion() {
        val old = MapRequest.of("tiles.openfreemap.org", "/planet/20261201_080001_pt/14/3786/6607.pbf")
        assertEquals(MapRequest.Tile(TileId(14, 3786, 6607)), old)
        assertEquals(old, MapRequest.of("tiles.openfreemap.org", "/planet/20261227_080001_pt/14/3786/6607.pbf"))
    }

    @Test fun onlyMapServerRequestsAreTouched() {
        assertEquals(MapRequest.File("/planet", savedFirst = false), MapRequest.of("tiles.openfreemap.org", "/planet"))
        assertEquals(MapRequest.File("/fonts/Noto%20Sans%20Bold/0-255.pbf", savedFirst = true), MapRequest.of("tiles.openfreemap.org", "/fonts/Noto%20Sans%20Bold/0-255.pbf"))
        assertNull(MapRequest.of("api.tomtom.com", "/planet"))
        assertNull(MapRequest.of("tiles.openfreemap.org", "/styles/liberty"))
    }
}
