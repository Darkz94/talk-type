package com.darkz94.talktype

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A recording ready to send. [bytes] may be compressed; [wav] is always kept as a fallback. */
class Audio(val bytes: ByteArray, val mime: String, val fileName: String, val wav: ByteArray) {
    val isCompressed: Boolean get() = bytes !== wav
    fun uncompressed() = Audio(wav, "audio/wav", "audio.wav", wav)
}

object AudioTools {

    private const val RATE = AudioRecorder.RATE
    private const val FRAME = RATE / 50 // 20 ms

    /**
     * Cuts silence at the start and end, and shortens long pauses in the middle.
     * Quiet speech is kept: the threshold adapts to the background noise level.
     */
    fun trimSilence(pcm: ByteArray): ByteArray {
        val samples = pcm.size / 2
        val frames = samples / FRAME
        if (frames < 10) return pcm

        val rms = DoubleArray(frames)
        for (f in 0 until frames) {
            var sum = 0.0
            val base = f * FRAME * 2
            for (i in 0 until FRAME) {
                val lo = pcm[base + 2 * i].toInt() and 0xff
                val hi = pcm[base + 2 * i + 1].toInt()
                val s = (hi shl 8) or lo
                sum += (s * s).toDouble()
            }
            rms[f] = sqrt(sum / FRAME)
        }
        val sorted = rms.sortedArray()
        val noise = sorted[(frames * 0.15).toInt()]
        val threshold = max(250.0, noise * 2.5)
        val voiced = BooleanArray(frames) { rms[it] > threshold }

        val first = voiced.indexOfFirst { it }
        val last = voiced.indexOfLast { it }
        if (first < 0) return ByteArray(0) // nothing above the noise: no speech

        val pad = 10        // keep 200 ms around speech
        val maxPause = 40   // pauses longer than 800 ms…
        val keepPause = 25  // …are shortened to 500 ms
        val start = max(0, first - pad)
        val end = min(frames - 1, last + pad)

        val out = java.io.ByteArrayOutputStream(pcm.size)
        var f = start
        while (f <= end) {
            if (!voiced[f]) {
                var run = f
                while (run <= end && !voiced[run]) run++
                val len = run - f
                val keep = if (len > maxPause) keepPause else len
                // keep the first and last part of the pause so words aren't clipped
                val head = keep / 2
                val tail = keep - head
                out.write(pcm, f * FRAME * 2, head * FRAME * 2)
                out.write(pcm, (run - tail) * FRAME * 2, tail * FRAME * 2)
                f = run
            } else {
                out.write(pcm, f * FRAME * 2, FRAME * 2)
                f++
            }
        }
        return out.toByteArray()
    }

    /** Builds the audio to send: compressed Opus/OGG when possible (≈10× smaller), else WAV. */
    fun prepare(pcm: ByteArray, wav: ByteArray, cacheDir: File, compress: Boolean): Audio {
        if (compress && Build.VERSION.SDK_INT >= 29) {
            val ogg = try {
                opusOgg(pcm, cacheDir)
            } catch (e: Throwable) {
                null
            }
            if (ogg != null) return Audio(ogg, "audio/ogg", "audio.ogg", wav)
        }
        return Audio(wav, "audio/wav", "audio.wav", wav)
    }

    private fun opusOgg(pcm: ByteArray, cacheDir: File): ByteArray? {
        if (Build.VERSION.SDK_INT < 29) return null
        val file = File.createTempFile("talktype", ".ogg", cacheDir)
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        var muxer: MediaMuxer? = null
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, 1).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, 24_000)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)

            val info = MediaCodec.BufferInfo()
            var track = -1
            var muxing = false
            var inOffset = 0
            var inputDone = false
            var outputDone = false
            var guard = 0

            while (!outputDone && guard++ < 200_000) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx) ?: return null
                        buf.clear()
                        var n = min(buf.remaining(), pcm.size - inOffset)
                        n -= n % 2
                        val pts = (inOffset / 2).toLong() * 1_000_000L / RATE
                        if (n <= 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            buf.put(pcm, inOffset, n)
                            codec.queueInputBuffer(inIdx, 0, n, pts, 0)
                            inOffset += n
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxing = true
                    }
                    outIdx >= 0 -> {
                        val ob = codec.getOutputBuffer(outIdx)
                        val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (ob != null && info.size > 0 && muxing && !isConfig) {
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            muxer.writeSampleData(track, ob, info)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            if (!outputDone || !muxing) return null
            muxer.stop()
            muxer.release()
            muxer = null
            val bytes = file.readBytes()
            return if (bytes.size > 200) bytes else null
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            try { muxer?.release() } catch (_: Exception) {}
            file.delete()
        }
    }
}
