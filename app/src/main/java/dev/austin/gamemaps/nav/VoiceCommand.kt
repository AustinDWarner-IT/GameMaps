package dev.austin.gamemaps.nav

/**
 * What a spoken phrase asks for. Shared by the phone's 🎤 and the car's mic so both understand
 * the same things. Plain Kotlin (no Android) so it's unit-tested.
 */
sealed class VoiceCommand {
    object Home : VoiceCommand()
    object Work : VoiceCommand()
    object EndRoute : VoiceCommand()
    object Faster : VoiceCommand()

    /** A stop along the route: one of the stop kinds ([STOP_KINDS]) or, failing that, a place by name. */
    data class AddStop(val category: String?, val query: String?) : VoiceCommand()

    /** Anything else: look it up. Can be blank if all that was said was filler ("navigate to"). */
    data class Search(val query: String) : VoiceCommand()

    companion object {
        /** Spoken word fragment -> stop kind. Kinds: Gas, Food, Coffee, EV, Parking, Grocery. */
        private val STOP_KINDS = linkedMapOf(
            "gas" to "Gas", "fuel" to "Gas", "petrol" to "Gas", "food" to "Food", "eat" to "Food",
            "restaurant" to "Food", "coffee" to "Coffee", "cafe" to "Coffee", "charg" to "EV", "ev " to "EV",
            "parking" to "Parking", "grocer" to "Grocery", "supermarket" to "Grocery",
        )
        private val GO = """(?:take me|go|navigate|drive|head|get me)"""
        private val HOME = Regex("""^(?:$GO\s+)?(?:to\s+)?(?:my\s+)?home$""")
        private val WORK = Regex("""^(?:$GO\s+)?(?:to\s+)?(?:my\s+)?work$""")
        private val END = Regex("""^(?:cancel|end|stop)\s+(?:the\s+)?(?:route|navigation|navigating)$""")
        private val STOP_PREFIX = Regex("""^(?:add\s+)?(?:a\s+)?stop\s+(?:for|at)\s+""")
        private val FILLER = Regex(
            """^(?:(?:navigate|take me|directions|drive|go|head|get me|find|search for|where is|show me)\s+)+(?:me\s+)?(?:to\s+)?(?:the\s+)?(?:(?:nearest|closest)\s+)?"""
        )
        // A bare "navigate to" leaves no trailing space for FILLER to eat.
        private val BARE_FILLER = Regex("""^(?:navigate|take me|directions|drive|go|head|get me|find|search for|where is|show me)(?:\s+(?:me|to|the))*$""")

        fun parse(raw: String, routing: Boolean): VoiceCommand {
            val t = raw.lowercase().trim().trimEnd('.', '!', '?')
            return when {
                HOME.matches(t) -> Home
                WORK.matches(t) -> Work
                END.matches(t) -> EndRoute
                t.contains("faster route") -> Faster
                routing && (t.contains("stop") || t.contains("on the way") || t.contains("on my way") || t.contains("along")) -> {
                    val kind = STOP_KINDS.entries.firstOrNull { (k, _) -> "$t ".contains(k) }?.value
                    if (kind != null) AddStop(kind, null) else AddStop(null, t.replace(STOP_PREFIX, "").trim())
                }
                BARE_FILLER.matches(t) -> Search("")
                else -> Search(t.replace(FILLER, "").trim())
            }
        }
    }
}
