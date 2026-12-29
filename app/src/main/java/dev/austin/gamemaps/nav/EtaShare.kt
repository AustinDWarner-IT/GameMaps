package dev.austin.gamemaps.nav

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** "I'll be there at…" texts to the contact picked in Saved places. */
object EtaShare {
    fun hasContact() = !Places.etaNumber.isNullOrBlank()

    /** Text with where you're going, arrival time, minutes and distance left. */
    fun message(): String {
        val t = NavState.liveTrip() ?: return "On my way!"
        val at = SimpleDateFormat("h:mm a", Locale.US).format(Date(t.arrivalEpochMs))
        val mins = Math.round(t.remainingS / 60.0).toInt().coerceAtLeast(1)
        val where = t.destination?.let { " to $it" } ?: ""
        val stop = if (t.stops.isNotEmpty()) " (making a quick stop first)" else ""
        return "On my way$where 🚗 Should be there around $at — $mins min, ${formatDistance(t.remainingM)} away$stop."
    }

    fun canSendDirectly(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    /**
     * Sends right away (needs SEND_SMS) and reports back whether the carrier took it.
     * [done] runs on the main thread with null on success or a short reason on failure.
     * Returns false (and never calls [done]) if it couldn't even try.
     */
    fun send(ctx: Context, text: String, number: String? = Places.etaNumber, done: (String?) -> Unit = {}): Boolean {
        if (number.isNullOrBlank() || !canSendDirectly(ctx)) return false
        val app = ctx.applicationContext
        val action = "dev.austin.gamemaps.SMS_SENT." + System.nanoTime()
        val main = Handler(Looper.getMainLooper())
        return runCatching {
            val sms = if (Build.VERSION.SDK_INT >= 31) app.getSystemService(SmsManager::class.java)
            else @Suppress("DEPRECATION") SmsManager.getDefault()
            val parts = sms.divideMessage(text)
            var waiting = parts.size
            var failure: String? = null
            var finished = false
            lateinit var receiver: BroadcastReceiver
            fun finish(reason: String?) {
                if (finished) return
                finished = true
                runCatching { app.unregisterReceiver(receiver) }
                done(reason)
            }
            receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    if (resultCode != Activity.RESULT_OK && failure == null) failure = reason(resultCode)
                    if (--waiting <= 0) finish(failure)
                }
            }
            ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            val sent = ArrayList(parts.indices.map { n ->
                PendingIntent.getBroadcast(app, n, Intent(action).setPackage(app.packageName),
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE)
            })
            // No answer from the phone's radio in 30 s: say so rather than pretending it went.
            main.postDelayed({ finish("No confirmation from your carrier") }, 30_000)
            sms.sendMultipartTextMessage(number, null, parts, sent, null)
        }.onFailure { main.post { done(it.message ?: "Android refused to send") } }.isSuccess
    }

    private fun reason(code: Int) = when (code) {
        SmsManager.RESULT_ERROR_NO_SERVICE, SmsManager.RESULT_ERROR_RADIO_OFF -> "No cell service"
        SmsManager.RESULT_ERROR_NULL_PDU -> "Message couldn't be built"
        SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "Android's texting limit was hit"
        SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED, SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED -> "Number not allowed"
        else -> "Your phone or carrier blocked it (code $code)"
    }

    /** Opens the Messages app with the text filled in (no permission needed; you hit send). */
    fun compose(ctx: Context, text: String, number: String? = Places.etaNumber) {
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number.orEmpty())}"))
            .putExtra("sms_body", text).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }
}
