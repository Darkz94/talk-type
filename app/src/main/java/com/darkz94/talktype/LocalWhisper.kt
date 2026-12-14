package com.darkz94.talktype

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Whisper running on the phone itself (whisper.cpp). Nothing leaves the phone, no keys, no limits.
 * The speech model is downloaded once from the official whisper.cpp model page.
 */
object LocalWhisper {

    data class Model(val id: String, val label: String, val file: String, val sizeMb: Int, val note: String)

    val MODELS = listOf(
        Model("tiny", "Fast", "ggml-tiny.en-q5_1.bin", 31, "Quickest, misses more words"),
        Model("base", "Balanced", "ggml-base.en-q5_1.bin", 57, "Recommended: good accuracy, a few seconds per message"),
        Model("small", "Accurate", "ggml-small.en-q5_1.bin", 181, "Closest to online Whisper, slower and uses more battery"),
    )

    private const val BASE_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"

    // ---------- Native library ----------

    private val libraryLoaded: Boolean by lazy {
        try {
            System.loadLibrary("talktype_whisper")
            true
        } catch (e: Throwable) {
            false
        }
    }

    private external fun nativeInit(modelPath: String): Long
    private external fun nativeFree(handle: Long)
    private external fun nativeTranscribe(
        handle: Long, samples: FloatArray, language: String, prompt: String, threads: Int,
    ): ByteArray?

    private var handle = 0L
    private var handlePath = ""

    // ---------- Models on disk ----------

    private fun dir(context: Context) = File(context.filesDir, "models").apply { mkdirs() }

    fun file(context: Context, m: Model) = File(dir(context), m.file)

    fun isDownloaded(context: Context, m: Model) = file(context, m).let { it.exists() && it.length() > 5_000_000 }

    fun byId(id: String) = MODELS.firstOrNull { it.id == id }

    /** The chosen model, if it's on the phone. */
    fun ready(context: Context, prefs: Prefs): Model? =
        byId(prefs.localModel)?.takeIf { isDownloaded(context, it) }
            ?: MODELS.firstOrNull { isDownloaded(context, it) }

    @Synchronized
    fun delete(context: Context, m: Model) {
        if (handlePath == file(context, m).path) release()
        file(context, m).delete()
    }

    @Synchronized
    private fun release() {
        if (handle != 0L) nativeFree(handle)
        handle = 0L
        handlePath = ""
    }

    // ---------- Download (keeps going if you leave the settings screen) ----------

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status

    val isDownloading: Boolean get() = downloadJob?.isActive == true

    fun download(context: Context, m: Model, prefs: Prefs) {
        if (isDownloading) return
        val app = context.applicationContext
        downloadJob = scope.launch {
            val target = file(app, m)
            val part = File(target.path + ".part")
            try {
                _status.value = "Downloading ${m.label} (${m.sizeMb} MB)… 0%"
                val conn = (URL(BASE_URL + m.file).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 20_000
                    readTimeout = 60_000
                }
                try {
                    if (conn.responseCode !in 200..299) throw Exception("HTTP ${conn.responseCode}")
                    val total = conn.contentLengthLong
                    var done = 0L
                    var lastPct = -1
                    conn.inputStream.use { input ->
                        part.outputStream().use { out ->
                            val buf = ByteArray(256 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                val pct = if (total > 0) (done * 100 / total).toInt() else -1
                                if (pct != lastPct) {
                                    lastPct = pct
                                    _status.value = "Downloading ${m.label} (${m.sizeMb} MB)… " +
                                        if (pct >= 0) "$pct%" else "${done / 1_000_000} MB"
                                }
                            }
                        }
                    }
                    if (total > 0 && part.length() != total) throw Exception("download was incomplete")
                } finally {
                    conn.disconnect()
                }
                if (part.length() < 5_000_000) throw Exception("the file looks wrong")
                synchronized(this@LocalWhisper) {
                    if (handlePath == target.path) release()
                    target.delete()
                    part.renameTo(target)
                }
                prefs.localModel = m.id
                _status.value = "${m.label} model ready ✓"
            } catch (e: Exception) {
                part.delete()
                _status.value = "Download failed: ${e.message}. Check your connection and try again."
            }
        }
    }

    // ---------- Transcription ----------

    /** Turns 16 kHz 16-bit mono PCM into text. Blocking and CPU-heavy – call off the main thread. */
    @Synchronized
    fun transcribe(context: Context, prefs: Prefs, pcm: ByteArray, prompt: String): String {
        val m = ready(context, prefs) ?: throw Exception("No on-phone Whisper model downloaded yet")
        if (!libraryLoaded) throw Exception("On-phone Whisper isn't supported on this phone")
        val path = file(context, m).path
        if (handle == 0L || handlePath != path) {
            release()
            handle = nativeInit(path)
            if (handle == 0L) throw Exception("Couldn't load the ${m.label} model – delete and download it again")
            handlePath = path
        }
        val n = pcm.size / 2
        val samples = FloatArray(n) { i ->
            val lo = pcm[2 * i].toInt() and 0xff
            val hi = pcm[2 * i + 1].toInt()
            ((hi shl 8) or lo) / 32768f
        }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val bytes = nativeTranscribe(handle, samples, "en", prompt.take(200), threads)
            ?: throw Exception("On-phone Whisper couldn't process the recording")
        return String(bytes, Charsets.UTF_8)
            .replace(Regex("\\[[A-Z_ ]+]|\\((?:music|silence|inaudible|noise)\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
