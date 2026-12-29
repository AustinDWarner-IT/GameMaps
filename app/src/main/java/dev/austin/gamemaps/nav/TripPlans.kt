package dev.austin.gamemaps.nav

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import androidx.core.app.NotificationCompat
import dev.austin.gamemaps.MainActivity
import dev.austin.gamemaps.nav.TripPlan.Companion.MIN
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Planned trips: kept on the phone, re-checked as the time gets close, with a reminder when to leave. */
object TripPlans {
    /** Extra on [Commute.ACTION_GO]: the planned trip to start. */
    const val EXTRA_PLAN = "plan"
    const val ACTION_CHECK = "dev.austin.gamemaps.TRIP_CHECK"
    const val MAX_STOPS = 8
    private const val CHANNEL = "trips"
    private const val KEEP_MS = 2 * 60 * MIN

    private lateinit var prefs: SharedPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _list = MutableStateFlow<List<TripPlan>>(emptyList())
    /** Soonest first. */
    val list: StateFlow<List<TripPlan>> = _list

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("trips", Context.MODE_PRIVATE)
        _list.value = runCatching {
            val a = JSONArray(prefs.getString("list", "[]"))
            (0 until a.length()).map { TripPlan.fromJson(a.getJSONObject(it)) }
        }.getOrDefault(emptyList()).filter { it.arriveBy + KEEP_MS > System.currentTimeMillis() }
        scheduleAll(ctx)
    }

    fun get(id: Long) = _list.value.firstOrNull { it.id == id }

    private fun store(l: List<TripPlan>) {
        _list.value = l.sortedBy { it.arriveBy }
        prefs.edit().putString("list", JSONArray(l.map { it.toJson() }).toString()).apply()
    }

    fun save(ctx: Context, p: TripPlan) { store(_list.value.filter { it.id != p.id } + p); schedule(ctx, p) }

    fun delete(ctx: Context, p: TripPlan) {
        store(_list.value.filter { it.id != p.id })
        alarms(ctx)?.cancel(pending(ctx, p.id))
        ctx.getSystemService(NotificationManager::class.java).cancel(noteId(p.id))
    }

    /** Set off: route there through the stops, and stop reminding. */
    suspend fun start(ctx: Context, p: TripPlan) {
        NavState.navigateTo(p.to, p.stops.map { it.place })
        ctx.getSystemService(NotificationManager::class.java).cancel(noteId(p.id))
        save(ctx, p.copy(started = true))
    }

    /** Planned trips to offer on the car screen: not started, due within a day. */
    fun soon(now: Long = System.currentTimeMillis()) = _list.value.filter { !it.started && it.arriveBy > now - 30 * MIN && it.arriveBy < now + 24 * 60 * MIN }

    /** [p] with fresh drive times for when you'd actually be on each leg. */
    suspend fun check(p: TripPlan): TripPlan =
        p.copy(legsS = RouteClient.legs(p.points, p.stops.map { it.stayMin }, p.arriveBy - p.spareMin * MIN), checkedAt = System.currentTimeMillis())

    // --- Reminders ---

    private fun alarms(ctx: Context) = ctx.getSystemService(AlarmManager::class.java)
    private fun noteId(id: Long) = 1000 + (id % 100_000).toInt()

    private fun pending(ctx: Context, id: Long) = PendingIntent.getBroadcast(
        ctx, noteId(id), Intent(ctx, TripReceiver::class.java).setAction(ACTION_CHECK).putExtra(EXTRA_PLAN, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun scheduleAll(ctx: Context) = _list.value.forEach { schedule(ctx, it) }

    private fun schedule(ctx: Context, p: TripPlan) {
        val am = alarms(ctx) ?: return
        val now = System.currentTimeMillis()
        val pi = pending(ctx, p.id)
        // Saved with less than an hour to go: first look right away.
        val at = if (p.worthTelling(now) && !p.timeToGo(now)) now + 2_000 else p.nextCheck(now)
        if (at == null) { am.cancel(pi); return }
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    /** The alarm went off: look at the drive again, say so if it matters, and set the next look. */
    suspend fun onAlarm(ctx: Context, id: Long) {
        val p = get(id) ?: return
        if (p.started) return
        // No connection, or too slow: go by the last known drive time rather than say nothing.
        val asked = scope.async { runCatching { check(p) }.getOrNull() }
        val fresh = withTimeoutOrNull(8_000) { asked.await() } ?: p
        if (get(id) != p) return // changed or deleted meanwhile
        val now = System.currentTimeMillis()
        val leave = fresh.leaveBy
        if (leave != null && fresh.worthTelling(now)) { notify(ctx, fresh, leave, now); save(ctx, fresh.copy(toldLeave = leave, toldGo = fresh.timeToGo(now))) }
        else save(ctx, fresh)
    }

    fun time(t: Long): String = SimpleDateFormat("h:mm a", Locale.US).format(Date(t))

    /** "9:00 AM", "Tomorrow 9:00 AM", "Sat, Jan 3, 9:00 AM". */
    fun day(t: Long, now: Long = System.currentTimeMillis()): String {
        fun dayOf(x: Long) = Calendar.getInstance().apply { timeInMillis = x }.let { it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR) }
        val tomorrow = Calendar.getInstance().apply { timeInMillis = now; add(Calendar.DAY_OF_YEAR, 1) }.timeInMillis
        return when (dayOf(t)) {
            dayOf(now) -> time(t)
            dayOf(tomorrow) -> "Tomorrow ${time(t)}"
            else -> SimpleDateFormat("EEE, MMM d, h:mm a", Locale.US).format(Date(t))
        }
    }

    private fun notify(ctx: Context, p: TripPlan, leave: Long, now: Long) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Planned trips", NotificationManager.IMPORTANCE_HIGH)
            .apply { description = "When to leave for a trip you planned" })
        val title = when {
            now > leave + MIN -> "Leave now for ${p.to.name}"
            p.timeToGo(now) -> "Time to go · ${p.to.name}"
            else -> "Leave by ${time(leave)} for ${p.to.name}"
        }
        val text = listOfNotNull(
            // Past the leave time: when you'd really get there.
            if (now > leave + p.spareMin * MIN) "There about ${time(p.arrivals(now).last())}" else "To be there by ${time(p.arriveBy)}",
            p.stopsText, "${Math.ceil(p.driveS / 60).toInt()} min driving",
        ).joinToString(" · ")
        fun open(code: Int, cls: Class<*>, go: Boolean) = PendingIntent.getActivity(ctx, noteId(p.id) * 2 + code,
            Intent(ctx, cls).apply { if (go) { action = Commute.ACTION_GO; putExtra(EXTRA_PLAN, p.id) } }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open(0, dev.austin.gamemaps.ui.TripPlannerActivity::class.java, go = false))
            .addAction(0, "Start trip", open(1, MainActivity::class.java, go = true))
            .setAutoCancel(true).setTimeoutAfter((p.arriveBy + KEEP_MS - now).coerceAtLeast(MIN))
            .build()
        try { nm.notify(noteId(p.id), n) } catch (_: SecurityException) {}
    }
}

/** Alarm + reboot hooks for [TripPlans]. */
class TripReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        // Starting the app already set the alarms again; this just wakes it after a restart or update.
        if (intent.action != TripPlans.ACTION_CHECK) return
        val done = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try { TripPlans.onAlarm(app, intent.getLongExtra(TripPlans.EXTRA_PLAN, 0)) } finally { done.finish() }
        }
    }
}
