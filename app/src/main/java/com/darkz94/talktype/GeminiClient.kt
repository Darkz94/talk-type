package com.darkz94.talktype

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Minimal client for the Gemini API's free tier (key from https://aistudio.google.com/apikey). */
object GeminiClient {

    class GeminiException(message: String) : Exception(message)

    /** Blocking call – run it off the main thread. */
    fun generate(apiKey: String, model: String, system: String, user: String): String {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/${model.trim()}:generateContent")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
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
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", user)))
                    )
                )
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = when (code) {
                    429 -> "free limit reached for now"
                    400, 403 -> "check your API key / model (${errorMessage(text)})"
                    else -> "HTTP $code: ${errorMessage(text)}"
                }
                throw GeminiException(msg)
            }

            val candidates = JSONObject(text).optJSONArray("candidates")
                ?: throw GeminiException("empty response")
            if (candidates.length() == 0) throw GeminiException("empty response")
            val parts = candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
                ?: throw GeminiException("empty response")

            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (!p.optBoolean("thought", false)) sb.append(p.optString("text"))
            }
            val out = sb.toString().trim()
            if (out.isEmpty()) throw GeminiException("empty response")
            return out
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
