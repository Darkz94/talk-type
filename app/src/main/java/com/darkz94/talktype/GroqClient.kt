package com.darkz94.talktype

import org.json.JSONObject
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Error from an online service. [retryable] is false when retrying won't help (bad key, limit reached). */
class ApiException(
    message: String,
    val retryable: Boolean = true,
    /** Set when a free limit was hit: how long to stop using this service (ms). */
    val blockForMs: Long = 0,
) : Exception(message)

object Limits {
    private val pacific = java.time.ZoneId.of("America/Los_Angeles")

    /** Google's free daily quotas reset at midnight Pacific time (10:00 in South Africa). */
    fun msUntilPacificMidnight(): Long {
        val now = java.time.ZonedDateTime.now(pacific)
        val next = now.toLocalDate().plusDays(1).atStartOfDay(pacific)
        return java.time.Duration.between(now, next).toMillis().coerceAtLeast(60_000)
    }

    fun looksDaily(errorBody: String): Boolean {
        val t = errorBody.lowercase()
        return "perday" in t || "per day" in t || "daily" in t || "rpd" in t || "(asd)" in t
    }

    fun localTime(epochMs: Long): String =
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(epochMs))
}

/**
 * Whisper Large v3 speech-to-text on Groq's free tier (key from https://console.groq.com/keys).
 * Writes down exactly what was said; Gemini then does the tone/clean-up.
 */
object GroqClient {

    const val MODEL = "whisper-large-v3"

    /** Blocking – run off the main thread. [prompt] = spelling hints (names, words). */
    fun transcribe(apiKey: String, wav: ByteArray, prompt: String, language: String?): String {
        val boundary = "----TalkType${System.currentTimeMillis()}"
        val conn = URL("https://api.groq.com/openai/v1/audio/transcriptions").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

            conn.outputStream.use { out ->
                fun field(name: String, value: String) {
                    out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
                }
                field("model", MODEL)
                field("response_format", "json")
                field("temperature", "0")
                if (prompt.isNotBlank()) field("prompt", prompt)
                if (!language.isNullOrBlank()) field("language", language)
                writeFile(out, boundary, wav)
                out.write("--$boundary--\r\n".toByteArray())
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw when (code) {
                    429 -> if (Limits.looksDaily(text)) {
                        ApiException("Whisper's free daily limit is used up", retryable = false, blockForMs = 60 * 60_000L)
                    } else {
                        ApiException("Whisper is busy (too many requests a minute)", retryable = false, blockForMs = 60_000L)
                    }
                    400, 401, 403, 404 -> ApiException("check your Groq key (${errorMessage(text)})", retryable = false)
                    413 -> ApiException("recording too long", retryable = false)
                    else -> ApiException("Groq HTTP $code: ${errorMessage(text)}")
                }
            }
            return JSONObject(text).optString("text").trim()
        } finally {
            conn.disconnect()
        }
    }

    private fun writeFile(out: OutputStream, boundary: String, wav: ByteArray) {
        out.write(
            ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n" +
                "Content-Type: audio/wav\r\n\r\n").toByteArray()
        )
        out.write(wav)
        out.write("\r\n".toByteArray())
    }

    private fun errorMessage(text: String): String = try {
        JSONObject(text).getJSONObject("error").getString("message").take(120)
    } catch (e: Exception) {
        text.take(120)
    }
}
