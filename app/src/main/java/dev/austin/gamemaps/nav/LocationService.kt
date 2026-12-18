package dev.austin.gamemaps.nav

import android.app.Notification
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

/**
 * Foreground GPS service so location keeps flowing when only the car screen is up.
 * Ref-counted: phone UI and car session each acquire/release.
 */
class LocationService : Service() {
    private val lm by lazy { getSystemService(LocationManager::class.java) }
    private val listener = LocationListener { NavState.onLocation(it) }

    override fun onCreate() {
        super.onCreate()
        try {
            // Android 14+ throws SecurityException here if location isn't granted yet
            // (e.g. car session starts before the phone app was ever opened).
            ServiceCompat.startForeground(
                this, 1, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let(NavState::onLocation)
            lm.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper()
            )
            running = true
        } catch (_: SecurityException) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        running = false
        lm.removeUpdates(listener)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Navigation", NotificationManager.IMPORTANCE_LOW)
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Game Maps")
            .setContentText("GPS active")
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "nav"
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

        @Synchronized
        fun release(ctx: Context) {
            clients = (clients - 1).coerceAtLeast(0)
            if (clients == 0) ctx.stopService(Intent(ctx, LocationService::class.java))
        }
    }
}
