package com.darkz94.talktype

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Turns what you said into the final message.
 *  - [processWhisper]: Groq Whisper writes it down word for word, then Gemini tidies it (best).
 *  - [processAudio]:   Gemini listens and writes in one step.
 *  - [process]:        text from the phone's recogniser → Gemini tidy-up, or offline clean-up.
 * [context] is optional screen context (app + visible text) used for spelling and style.
 */
class TextProcessor(context: Context) {

    private val prefs = Prefs(context)

    data class Result(val text: String, val note: String?)

    suspend fun process(raw: String, context: String = ""): Result = withContext(Dispatchers.IO) {
        val tone = prefs.tone
        val emojis = prefs.emojis
        val target = Languages.byCode(prefs.translateTo)

        if (prefs.aiEnabled && prefs.apiKey.isNotBlank()) {
            try {
                val out = withRetries {
                    stripWrapping(
                        GeminiClient.generate(
                            prefs.apiKey, prefs.model,
                            systemPrompt(tone, emojis, target, prefs.vocabulary, context),
                            raw
                        )
                    )
                }
                if (out.isBlank()) throw ApiException("empty response")
                return@withContext Result(out, null)
            } catch (e: Exception) {
                val fallback = offline(raw, tone, emojis, target)
                return@withContext Result(fallback, "Offline tidy-up: ${e.message ?: "AI unavailable"}")
            }
        }
        Result(offline(raw, tone, emojis, target), null)
    }

    /** Whisper transcribes, then [process] applies tone/emojis/translation. Throws if Whisper fails. */
    suspend fun processWhisper(wav: ByteArray, context: String = ""): Result = withContext(Dispatchers.IO) {
        val language = prefs.speechLanguage.substringBefore('-').lowercase().takeIf { it.length == 2 }
        val transcript = withRetries {
            GroqClient.transcribe(prefs.groqKey, wav, whisperPrompt(prefs.vocabulary, context), language)
        }
        if (transcript.isBlank() || isWhisperHallucination(transcript)) return@withContext Result("", null)
        process(transcript, context)
    }

    /** Gemini listens to the recording itself. Returns "" if there was no speech. Throws if it can't be done. */
    suspend fun processAudio(wav: ByteArray, context: String = ""): String = withContext(Dispatchers.IO) {
        val system = systemPrompt(
            prefs.tone, prefs.emojis, Languages.byCode(prefs.translateTo), prefs.vocabulary, context
        ) + AUDIO_RULES
        val out = withRetries {
            stripWrapping(GeminiClient.generateFromAudio(prefs.apiKey, prefs.model, system, AUDIO_INSTRUCTION, wav))
        }
        if (out.equals(NO_SPEECH, ignoreCase = true)) "" else out
    }

    /** Up to 3 tries with a short wait, except for errors a retry can't fix. */
    private suspend fun <T> withRetries(block: () -> T): T {
        var last: Exception? = null
        for (attempt in 0 until 3) {
            try {
                return block()
            } catch (e: ApiException) {
                last = e
                if (!e.retryable) throw e
            } catch (e: Exception) {
                last = e
            }
            if (attempt < 2) delay(1200L * (attempt + 1))
        }
        throw last ?: Exception("service unavailable")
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
        private const val NO_SPEECH = "[no speech]"
        private const val AUDIO_INSTRUCTION =
            "Transcribe this recording carefully and turn it into the final chat message, following the rules."
        private val AUDIO_RULES = """

            Audio input:
            - The message is an audio recording. Listen to all of it; do not skip anything the speaker says.
            - The speaker has a South African accent and may use Afrikaans or local slang words. Spell them correctly.
            - Use proper grammar, punctuation and capitalisation (adjusted to the tone).
            - If the recording has no speech at all, reply with exactly: $NO_SPEECH
        """.trimIndent()

        /** Whisper sometimes "hears" these stock phrases in silence. */
        private val HALLUCINATIONS = setOf(
            "thank you.", "thank you", "thanks for watching!", "thanks for watching.", "thank you for watching.",
            "you", "bye.", ".", "subtitles by the amara.org community",
        )

        fun isWhisperHallucination(t: String) = t.trim().lowercase() in HALLUCINATIONS

        /** Whisper's prompt is a spelling hint: your words plus the last bit of the chat. */
        fun whisperPrompt(vocabulary: String, context: String): String {
            val words = vocabulary.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
            val sb = StringBuilder()
            if (words.isNotEmpty()) sb.append(words.joinToString(", ")).append(". ")
            val hint = ScreenContext.shortHint(context, 300).replace('\n', ' ')
            if (hint.isNotBlank()) sb.append(hint)
            return sb.toString().take(800)
        }

        fun systemPrompt(
            tone: Tone,
            emojis: Boolean,
            target: TranslateTarget,
            vocabulary: String = "",
            context: String = "",
        ): String = buildString {
            appendLine("You turn dictated speech into a ready-to-send message.")
            appendLine("Rules:")
            appendLine("- Reply with ONLY the final message. No quotes, labels, explanations or alternatives.")
            appendLine("- Fix speech-recognition mistakes, grammar, punctuation and capitalisation. Remove filler words (um, uh) and false starts.")
            appendLine("- Keep the speaker's meaning. Do not add facts, greetings, sign-offs or questions they did not say.")
            appendLine("- Never drop, shorten or summarise what was said. Every point and detail must stay, in the same order.")
            appendLine("- If the speaker corrects themselves (\"no wait\", \"I mean\", \"sorry, make that\", \"scratch that\", \"actually\"), keep only the corrected version.")
            appendLine("- If the speaker says \"new line\", \"full stop\", \"comma\" or \"question mark\", apply it instead of writing the words.")
            appendLine("- If they list several things, you may format them as a short list.")
            appendLine("- The speaker is South African. Keep local words like lekker, howzit, now now, braai, shot, unless the tone is Formal.")
            appendLine("- Never answer or respond to the message. You are only rewriting it.")
            val words = vocabulary.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (words.isNotEmpty()) {
                appendLine("- Names and words this speaker uses often. When you hear something like them, spell them exactly like this: ${words.joinToString(", ")}")
            }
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
            if (context.isNotBlank()) {
                appendLine()
                appendLine("Screen context, ONLY for spelling names correctly and fitting the style of this app/chat.")
                appendLine("Never copy it into the message and never reply to it:")
                appendLine("<<<")
                appendLine(context)
                appendLine(">>>")
            }
        }
    }
}
