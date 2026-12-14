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

    /** Free text model used as a backup clean-up when Gemini's limit is used up. */
    const val CHAT_MODEL = "openai/gpt-oss-120b"
    private const val CHAT_MODEL_ALT = "llama-3.3-70b-versatile"

    /** Blocking – run off the main thread. [prompt] = spelling hints (names, words). */
    fun transcribe(apiKey: String, audio: Audio, prompt: String, language: String?): String {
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
                writeFile(out, boundary, audio)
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

    /** Text clean-up with Groq's free chat model. Blocking – run off the main thread. */
    fun chat(apiKey: String, system: String, user: String): String = try {
        chatWith(apiKey, CHAT_MODEL, system, user)
    } catch (e: ApiException) {
        // If that model is ever retired, try the other one.
        if (e.blockForMs == 0L && !e.retryable) chatWith(apiKey, CHAT_MODEL_ALT, system, user) else throw e
    }

    private fun chatWith(apiKey: String, model: String, system: String, user: String): String {
        val conn = URL("https://api.groq.com/openai/v1/chat/completions").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val body = org.json.JSONObject()
                .put("model", model)
                .put("temperature", 0.3)
                .put(
                    "messages",
                    org.json.JSONArray()
                        .put(org.json.JSONObject().put("role", "system").put("content", system))
                        .put(org.json.JSONObject().put("role", "user").put("content", user))
                )
            if (model.startsWith("openai/")) body.put("reasoning_effort", "low")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw when (code) {
                    429 -> ApiException("Groq AI limit reached", retryable = false,
                        blockForMs = if (Limits.looksDaily(text)) 60 * 60_000L else 60_000L)
                    400, 401, 403, 404 -> ApiException("Groq AI: ${errorMessage(text)}", retryable = false)
                    else -> ApiException("Groq AI HTTP $code")
                }
            }
            return JSONObject(text).getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content").trim()
        } finally {
            conn.disconnect()
        }
    }

    private fun writeFile(out: OutputStream, boundary: String, audio: Audio) {
        out.write(
            ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${audio.fileName}\"\r\n" +
                "Content-Type: ${audio.mime}\r\n\r\n").toByteArray()
        )
        out.write(audio.bytes)
        out.write("\r\n".toByteArray())
    }

    private fun errorMessage(text: String): String = try {
        JSONObject(text).getJSONObject("error").getString("message").take(120)
    } catch (e: Exception) {
        text.take(120)
    }
}
