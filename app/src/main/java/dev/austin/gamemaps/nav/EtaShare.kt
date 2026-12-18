package dev.austin.gamemaps.nav

import android.Manifest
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

    /** Sends right away (needs SEND_SMS). Returns false if it couldn't. */
    fun send(ctx: Context, text: String, number: String? = Places.etaNumber): Boolean {
        if (number.isNullOrBlank() || !canSendDirectly(ctx)) return false
        return runCatching {
            val sms = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java)
            else @Suppress("DEPRECATION") SmsManager.getDefault()
            sms.sendMultipartTextMessage(number, null, sms.divideMessage(text), null, null)
        }.isSuccess
    }

    /** Opens the Messages app with the text filled in (no permission needed; you hit send). */
    fun compose(ctx: Context, text: String, number: String? = Places.etaNumber) {
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number.orEmpty())}"))
            .putExtra("sms_body", text).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }
}
