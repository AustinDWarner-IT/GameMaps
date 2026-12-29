package dev.austin.gamemaps.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnViewTest {
    @Test fun turnsAndExitsCount() {
        assertTrue(TurnView.isTurn("Turn left onto Main St"))
        assertTrue(TurnView.isTurn("Take the exit onto I-75 N"))
        assertTrue(TurnView.isTurn("Keep right onto US-1"))
        assertTrue(TurnView.isTurn("Take the roundabout onto Elm"))
    }

    @Test fun straightStepsDont() {
        assertFalse(TurnView.isTurn("Continue onto Main St"))
        assertFalse(TurnView.isTurn("Keep straight"))
        assertFalse(TurnView.isTurn("Head out onto Oak Ave"))
        assertFalse(TurnView.isTurn("Arrive at waypoint"))
        assertFalse(TurnView.isTurn("Merge onto I-5"))
        assertFalse(TurnView.isTurn(null))
    }

    @Test fun startsAboutFourteenSecondsOut() {
        assertEquals(250.0, TurnView.startM(5.0), 0.01)    // town: never closer than 250 m
        assertEquals(420.0, TurnView.startM(30.0), 0.01)   // ~67 mph
        assertEquals(700.0, TurnView.startM(60.0), 0.01)   // capped
    }

    @Test fun rampsUpToFullAtFortyMeters() {
        val t = "Turn right"
        assertEquals(0.0, TurnView.amount(500.0, 420.0, t), 0.0)
        assertEquals(0.0, TurnView.amount(420.0, 420.0, t), 0.0)
        assertEquals(0.6, TurnView.amount(190.0, 420.0, t), 0.0)  // 61% of the way -> step 0.6
        assertEquals(1.0, TurnView.amount(40.0, 420.0, t), 0.0)
        assertEquals(1.0, TurnView.amount(5.0, 420.0, t), 0.0)
    }

    @Test fun offWithoutATurnOrStart() {
        assertEquals(0.0, TurnView.amount(100.0, 420.0, "Continue"), 0.0)
        assertEquals(0.0, TurnView.amount(null, 420.0, "Turn left"), 0.0)
        assertEquals(0.0, TurnView.amount(100.0, Double.NaN, "Turn left"), 0.0)
    }
}
