package dev.austin.gamemaps.nav

import android.app.Notification
import android.app.PendingIntent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.LocationListener
import android.location.LocationManager
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Foreground GPS service so location keeps flowing when only the car screen is up.
 * Ref-counted: phone UI and car session each acquire/release.
 */
class LocationService : Service() {
    private val lm by lazy { getSystemService(LocationManager::class.java) }
    private val listener = LocationListener { NavState.onLocation(it) }
    private val scope = MainScope()

    override fun onCreate() {
        super.onCreate()
        try {
            // Android 14+ throws SecurityException here if location isn't granted yet
            // (e.g. car session starts before the phone app was ever opened).
            ServiceCompat.startForeground(
                this, 1, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let(NavState::onLocation)
            // As fast as the GNSS chip will go (100 ms asked; most phones give 1-10 Hz), high accuracy.
            // The motion engine dead-reckons between fixes at 60 fps either way.
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    android.location.LocationRequest.Builder(FIX_INTERVAL_MS)
                        .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY)
                        .setMinUpdateIntervalMillis(FIX_INTERVAL_MS)
                        .setMinUpdateDistanceMeters(0f)
                        .build(),
                    mainExecutor, listener,
                )
            } else {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, FIX_INTERVAL_MS, 0f, listener, Looper.getMainLooper()
                )
            }
            running = true
        } catch (_: SecurityException) {
            stopSelf()
        }
        // Keep the notification in step with the trip: where to, ETA, and an End route button.
        scope.launch {
            combine(NavState.route, NavState.eta) { r, e -> (r != null) to e }.distinctUntilChanged().collect {
                if (running) getSystemService(NotificationManager::class.java).notify(1, buildNotification())
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_END) NavState.clear()
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        lm.removeUpdates(listener)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Navigation", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, packageManager.getLaunchIntentForPackage(packageName), PendingIntent.FLAG_IMMUTABLE,
        )
        val routing = NavState.route.value != null
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (routing) {
            val to = NavState.destinationName?.let { (if (NavState.walking) "Walking to " else "To ") + it } ?: "Navigating"
            b.setContentTitle(to)
                .setContentText(NavState.eta.value ?: "On the way")
                .addAction(0, "End route", PendingIntent.getService(
                    this, 1, Intent(this, LocationService::class.java).setAction(ACTION_END), PendingIntent.FLAG_IMMUTABLE,
                ))
        } else {
            b.setContentTitle("Game Maps").setContentText("GPS active")
        }
        return b.build()
    }

    companion object {
        private const val CHANNEL = "nav"
        private const val FIX_INTERVAL_MS = 100L
        private const val ACTION_END = "dev.austin.gamemaps.END_ROUTE"
        private var clients = 0
        @Volatile private var running = false

        @Synchronized
        fun acquire(ctx: Context) {
            clients++
            val granted = ContextCompat.checkSelfPermission(
                ctx, android.Manifest.permission.ACCESS_FINE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            // Starting a location FGS without permission crashes on Android 14+.
            if (granted && !running) {
                try {
                    ContextCompat.startForegroundService(ctx, Intent(ctx, LocationService::class.java))
                } catch (_: Exception) {
                    // Background-start restrictions: open the phone app once to kick it off.
                }
            }
        }

        private var navHeld = false

        /**
         * A route being driven keeps the service (and its notification) up even with the phone
         * screen off and no car. When the route ends or you arrive it lets go, and the service
         * stops unless the phone app or the car still needs GPS.
         */
        @Synchronized
        fun setNavigating(ctx: Context, on: Boolean) {
            if (on == navHeld) return
            navHeld = on
            if (on) acquire(ctx) else release(ctx)
        }

        @Synchronized
        fun release(ctx: Context) {
            clients = (clients - 1).coerceAtLeast(0)
            if (clients == 0) ctx.stopService(Intent(ctx, LocationService::class.java))
        }
    }
}
