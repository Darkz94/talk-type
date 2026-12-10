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

    /** Emoji settings for one message, after "read the room" rules are applied. */
    data class EmojiSettings(
        val enabled: Boolean,
        val favourites: String = "",
        val avoid: String = "",
        val skinTone: Int = 0,
        val matchChat: Boolean = false,
    )

    private fun emojiSettings(tone: Tone, packageName: String) = EmojiSettings(
        enabled = prefs.emojis && tone != Tone.FORMAL &&
            !(prefs.noEmojisInWorkApps && EmojiStyle.isWorkApp(packageName)),
        favourites = prefs.favoriteEmojis.trim(),
        avoid = prefs.avoidEmojis.trim(),
        skinTone = prefs.skinTone,
        matchChat = prefs.matchChatEmojis,
    )

    private fun finish(text: String) = EmojiStyle.finish(text, prefs.avoidEmojis, prefs.skinTone)

    suspend fun process(raw: String, context: String = "", packageName: String = ""): Result = withContext(Dispatchers.IO) {
        val tone = prefs.tone
        val emojis = emojiSettings(tone, packageName)
        val target = Languages.byCode(prefs.translateTo)

        if (prefs.aiEnabled && prefs.apiKey.isNotBlank() && prefs.geminiBlocked) {
            val until = Limits.localTime(prefs.geminiBlockedUntil)
            return@withContext Result(
                finish(offline(raw, tone, emojis.enabled, target)),
                "Gemini's free limit is used up until $until – basic tidy-up only"
            )
        }
        if (prefs.aiEnabled && prefs.apiKey.isNotBlank()) {
            try {
                val out = withRetries(gemini = true) {
                    stripWrapping(
                        GeminiClient.generate(
                            prefs.apiKey, prefs.model,
                            systemPrompt(tone, emojis, target, prefs.vocabulary, context),
                            raw
                        )
                    )
                }
                if (out.isBlank()) throw ApiException("empty response")
                return@withContext Result(finish(out), null)
            } catch (e: Exception) {
                val fallback = offline(raw, tone, emojis.enabled, target)
                return@withContext Result(finish(fallback), "Offline tidy-up: ${e.message ?: "AI unavailable"}")
            }
        }
        Result(finish(offline(raw, tone, emojis.enabled, target)), null)
    }

    /** Whisper transcribes, then [process] applies tone/emojis/translation. Throws if Whisper fails. */
    suspend fun processWhisper(wav: ByteArray, context: String = "", packageName: String = ""): Result = withContext(Dispatchers.IO) {
        val language = prefs.speechLanguage.substringBefore('-').lowercase().takeIf { it.length == 2 }
        val transcript = withRetries(gemini = false) {
            GroqClient.transcribe(prefs.groqKey, wav, whisperPrompt(prefs.vocabulary, context), language)
        }
        if (transcript.isBlank() || isWhisperHallucination(transcript)) return@withContext Result("", null)
        process(transcript, context, packageName)
    }

    /** Gemini listens to the recording itself. Returns "" if there was no speech. Throws if it can't be done. */
    suspend fun processAudio(wav: ByteArray, context: String = "", packageName: String = ""): String = withContext(Dispatchers.IO) {
        val tone = prefs.tone
        val system = systemPrompt(
            tone, emojiSettings(tone, packageName), Languages.byCode(prefs.translateTo), prefs.vocabulary, context
        ) + AUDIO_RULES
        val out = withRetries(gemini = true) {
            stripWrapping(GeminiClient.generateFromAudio(prefs.apiKey, prefs.model, system, AUDIO_INSTRUCTION, wav))
        }
        if (out.equals(NO_SPEECH, ignoreCase = true)) "" else finish(out)
    }

    /** Up to 3 tries with a short wait, except for errors a retry can't fix. */
    private suspend fun <T> withRetries(gemini: Boolean, block: () -> T): T {
        var last: Exception? = null
        for (attempt in 0 until 3) {
            try {
                return block()
            } catch (e: ApiException) {
                last = e
                if (e.blockForMs > 0) {
                    val until = System.currentTimeMillis() + e.blockForMs
                    if (gemini) prefs.geminiBlockedUntil = until else prefs.groqBlockedUntil = until
                }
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
            return sb.toString().take(400)
        }

        private fun StringBuilder.appendEmojiRules(tone: Tone, e: EmojiSettings, hasContext: Boolean) {
            if (!e.enabled) {
                appendLine("Emojis: do not use any emojis.")
                return
            }
            appendLine("Emojis:")
            appendLine("- Only where they feel natural. Put each emoji right after the phrase it belongs to, inside the message, not all piled up at the end (one at the very end is fine).")
            appendLine("- Usually 1 or 2 per message; a few more only for a long or very excited message. Never the same emoji twice in a row.")
            when (tone) {
                Tone.HOSTILE -> appendLine("- Hostile tone: at most one, like 🙄 😤 or 😒. No happy or cute emojis.")
                Tone.CHILL -> appendLine("- Chill tone: relaxed ones fit best, like 😎 🤙 ✌️ 😂.")
                Tone.CASUAL -> appendLine("- Casual tone: friendly, warm ones.")
                Tone.CLEAN -> appendLine("- Clean tone: at most one, and only if it clearly fits.")
                Tone.FORMAL -> Unit
            }
            if (e.favourites.isNotEmpty()) appendLine("- The speaker's favourite emojis. Prefer these whenever one fits: ${e.favourites}")
            if (e.avoid.isNotEmpty()) appendLine("- Never use these emojis: ${e.avoid}")
            if (e.skinTone in 1..5) {
                appendLine("- For hand and people emojis use the ${EmojiStyle.SKIN_TONES[e.skinTone].lowercase()} skin tone, e.g. 👍${EmojiStyle.modifier(e.skinTone)}.")
            }
            if (e.matchChat && hasContext) {
                appendLine("- Match the chat in the screen context: if the other person uses lots of emojis, a few more is fine; if the chat has few or none, use one at most, or none.")
            }
        }

        fun systemPrompt(
            tone: Tone,
            emojis: EmojiSettings,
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
            appendEmojiRules(tone, emojis, context.isNotBlank())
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
