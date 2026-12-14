package com.darkz94.talktype

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Records the mic continuously (no pauses, no restarts, no beeps) until [stop].
 * Produces a 16 kHz mono WAV, which is what Gemini gets to transcribe.
 */
class AudioRecorder(
    private val onLevel: (Float) -> Unit,
    private val onMaxReached: () -> Unit,
    private val preferredDevice: AudioDeviceInfo? = null,
    private val noiseReduction: Boolean = true,
) {

    companion object {
        const val RATE = 16_000
        const val MAX_SECONDS = 300 // 5 minutes per message
    }

    @Volatile private var running = false
    private var thread: Thread? = null
    private val pcm = ByteArrayOutputStream()

    /** Loudest sample seen. 0 means Android silenced the mic. */
    @Volatile var peak = 0
        private set

    @SuppressLint("MissingPermission") // checked by the caller
    fun start(): Boolean {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return false
        val rec = try {
            AudioRecord(
                // Earphone mics route best through the "communication" source.
                if (preferredDevice != null) MediaRecorder.AudioSource.VOICE_COMMUNICATION
                else MediaRecorder.AudioSource.VOICE_RECOGNITION,
                RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 4
            )
        } catch (e: Exception) {
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return false
        }
        preferredDevice?.let { rec.setPreferredDevice(it) }
        val effects = mutableListOf<android.media.audiofx.AudioEffect>()
        if (noiseReduction) {
            try {
                if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.let { it.enabled = true; effects += it }
                if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(rec.audioSessionId)?.let { it.enabled = true; effects += it }
            } catch (_: Exception) {
            }
        }
        try {
            rec.startRecording()
        } catch (e: Exception) {
            rec.release()
            return false
        }

        synchronized(pcm) { pcm.reset() }
        peak = 0
        running = true
        val main = Handler(Looper.getMainLooper())

        thread = Thread {
            val shorts = ShortArray(minBuf)
            val bytes = ByteArray(minBuf * 2)
            var lastLevelAt = 0L
            while (running) {
                val n = rec.read(shorts, 0, shorts.size)
                if (n < 0) break
                if (n == 0) continue
                var sum = 0.0
                var p = 0
                for (i in 0 until n) {
                    val s = shorts[i].toInt()
                    sum += (s * s).toDouble()
                    val a = abs(s)
                    if (a > p) p = a
                    bytes[2 * i] = (s and 0xff).toByte()
                    bytes[2 * i + 1] = ((s shr 8) and 0xff).toByte()
                }
                val size = synchronized(pcm) {
                    pcm.write(bytes, 0, n * 2)
                    pcm.size()
                }
                if (p > peak) peak = p
                val now = SystemClock.uptimeMillis()
                if (now - lastLevelAt > 60) {
                    lastLevelAt = now
                    val level = (sqrt(sum / n) / 2500.0).toFloat().coerceIn(0f, 1f)
                    main.post { onLevel(level) }
                }
                if (size >= RATE * 2 * MAX_SECONDS) {
                    main.post { onMaxReached() }
                    break
                }
            }
            try {
                rec.stop()
            } catch (_: Exception) {
            }
            effects.forEach { try { it.release() } catch (_: Exception) {} }
            rec.release()
        }.also { it.start() }
        return true
    }

    /** Stops recording and returns the raw 16-bit PCM (use [wavOf] to wrap it). */
    fun stop(): ByteArray {
        running = false
        thread?.join(2000)
        thread = null
        val data = synchronized(pcm) { pcm.toByteArray() }
        return data
    }

    fun cancel() {
        running = false
        thread?.join(1000)
        thread = null
        synchronized(pcm) { pcm.reset() }
    }

    fun wavOf(pcmData: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(pcmData.size + 44)
        fun int(v: Int) { out.write(v and 0xff); out.write((v shr 8) and 0xff); out.write((v shr 16) and 0xff); out.write((v shr 24) and 0xff) }
        fun short(v: Int) { out.write(v and 0xff); out.write((v shr 8) and 0xff) }
        out.write("RIFF".toByteArray())
        int(36 + pcmData.size)
        out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray())
        int(16)          // fmt chunk size
        short(1)         // PCM
        short(1)         // mono
        int(RATE)
        int(RATE * 2)    // byte rate
        short(2)         // block align
        short(16)        // bits per sample
        out.write("data".toByteArray())
        int(pcmData.size)
        out.write(pcmData)
        return out.toByteArray()
    }
}
