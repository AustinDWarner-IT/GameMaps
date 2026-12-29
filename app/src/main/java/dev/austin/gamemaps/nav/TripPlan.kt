package dev.austin.gamemaps.nav

import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.geojson.Point

/** A stop on a planned trip and how long you'll be there. */
data class PlanStop(val place: Place, val stayMin: Int)

/** A trip for later: where from, stops in order, where to, and when you need to be there. Plain Kotlin so it's unit-tested. */
data class TripPlan(
    val id: Long,
    val from: Place, val stops: List<PlanStop>, val to: Place,
    val arriveBy: Long,
    /** Extra minutes on top, so a slow light doesn't make you late. */
    val spareMin: Int = 10,
    /** Drive time of each leg when last checked, seconds (empty = never checked). */
    val legsS: List<Double> = emptyList(),
    val checkedAt: Long = 0,
    /** You've set off: no more reminders. */
    val started: Boolean = false,
    /** The leave time in the last reminder (0 = none yet). */
    val toldLeave: Long = 0,
    /** "Time to go" has been said. */
    val toldGo: Boolean = false,
) {
    val points: List<Point> get() = listOf(from.point) + stops.map { it.place.point } + to.point
    val driveS: Double get() = legsS.sum()
    val timed: Boolean get() = legsS.size == stops.size + 1

    /** When to walk out the door (null until the drive has been checked). Rounded down to the minute. */
    val leaveBy: Long? get() = if (!timed) null
        else Math.floorDiv(arriveBy - (driveS * 1000).toLong() - (stops.sumOf { it.stayMin } + spareMin) * MIN, MIN) * MIN

    /** When you'd reach each stop and the end, setting off at [leave]. */
    fun arrivals(leave: Long): List<Long> {
        var t = leave
        return legsS.mapIndexed { i, s -> t += (s * 1000).toLong(); val at = t; t += (stops.getOrNull(i)?.stayMin ?: 0) * MIN; at }
    }

    /** "2 stops" / "1 stop" / null. */
    val stopsText: String? get() = when (stops.size) { 0 -> null; 1 -> "1 stop"; else -> "${stops.size} stops" }

    /**
     * When to look at the drive again: an hour ahead, then every 20 minutes as traffic changes, then
     * 5 minutes before it's time to go. Null once you've been told to go.
     */
    fun nextCheck(now: Long): Long? {
        if (started || toldGo || now >= arriveBy) return null
        val leave = leaveBy ?: return now + 10 * MIN
        return when {
            now >= leave - 6 * MIN -> maxOf(now, leave - 5 * MIN)
            now < leave - 65 * MIN -> leave - 60 * MIN
            else -> minOf(now + 20 * MIN, leave - 5 * MIN)
        }
    }

    /** Whether it's worth a notification: time to go, the first heads-up, or you now need to leave 5+ minutes sooner. */
    fun worthTelling(now: Long): Boolean {
        val leave = leaveBy ?: return false
        return !started && !toldGo && now < arriveBy && (timeToGo(now) || now >= leave - 65 * MIN && (toldLeave == 0L || leave <= toldLeave - 5 * MIN))
    }

    fun timeToGo(now: Long) = leaveBy?.let { now >= it - 6 * MIN } == true

    fun toJson(): JSONObject = JSONObject().put("id", id).put("from", place(from)).put("to", place(to))
        .put("stops", JSONArray(stops.map { place(it.place).put("stay", it.stayMin) }))
        .put("arriveBy", arriveBy).put("spare", spareMin).put("legs", JSONArray(legsS)).put("checked", checkedAt)
        .put("started", started).put("told", toldLeave).put("toldGo", toldGo)

    companion object {
        const val MIN = 60_000L

        private fun place(p: Place) = JSONObject().put("name", p.name).put("address", p.address)
            .put("lat", p.point.latitude()).put("lon", p.point.longitude())
        private fun place(o: JSONObject) = Place(o.getString("name"), o.optString("address"), Point.fromLngLat(o.getDouble("lon"), o.getDouble("lat")), null)

        fun fromJson(o: JSONObject): TripPlan {
            val s = o.getJSONArray("stops"); val l = o.getJSONArray("legs")
            return TripPlan(o.getLong("id"), place(o.getJSONObject("from")),
                (0 until s.length()).map { PlanStop(place(s.getJSONObject(it)), s.getJSONObject(it).getInt("stay")) },
                place(o.getJSONObject("to")), o.getLong("arriveBy"), o.getInt("spare"),
                (0 until l.length()).map { l.getDouble(it) }, o.getLong("checked"), o.getBoolean("started"), o.getLong("told"), o.optBoolean("toldGo"))
        }
    }
}
