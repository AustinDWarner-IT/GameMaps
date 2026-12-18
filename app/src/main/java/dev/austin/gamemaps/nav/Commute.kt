package dev.austin.gamemaps.nav

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.austin.gamemaps.MainActivity
import dev.austin.gamemaps.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Commute heads-up: a notification before you need to leave for Work ("Work: 23 min · leave by
 * 8:10 AM"), a nudge when it's time to go, and one for the drive home. Drive times come from the
 * router with live traffic (TomTom key), measured Home -> Work and Work -> Home.
 */
object Commute {
    const val ACTION_MORNING = "dev.austin.gamemaps.COMMUTE_MORNING"
    const val ACTION_LEAVE = "dev.austin.gamemaps.COMMUTE_LEAVE"
    const val ACTION_EVENING = "dev.austin.gamemaps.COMMUTE_EVENING"

    /** Opens the app and shows routes to [EXTRA_PLACE] ("work" / "home"). */
    const val ACTION_GO = "dev.austin.gamemaps.GO"
    const val EXTRA_PLACE = "place"

    private const val CHANNEL = "commute"
    /** First heads-up comes this long before you need to walk out the door. */
    private const val LEAD_MIN = 25

    private lateinit var prefs: SharedPreferences

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("commute", Context.MODE_PRIVATE)
    }

    /** Minutes after midnight you want to be at work. */
    var arriveBy: Int
        get() = prefs.getInt("arrive_by", 9 * 60)
        set(v) = prefs.edit().putInt("arrive_by", v).apply()

    /** Minutes after midnight you usually leave work. */
    var leaveAt: Int
        get() = prefs.getInt("leave_at", 17 * 60)
        set(v) = prefs.edit().putInt("leave_at", v).apply()

    /** Work days as [Calendar.DAY_OF_WEEK] values. */
    var days: Set<Int>
        get() = (prefs.getString("days", null) ?: "23456").mapNotNull { it.digitToIntOrNull() }.toSet()
        set(v) = prefs.edit().putString("days", v.sorted().joinToString("")).apply()

    /** How long the drive to work took last time we checked (sets when the first heads-up comes). */
    private var typicalMin: Int
        get() = prefs.getInt("typical_min", 30)
        set(v) = prefs.edit().putInt("typical_min", v).apply()

    fun formatTime(minOfDay: Int): String {
        val c = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, minOfDay / 60); set(Calendar.MINUTE, minOfDay % 60) }
        return SimpleDateFormat("h:mm a", Locale.US).format(c.time)
    }

    /** When the morning heads-up shows, as minutes after midnight. */
    fun morningCheckAt(): Int = (arriveBy - typicalMin - LEAD_MIN).coerceAtLeast(0)

    // --- Scheduling ---------------------------------------------------------------------------

    /** (Re)arm the alarms for the next work day. Safe to call any time. */
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        arm(ctx, am, ACTION_MORNING, if (Settings.commuteMorning.value) next(morningCheckAt()) else null)
        arm(ctx, am, ACTION_EVENING, if (Settings.commuteEvening.value) next(leaveAt) else null)
    }

    private fun pending(ctx: Context, action: String) = PendingIntent.getBroadcast(
        ctx, action.hashCode(), Intent(ctx, CommuteReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun arm(ctx: Context, am: AlarmManager, action: String, at: Long?) {
        val pi = pending(ctx, action)
        if (at == null) am.cancel(pi)
        // Inexact (no special permission needed), but allowed to fire while the phone dozes overnight.
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    /** Next time it's [minOfDay] on a work day, at least a minute from now. */
    private fun next(minOfDay: Int): Long? {
        val on = days
        if (on.isEmpty()) return null
        val now = System.currentTimeMillis()
        val c = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, minOfDay / 60); set(Calendar.MINUTE, minOfDay % 60)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        repeat(8) {
            if (c.timeInMillis > now + 60_000 && c.get(Calendar.DAY_OF_WEEK) in on) return c.timeInMillis
            c.add(Calendar.DAY_OF_YEAR, 1)
        }
        return null
    }

    private fun today(minOfDay: Int): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, minOfDay / 60); set(Calendar.MINUTE, minOfDay % 60)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    // --- The heads-up itself ------------------------------------------------------------------

    /**
     * Work out the drive and post the notification. [force] skips the day/toggle checks (Preview).
     * Returns a line saying what happened, for the Options screen.
     */
    suspend fun fire(ctx: Context, action: String, force: Boolean = false): String {
        val evening = action == ACTION_EVENING
        if (!force) {
            val enabled = if (evening) Settings.commuteEvening.value else Settings.commuteMorning.value
            if (!enabled || Calendar.getInstance().get(Calendar.DAY_OF_WEEK) !in days) return "Off today"
        }
        val home = Places.home.value; val work = Places.work.value
        if (home == null || work == null) return "Set Home and Work in Saved places first"
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return "Allow notifications for Game Maps first"

        val from = if (evening) work else home
        val to = if (evening) home else work
        val route = try { RouteClient.route(from.point, to.point) } catch (_: Exception) { return "Couldn't check the drive (no connection?)" }
        val mins = Math.ceil(route.durationS / 60.0).toInt().coerceAtLeast(1)
        val delay = Math.round(route.trafficDelayS / 60.0).toInt()
        val traffic = when {
            !RouteClient.hasTraffic -> "Typical drive time"
            delay >= 2 -> "+$delay min traffic right now"
            else -> "Roads are clear"
        }
        val via = route.via?.let { " · via $it" }.orEmpty()
        val fmt = SimpleDateFormat("h:mm a", Locale.US)
        val now = System.currentTimeMillis()

        val title: String; val text: String
        when (action) {
            ACTION_EVENING -> {
                title = "Home: $mins min"
                text = "$traffic · there about ${fmt.format(Date(now + mins * 60_000L))}$via"
            }
            ACTION_LEAVE -> {
                title = "Time to go · Work is $mins min away"
                text = "$traffic · there about ${fmt.format(Date(now + mins * 60_000L))}$via"
            }
            else -> {
                typicalMin = mins
                val leaveBy = today(arriveBy) - mins * 60_000L
                title = if (leaveBy > now) "Work: $mins min · leave by ${fmt.format(Date(leaveBy))}"
                else "Work: $mins min · leave now"
                text = "$traffic · to be there by ${formatTime(arriveBy)}$via"
                // Nudge again when it's actually time to walk out (traffic may have changed).
                if (!force && leaveBy - 5 * 60_000L > now + 3 * 60_000L) {
                    ctx.getSystemService(AlarmManager::class.java)
                        ?.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, leaveBy - 5 * 60_000L, pending(ctx, ACTION_LEAVE))
                }
            }
        }
        notify(ctx, if (evening) "home" else "work", title, text)
        return "Sent: $title"
    }

    private fun notify(ctx: Context, place: String, title: String, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Commute heads-up", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Drive time to Work and Home, and when to leave" }
        )
        val go = PendingIntent.getActivity(
            ctx, place.hashCode(),
            Intent(ctx, MainActivity::class.java).setAction(ACTION_GO).putExtra(EXTRA_PLACE, place)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(go)
            .addAction(0, "Show routes", go)
            .setAutoCancel(true)
            .setTimeoutAfter(2 * 60 * 60_000L)   // stale after a couple of hours
            .build()
        try { nm.notify(if (place == "home") 21 else 20, n) } catch (_: SecurityException) {}
    }
}

/** Alarm + reboot hooks for [Commute]. */
class CommuteReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        when (val action = intent.action) {
            Commute.ACTION_MORNING, Commute.ACTION_LEAVE, Commute.ACTION_EVENING -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.Main).launch {
                    try {
                        withTimeoutOrNull(9_000) { Commute.fire(app, action) }
                    } finally {
                        Commute.schedule(app)   // arm the next work day
                        pending.finish()
                    }
                }
            }
            // Alarms don't survive a reboot or an app update.
            else -> Commute.schedule(app)
        }
    }
}
