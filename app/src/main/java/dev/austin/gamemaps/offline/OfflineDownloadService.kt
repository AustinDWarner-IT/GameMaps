package dev.austin.gamemaps.offline

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps a map download going (with a progress notification) when you leave the app. */
class OfflineDownloadService : Service() {
    private val scope = MainScope()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (android.os.Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, ID, notification(), type)
        if (intent?.action == ACTION_CANCEL) OfflineMaps.cancel()
        scope.launch {
            val nm = getSystemService(NotificationManager::class.java)
            while (OfflineMaps.progress.value != null) { nm.notify(ID, notification()); delay(1000) }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android's daily limit for downloads ran out: stop cleanly, keeping what's there. */
    override fun onTimeout(startId: Int, fgsType: Int) { OfflineMaps.cancel(); stopSelf() }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun notification() = OfflineMaps.progress.value.let { p ->
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Map downloads", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, dev.austin.gamemaps.ui.OfflineActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, OfflineDownloadService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE)
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Saving ${p?.area?.name ?: "map"}")
            .setProgress(p?.total ?: 0, p?.done ?: 0, p == null)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    companion object {
        private const val CHANNEL = "offline"
        private const val ID = 7
        private const val ACTION_CANCEL = "cancel"

        fun start(ctx: Context) {
            // Only ever started from the screen; if Android still refuses, the download runs while the app is open.
            runCatching { ctx.startForegroundService(Intent(ctx, OfflineDownloadService::class.java)) }
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, OfflineDownloadService::class.java)) }
    }
}
