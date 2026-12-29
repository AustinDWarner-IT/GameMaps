package dev.austin.gamemaps.nav

/** How bad the traffic still ahead of you is. UNKNOWN = no live traffic (no TomTom key). */
enum class TrafficLevel { CLEAR, SLOW, HEAVY, UNKNOWN }

/** Time and distance left on the drive, for the truck screen. */
data class TimeLeft(val minutes: Int, val distanceM: Double, val traffic: TrafficLevel) {
    companion object {
        /**
         * Traffic delay (seconds) still ahead of you at [atM]: the delays of the slow stretches you
         * haven't cleared, counting only what's left of one you're in the middle of.
         */
        fun delayAhead(r: Route, atM: Double): Double {
            val cum = r.cumulativeM
            val total = cum.lastOrNull() ?: return 0.0
            if (total <= 0.0) return 0.0
            if (r.traffic.none { it.delayS > 0 }) return r.trafficDelayS * ((total - atM) / total).coerceIn(0.0, 1.0)
            return r.traffic.sumOf { t ->
                val a = cum[t.start.coerceIn(0, cum.lastIndex)]; val b = cum[t.end.coerceIn(0, cum.lastIndex)]
                val left = if (b - a < 1.0) (if (a > atM) 1.0 else 0.0) else ((b - maxOf(a, atM)) / (b - a)).coerceIn(0.0, 1.0)
                t.delayS * left
            }
        }

        /**
         * Green: hardly any delay. Yellow: noticeably slower than normal. Red: 30%+ longer than the
         * same drive with clear roads, or 20+ minutes lost. Under 2 minutes is always green.
         */
        fun level(remainingS: Double, delayS: Double): TrafficLevel {
            val share = delayS / (remainingS - delayS).coerceAtLeast(60.0)
            return when {
                delayS < 120 -> TrafficLevel.CLEAR
                share >= 0.30 || delayS >= 20 * 60 -> TrafficLevel.HEAVY
                share >= 0.08 || delayS >= 10 * 60 -> TrafficLevel.SLOW
                else -> TrafficLevel.CLEAR
            }
        }

        /** "24 min", "1 h 5 min". */
        fun format(minutes: Int): String = when {
            minutes < 60 -> "$minutes min"
            minutes % 60 == 0 -> "${minutes / 60} h"
            else -> "${minutes / 60} h ${minutes % 60} min"
        }
    }
}
