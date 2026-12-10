package com.darkz94.talktype

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Minimal client for the Gemini API's free tier (key from https://aistudio.google.com/apikey). */
object GeminiClient {

    /** Text in, text out. Blocking – run off the main thread. */
    fun generate(apiKey: String, model: String, system: String, user: String): String =
        call(apiKey, model, system, JSONArray().put(JSONObject().put("text", user)), readTimeoutMs = 20_000)

    /** Audio (WAV) + instruction in, text out. Blocking – run off the main thread. */
    fun generateFromAudio(apiKey: String, model: String, system: String, instruction: String, wav: ByteArray): String {
        val audioPart = JSONObject().put(
            "inlineData",
            JSONObject()
                .put("mimeType", "audio/wav")
                .put("data", Base64.encodeToString(wav, Base64.NO_WRAP))
        )
        val parts = JSONArray().put(audioPart).put(JSONObject().put("text", instruction))
        return call(apiKey, model, system, parts, readTimeoutMs = 90_000)
    }

    private fun call(apiKey: String, model: String, system: String, userParts: JSONArray, readTimeoutMs: Int): String {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/${model.trim()}:generateContent")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = readTimeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("x-goog-api-key", apiKey.trim())

            val body = JSONObject()
                .put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system)))
                )
                .put(
                    "contents",
                    JSONArray().put(JSONObject().put("role", "user").put("parts", userParts))
                )
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw when (code) {
                    429 -> if (Limits.looksDaily(text)) {
                        ApiException("Gemini's free daily limit is used up", retryable = false, blockForMs = Limits.msUntilPacificMidnight())
                    } else {
                        ApiException("Gemini is busy (too many requests a minute)", retryable = false, blockForMs = 90_000L)
                    }
                    400, 401, 403, 404 -> ApiException("check your Gemini key / model (${errorMessage(text)})", retryable = false)
                    else -> ApiException("HTTP $code: ${errorMessage(text)}")
                }
            }

            val candidates = JSONObject(text).optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) throw ApiException("empty response")
            val parts = candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
                ?: throw ApiException("empty response")

            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (!p.optBoolean("thought", false)) sb.append(p.optString("text"))
            }
            return sb.toString().trim()
        } finally {
            conn.disconnect()
        }
    }

    private fun errorMessage(text: String): String = try {
        JSONObject(text).getJSONObject("error").getString("message").take(120)
    } catch (e: Exception) {
        text.take(120)
    }
}
