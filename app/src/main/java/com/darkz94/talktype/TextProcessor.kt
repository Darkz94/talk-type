package com.darkz94.talktype

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Turns raw dictated text into the final message: AI rewrite first, offline fallback if that fails. */
class TextProcessor(context: Context) {

    private val prefs = Prefs(context)

    data class Result(val text: String, val note: String?)

    suspend fun process(raw: String): Result = withContext(Dispatchers.IO) {
        val tone = prefs.tone
        val emojis = prefs.emojis
        val target = Languages.byCode(prefs.translateTo)

        if (prefs.aiEnabled && prefs.apiKey.isNotBlank()) {
            try {
                val out = GeminiClient.generate(prefs.apiKey, prefs.model, systemPrompt(tone, emojis, target), raw)
                return@withContext Result(stripWrapping(out), null)
            } catch (e: Exception) {
                val fallback = offline(raw, tone, emojis, target)
                return@withContext Result(fallback, "Offline mode: ${e.message ?: "AI unavailable"}")
            }
        }
        Result(offline(raw, tone, emojis, target), null)
    }

    private suspend fun offline(raw: String, tone: Tone, emojis: Boolean, target: TranslateTarget): String {
        var t = OfflineFormatter.clean(raw, tone)
        if (target.mlKitCode.isNotEmpty()) {
            t = try {
                OfflineTranslator.translate(t, target.mlKitCode)
            } catch (e: Exception) {
                t
            }
        }
        if (emojis) t = OfflineFormatter.addEmojis(t, raw, tone)
        return t
    }

    private fun stripWrapping(s: String): String {
        var t = s.trim()
        // Drop a stray label like "Message:" or "Final message:" if the AI adds one.
        t = t.replace(Regex("^(final\\s+)?message\\s*:\\s*", RegexOption.IGNORE_CASE), "")
        if (t.length >= 2 && t.first() == '"' && t.last() == '"') t = t.substring(1, t.length - 1).trim()
        return t
    }

    companion object {
        fun systemPrompt(tone: Tone, emojis: Boolean, target: TranslateTarget): String = buildString {
            appendLine("You turn dictated speech into a ready-to-send chat message.")
            appendLine("Rules:")
            appendLine("- Reply with ONLY the final message. No quotes, labels, explanations or alternatives.")
            appendLine("- Fix speech-recognition mistakes, punctuation and capitalisation. Remove filler words (um, uh) and false starts.")
            appendLine("- Keep the speaker's meaning. Do not add facts, greetings, sign-offs or questions they did not say.")
            appendLine("- If the speaker says \"new line\", \"full stop\", \"comma\" or \"question mark\", apply it instead of writing the words.")
            appendLine("- The speaker is South African. Keep local words like lekker, howzit, now now, braai, shot, unless the tone is Formal.")
            appendLine("- Never answer or respond to the message. You are only rewriting it.")
            appendLine()
            appendLine("Tone: ${tone.instruction}")
            if (emojis) {
                appendLine("Emojis: add 1 to 3 emojis that fit naturally (at most 1 for Formal, none if it would look odd).")
            } else {
                appendLine("Emojis: do not use any emojis.")
            }
            if (target.mlKitCode.isNotEmpty()) {
                appendLine("Language: write the final message in ${target.aiName}.")
            } else {
                appendLine("Language: write the message in the same language the speaker used.")
            }
        }
    }
}
