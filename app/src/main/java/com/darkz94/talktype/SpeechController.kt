package com.darkz94.talktype

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Keeps listening until [stop] is called – pauses never end the recording.
 *
 * 1. On Android 13+ we ask for a "segmented session": one long session that reports each
 *    sentence as it goes and only ends when we stop it (if the phone's recogniser supports it).
 * 2. If the recogniser ends anyway (older phones, silence, errors), we quietly start it again
 *    and keep collecting text. Only the stop tap delivers the message.
 * 3. While recording, media/notification/system sounds are muted so the restart beeps are silent.
 */
class SpeechController(private val context: Context, private val listener: Listener) {

    interface Listener {
        fun onLevel(level: Float)
        fun onFinished(text: String)
        fun onFailed(message: String)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var recognizer: SpeechRecognizer? = null

    private val segments = mutableListOf<String>()
    private var partial = ""
    private var active = false
    private var stopping = false
    private var listening = false
    private var hardErrors = 0
    private var networkErrors = 0
    private val mutedStreams = mutableListOf<Int>()

    private val safetyFinish = Runnable { finish() }
    private val restart = Runnable { listenOnce() }

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener.onFailed("Speech recognition isn't available. Install or update the Google app.")
            return
        }
        segments.clear()
        partial = ""
        active = true
        stopping = false
        hardErrors = 0
        networkErrors = 0
        if (Prefs(context).muteBeeps) muteBeeps()
        listenOnce()
    }

    /** The user tapped stop: collect the last bit and deliver everything. */
    fun stop() {
        if (!active || stopping) return
        stopping = true
        handler.removeCallbacks(restart)
        if (!listening) {
            // Between restarts – nothing in flight, finish right away.
            finish()
            return
        }
        try {
            recognizer?.stopListening()
        } catch (_: Exception) {
        }
        handler.postDelayed(safetyFinish, 2500)
    }

    fun cancel() {
        active = false
        stopping = false
        listening = false
        handler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        restoreBeeps(0)
    }

    private fun fullText(): String =
        (segments + listOf(partial)).filter { it.isNotBlank() }.joinToString(" ").trim()

    private fun addSegment(text: String?) {
        val t = text?.trim().orEmpty()
        if (t.isNotEmpty()) segments.add(t)
        partial = ""
    }

    private fun finish() {
        if (!active) return
        handler.removeCallbacks(safetyFinish)
        handler.removeCallbacks(restart)
        val text = fullText()
        active = false
        stopping = false
        listening = false
        destroyRecognizer()
        restoreBeeps(700)
        listener.onFinished(text)
    }

    private fun fail(message: String) {
        if (!active) return
        if (fullText().isNotBlank()) {
            finish()
            return
        }
        handler.removeCallbacks(safetyFinish)
        handler.removeCallbacks(restart)
        active = false
        stopping = false
        listening = false
        destroyRecognizer()
        restoreBeeps(0)
        listener.onFailed(message)
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!active || stopping) return
        handler.removeCallbacks(restart)
        handler.postDelayed(restart, delayMs)
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }

    // ---------- Muting the beeps ----------

    private fun muteBeeps() {
        mutedStreams.clear()
        for (stream in listOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)) {
            try {
                if (!audio.isStreamMute(stream)) {
                    audio.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
                    mutedStreams.add(stream)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun restoreBeeps(delayMs: Long) {
        if (mutedStreams.isEmpty()) return
        val toRestore = mutedStreams.toList()
        mutedStreams.clear()
        // Small delay so the final "stop" beep is still muted.
        handler.postDelayed({
            for (stream in toRestore) {
                try {
                    audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
                } catch (_: Exception) {
                }
            }
        }, delayMs)
    }

    // ---------- Recognition ----------

    /** Private mode / Prefer offline: use the phone's on-device recogniser when it has one. */
    private fun useOnDevice(): Boolean {
        val prefs = Prefs(context)
        return (prefs.privateMode || prefs.preferOffline) && OfflineSpeech.available(context)
    }

    private fun buildIntent(): Intent {
        val prefs = Prefs(context)
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (useOnDevice()) OfflineSpeech.language(prefs) else prefs.speechLanguage)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, prefs.preferOffline || prefs.privateMode)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // Ask for long pauses before a sentence is considered done (many phones ignore this).
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 6000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 6000L)
            if (Build.VERSION.SDK_INT >= 33) {
                // Ask the recogniser to add punctuation and capitals itself.
                putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
                // One long session (up to 10 min) that only ends when we call stopListening().
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 10 * 60 * 1000L)
                putExtra(
                    RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                    RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS
                )
            }
        }
    }

    private fun listenOnce() {
        if (!active || stopping) return
        if (recognizer == null) {
            val r = if (useOnDevice() && Build.VERSION.SDK_INT >= 31) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
            r.setRecognitionListener(callbacks)
            recognizer = r
        }
        try {
            listening = true
            recognizer?.startListening(buildIntent())
        } catch (e: Exception) {
            listening = false
            destroyRecognizer()
            onHardError()
        }
    }

    /** Something went wrong starting/running the recogniser: rebuild it and try again. */
    private fun onHardError() {
        hardErrors++
        if (hardErrors > 12) {
            fail("The microphone keeps stopping. Tap the bubble to try again.")
            return
        }
        destroyRecognizer()
        scheduleRestart(300L + 100L * hardErrors)
    }

    private val callbacks = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}

        override fun onBeginningOfSpeech() {
            hardErrors = 0
            networkErrors = 0
        }

        override fun onRmsChanged(rmsdB: Float) {
            listener.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {}

        override fun onPartialResults(partialResults: Bundle?) {
            val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!p.isNullOrBlank()) partial = p
        }

        // Android 13+ segmented session: one call per sentence, session keeps going.
        override fun onSegmentResults(segmentResults: Bundle) {
            addSegment(segmentResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: partial)
        }

        override fun onEndOfSegmentedSession() {
            listening = false
            if (partial.isNotBlank()) addSegment(partial)
            if (stopping) finish() else scheduleRestart(150)
        }

        override fun onResults(results: Bundle?) {
            listening = false
            val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            addSegment(if (best.isNullOrBlank()) partial else best)
            if (stopping) finish() else scheduleRestart(150)
        }

        override fun onError(error: Int) {
            listening = false
            if (partial.isNotBlank()) addSegment(partial)
            if (stopping) {
                finish()
                return
            }
            when (error) {
                // Just silence – keep listening, the user decides when to stop.
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> scheduleRestart(150)

                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                    fail("Microphone permission needed. Open TalkType to allow it.")

                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                SpeechRecognizer.ERROR_SERVER -> {
                    if (++networkErrors > 3) {
                        fail("No connection for speech. Turn on 'Prefer offline speech' in TalkType.")
                    } else {
                        scheduleRestart(500)
                    }
                }

                // Busy, client error, disconnected, etc. – rebuild and carry on.
                // 12 = language not supported, 13 = language pack not downloaded (Android 12+)
                12, 13 -> fail(
                    if (Prefs(context).preferOffline || Prefs(context).privateMode)
                        "Your phone's offline speech pack isn't downloaded. Download it in your phone's speech settings, or turn off Private mode / Prefer offline."
                    else
                        "Your phone's speech service doesn't support this language. Check Speech language in TalkType."
                )

                else -> onHardError()
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}

