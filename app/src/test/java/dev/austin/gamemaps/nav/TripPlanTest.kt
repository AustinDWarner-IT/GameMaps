package dev.austin.gamemaps.nav

import dev.austin.gamemaps.nav.TripPlan.Companion.MIN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.Point

class TripPlanTest {
    private fun place(n: String, lon: Double) = Place(n, "", Point.fromLngLat(lon, 32.8), null)
    private val nine = 1_800_000_000_000L / MIN * MIN
    /** Home → bank (10 min there) → bakery (5) → airport by "nine": 20 + 10 + 30 min of driving, 10 spare. */
    private val p = TripPlan(7, place("Home", -96.8), listOf(PlanStop(place("Bank", -96.81), 10), PlanStop(place("Bakery", -96.82), 5)),
        place("Airport", -96.9), nine, 10, listOf(1200.0, 600.0, 1800.0))

    @Test fun leavesTimeForDrivingStopsAndSpare() = assertEquals(nine - 85 * MIN, p.leaveBy)

    @Test fun partMinutesRoundTowardLeavingEarlier() =
        assertEquals(nine - 86 * MIN, p.copy(legsS = listOf(1201.0, 600.0, 1800.0)).leaveBy)

    @Test fun timelineCountsTheStops() {
        val t = p.arrivals(p.leaveBy!!)
        assertEquals(listOf(-65L, -45L, -10L).map { nine + it * MIN }, t)
    }

    @Test fun unknownUntilEveryLegIsChecked() {
        assertNull(p.copy(legsS = emptyList()).leaveBy)
        assertNull(p.copy(legsS = listOf(1.0)).leaveBy)
        assertFalse(p.copy(legsS = emptyList()).worthTelling(nine))
    }

    @Test fun looksAgainAsTheTimeGetsClose() {
        val leave = p.leaveBy!!
        assertEquals(leave - 60 * MIN, p.nextCheck(leave - 600 * MIN))
        assertEquals(leave - 40 * MIN, p.nextCheck(leave - 60 * MIN))
        assertEquals(leave - 5 * MIN, p.nextCheck(leave - 15 * MIN))
        assertNull(p.copy(toldGo = true).nextCheck(leave - 5 * MIN))
        assertNull(p.nextCheck(nine))
        assertNull(p.copy(started = true).nextCheck(leave - 600 * MIN))
    }

    @Test fun onlySpeaksUpWhenItMatters() {
        val leave = p.leaveBy!!
        assertFalse(p.worthTelling(leave - 300 * MIN))
        assertTrue(p.worthTelling(leave - 60 * MIN))
        val told = p.copy(toldLeave = leave)
        assertFalse(told.worthTelling(leave - 40 * MIN))
        // Traffic got worse: 8 more minutes of driving.
        assertTrue(told.copy(legsS = listOf(1680.0, 600.0, 1800.0)).worthTelling(leave - 40 * MIN))
        assertFalse(told.copy(legsS = listOf(1320.0, 600.0, 1800.0)).worthTelling(leave - 40 * MIN))
        assertTrue(told.worthTelling(leave - 5 * MIN))
        assertFalse(told.copy(started = true).worthTelling(leave))
    }

    /** Opening the app just before it's time must not lose "time to go", and it's only said once. */
    @Test fun timeToGoIsSaidExactlyOnce() {
        val leave = p.leaveBy!!
        val told = p.copy(toldLeave = leave)
        assertEquals(leave - 5 * MIN, told.nextCheck(leave - 6 * MIN))
        assertEquals(leave - 2 * MIN, told.nextCheck(leave - 2 * MIN))
        assertFalse(told.copy(toldGo = true).worthTelling(leave))
        assertFalse(told.worthTelling(nine))
    }

    @Test fun savedAndLoadedUnchanged() = p.copy(toldGo = true, toldLeave = 5).let { assertEquals(it, TripPlan.fromJson(org.json.JSONObject(it.toJson().toString()))) }
}
