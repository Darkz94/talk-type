package com.darkz94.talktype

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Keeps listening until [stop] is called. Android's recogniser ends after a pause,
 * so each time a segment finishes we save its text and start a new one.
 */
class SpeechController(private val context: Context, private val listener: Listener) {

    interface Listener {
        fun onLevel(level: Float)
        fun onFinished(text: String)
        fun onFailed(message: String)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private val segments = mutableListOf<String>()
    private var partial = ""
    private var active = false
    private var stopping = false
    private var busyRetries = 0

    private val safetyFinish = Runnable { finish() }

    val isActive: Boolean get() = active

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener.onFailed("Speech recognition isn't available. Install or update the Google app.")
            return
        }
        segments.clear()
        partial = ""
        active = true
        stopping = false
        busyRetries = 0
        listenOnce()
    }

    /** Stop listening and deliver everything said so far. */
    fun stop() {
        if (!active || stopping) return
        stopping = true
        try {
            recognizer?.stopListening()
        } catch (_: Exception) {
        }
        handler.postDelayed(safetyFinish, 2500)
    }

    fun cancel() {
        active = false
        stopping = false
        handler.removeCallbacksAndMessages(null)
        destroyRecognizer()
    }

    private fun fullText(): String =
        (segments + listOf(partial)).filter { it.isNotBlank() }.joinToString(" ").trim()

    private fun finish() {
        if (!active) return
        handler.removeCallbacks(safetyFinish)
        val text = fullText()
        active = false
        stopping = false
        destroyRecognizer()
        listener.onFinished(text)
    }

    private fun fail(message: String) {
        if (!active) return
        if (fullText().isNotBlank()) {
            finish()
            return
        }
        active = false
        stopping = false
        handler.removeCallbacks(safetyFinish)
        destroyRecognizer()
        listener.onFailed(message)
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }

    private fun listenOnce() {
        if (!active) return
        destroyRecognizer()
        val prefs = Prefs(context)
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                busyRetries = 0
            }

            override fun onBeginningOfSpeech() {}

            override fun onRmsChanged(rmsdB: Float) {
                listener.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {}

            override fun onPartialResults(partialResults: Bundle?) {
                val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!p.isNullOrBlank()) partial = p
            }

            override fun onResults(results: Bundle?) {
                val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!best.isNullOrBlank()) segments.add(best.trim()) else if (partial.isNotBlank()) segments.add(partial)
                partial = ""
                if (stopping) finish() else listenOnce()
            }

            override fun onError(error: Int) {
                if (partial.isNotBlank()) {
                    segments.add(partial)
                    partial = ""
                }
                if (stopping) {
                    finish()
                    return
                }
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> listenOnce()

                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_CLIENT -> {
                        if (busyRetries++ < 3) handler.postDelayed({ listenOnce() }, 300)
                        else fail("Speech recogniser is busy. Try again.")
                    }

                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        fail("Microphone permission needed. Open TalkType to allow it.")

                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER ->
                        fail("No connection for speech. Turn on 'Prefer offline speech' in TalkType.")

                    else -> fail("Speech error ($error). Try again.")
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, prefs.speechLanguage)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, prefs.preferOffline)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
        try {
            r.startListening(intent)
        } catch (e: Exception) {
            fail("Couldn't start the microphone: ${e.message}")
        }
    }
}
