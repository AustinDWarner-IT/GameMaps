package dev.austin.gamemaps.car

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.car.app.CarContext
import androidx.car.app.versioning.CarAppApiLevels
import androidx.car.app.media.CarAudioRecord
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * One spoken phrase in the car -> text.
 *
 * Preferred: the car's own microphone (Android Auto's [CarAudioRecord], car API 5+) streamed into the
 * phone's speech recognizer (Android 13+ can take audio from us instead of its own mic).
 * Otherwise the phone's recognizer listens on its own.
 */
object CarSpeech {
    /** Stop recording after this long even if the recognizer hasn't decided you're done. */
    private const val MAX_LISTEN_MS = 10_000L

    class SpeechException(message: String) : Exception(message)

    fun hasMic(ctx: CarContext) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Null when nothing was understood (silence / no match). Throws [SpeechException] for setup problems. */
    suspend fun listen(ctx: CarContext): String? = withContext(Dispatchers.Main) {
        if (!hasMic(ctx)) throw SpeechException("Allow the microphone for Game Maps on your phone")
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) throw SpeechException("Speech recognition isn't available on this phone")
        if (ctx.carAppApiLevel >= CarAppApiLevels.LEVEL_5 && Build.VERSION.SDK_INT >= 33) {
            listenThroughCar(ctx)
        } else {
            recognize(ctx, baseIntent()) {}
        }
    }

    private fun baseIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)

    @androidx.annotation.RequiresApi(33)
    private suspend fun listenThroughCar(ctx: CarContext): String? {
        // Take audio focus like an assistant would, so music ducks/pauses while you talk.
        val audio = ctx.getSystemService(AudioManager::class.java)
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener { }
            .build()
        audio.requestAudioFocus(focus)

        val record = CarAudioRecord.create(ctx)
        val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
        val stop = AtomicBoolean(false)
        // Car mic -> pipe. Ends on stop, timeout, or when the recognizer closes its end.
        thread(name = "car-mic") {
            val buf = ByteArray(CarAudioRecord.AUDIO_CONTENT_BUFFER_SIZE)
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { out ->
                    record.startRecording()
                    val deadline = SystemClock.elapsedRealtime() + MAX_LISTEN_MS
                    while (!stop.get() && SystemClock.elapsedRealtime() < deadline) {
                        val n = record.read(buf, 0, buf.size)
                        if (n < 0) break
                        if (n > 0) out.write(buf, 0, n)
                    }
                }
            } catch (_: IOException) {
                // Recognizer finished and closed the pipe.
            } catch (_: RuntimeException) {
                // Host refused or dropped the microphone; the recognizer will report an error.
            } finally {
                runCatching { record.stopRecording() }
            }
        }

        val intent = baseIntent()
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readEnd)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, CarAudioRecord.AUDIO_CONTENT_SAMPLING_RATE)
        return recognize(ctx, intent) {
            stop.set(true)
            runCatching { readEnd.close() }
            audio.abandonAudioFocusRequest(focus)
        }
    }

    /** Runs one recognition on the main thread; [cleanup] runs exactly once however it ends. */
    private suspend fun recognize(ctx: CarContext, intent: Intent, cleanup: () -> Unit): String? =
        suspendCancellableCoroutine { cont ->
            val recognizer = SpeechRecognizer.createSpeechRecognizer(ctx)
            val done = AtomicBoolean(false)
            fun finish(result: Result<String?>) {
                if (!done.compareAndSet(false, true)) return
                recognizer.destroy()
                cleanup()
                if (cont.isActive) result.fold({ cont.resume(it) }, { cont.resumeWithException(it) })
            }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    finish(Result.success(best?.takeIf { it.isNotBlank() }))
                }
                override fun onError(error: Int) {
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> finish(Result.success(null))
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                            finish(Result.failure(SpeechException("No connection for voice search")))
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                            finish(Result.failure(SpeechException("Allow the microphone for Game Maps on your phone")))
                        else -> finish(Result.failure(SpeechException("Voice search failed (error $error)")))
                    }
                }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            cont.invokeOnCancellation { Handler(Looper.getMainLooper()).post { finish(Result.success(null)) } }
            recognizer.startListening(intent)
        }
}
