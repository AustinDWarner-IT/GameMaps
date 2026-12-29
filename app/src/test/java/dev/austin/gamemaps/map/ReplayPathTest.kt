package dev.austin.gamemaps.map

import dev.austin.gamemaps.nav.Replay
import dev.austin.gamemaps.nav.TrailPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayPathTest {
    private val pts = List(1000) { TrailPoint(32.0 + it * 0.0002, -96.8, if (it == 500) 40.0 else 10.0) }
    private val path = ReplayPath(Replay(1, "Target", 1, 1.0, pts, pts[500]))

    @Test fun fewPiecesAndTheyJoinUp() {
        assertTrue("${path.pieces.size}", path.pieces.size in 40..80)
        path.pieces.zipWithNext { a, b -> assertEquals(a.points.last(), b.points.first()) }
        assertEquals(path.replay.lengthM, path.pieces.last().endM, 1e-6)
    }

    @Test fun drawsOnlyWhatYouveReachedAndEndsUnderTheDot() {
        assertTrue(path.drawn(0.0).isEmpty())
        val m = path.replay.lengthM * 0.37
        val end = path.drawn(m).last().first.last()
        assertEquals(path.at(m).latitude(), end.latitude(), 1e-5)
        assertEquals(path.pieces.size, path.drawn(path.replay.lengthM).size)
    }

    @Test fun topSpeedSitsWhereItHappened() {
        assertEquals(pts[500].lat, path.at(path.replay.topAtM!!).latitude(), 1e-6)
    }

    @Test fun colorsRunFromBlueToRed() {
        assertEquals("#3FA9E0", ReplayPath.heat(0.0)); assertEquals("#FF3B30", ReplayPath.heat(1.0)); assertEquals("#FF3B30", ReplayPath.heat(2.0))
    }
}
