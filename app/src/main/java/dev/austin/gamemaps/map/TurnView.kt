package dev.austin.gamemaps.map

/**
 * "Eye-level" camera coming up on a turn or exit: the view tilts all the way and zooms in so the
 * junction is big and close, then eases back once you're through. Plain Kotlin so it's unit-tested.
 */
object TurnView {
    /** Fully in eye-level view this far before the turn. */
    const val FULL_AT_M = 40.0
    /** Extra tilt (on top of the 55° driving view; MapLibre tops out at 60°) and zoom at full effect. */
    const val EXTRA_TILT = 5.0
    const val EXTRA_ZOOM = 1.3

    /** Steps that aren't a decision point: no point swooping down for them. */
    private val NOT_A_TURN = Regex("""^(?:continue|keep straight|go straight|straight|head|arrived?|you have arrived|merge)\b""", RegexOption.IGNORE_CASE)

    fun isTurn(instruction: String?): Boolean =
        !instruction.isNullOrBlank() && !NOT_A_TURN.containsMatchIn(instruction.trim())

    /** Where the view starts: about 14 s of driving before the turn, kept between 250 and 700 m. */
    fun startM(speedMs: Double): Double = (speedMs * 14.0).coerceIn(250.0, 700.0)

    /**
     * How far into the eye-level view we are, 0..1, in steps of 0.2 (every zoom change re-places
     * the street names, so it moves in a few clear steps rather than every second).
     * [startM] is latched by the caller when the view begins, so slowing down for the exit
     * doesn't pull the camera back out.
     */
    fun amount(toTurnM: Double?, startM: Double, instruction: String?): Double {
        if (toTurnM == null || startM.isNaN() || !isTurn(instruction) || toTurnM >= startM) return 0.0
        val f = ((startM - toTurnM) / (startM - FULL_AT_M)).coerceIn(0.0, 1.0)
        return Math.round(f * 5) / 5.0
    }
}
