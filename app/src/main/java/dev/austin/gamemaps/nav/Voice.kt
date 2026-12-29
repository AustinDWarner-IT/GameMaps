package dev.austin.gamemaps.nav

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dev.austin.gamemaps.settings.Settings
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.max

/**
 * Spoken turn prompts. Each step gets up to three callouts:
 * when it first appears ("In 2.3 miles, turn left onto Main St"),
 * on approach ("In a quarter mile, ..."), and right at the turn ("Turn left onto Main St").
 * Ducks music via transient audio focus, so it plays nicely over Android Auto media.
 */
object Voice : TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private var ready = false
    private lateinit var audio: AudioManager

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs)
        .build()

    private var lastText: String? = null
    /** 0 = first callout done, 1 = approach callout done, 2 = "now" callout done. */
    private var stage = 0

    fun init(ctx: Context) {
        audio = ctx.getSystemService(AudioManager::class.java)
        tts = TextToSpeech(ctx.applicationContext, this)
        val scope = MainScope()
        scope.launch {
            NavState.instruction.combine(NavState.distanceToNext) { t, d -> t to d }
                .collect { (t, d) -> onProgress(t, d) }
        }
        scope.launch { NavState.alerts.collect { say(it) } }
    }

    override fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) return
        t.language = Locale.US
        t.setAudioAttributes(attrs)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { audio.abandonAudioFocusRequest(focus) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { audio.abandonAudioFocusRequest(focus) }
        })
        ready = true
    }

    private fun onProgress(text: String?, d: Double?) {
        if (text == null) { lastText = null; return }
        val spoken = Signals.phrase(text, NavState.turnAt.value) // "At the light, turn left..."
        val speed = NavState.location.value?.speed?.toDouble() ?: 0.0
        val nowM = max(60.0, speed * 5)    // ~5 s before the turn
        val nearM = max(400.0, speed * 20) // ~20 s before the turn

        if (text != lastText) {
            lastText = text
            stage = when {
                d == null || d < nowM -> 2
                d < nearM -> 1
                else -> 0
            }
            say(if (d != null && d >= nowM) "In ${spokenDistance(d)}, $spoken" else spoken)
            return
        }
        if (d == null) return
        if (stage == 0 && d < nearM) {
            stage = 1
            say("In ${spokenDistance(d)}, $spoken")
        } else if (stage <= 1 && d < nowM) {
            stage = 2
            say(spoken)
        }
    }

    private var lastSaid = ""
    private var lastSaidMs = 0L

    fun say(text: String) {
        val t = tts ?: return
        if (!ready || !Settings.voice.value) return
        // "Arrived at …" comes both as the instruction and as a banner: don't cut it off to repeat it.
        val now = android.os.SystemClock.elapsedRealtime()
        if (text == lastSaid && now - lastSaidMs < 3_000) return
        lastSaid = text; lastSaidMs = now
        audio.requestAudioFocus(focus)
        t.speak(text.replace("…", ""), TextToSpeech.QUEUE_FLUSH, null, "nav")
    }
}
