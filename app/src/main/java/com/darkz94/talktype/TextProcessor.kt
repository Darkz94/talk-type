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
class TextProcessor(context: Context, private val toneOverride: Tone? = null) {

    private val appContext: Context = context.applicationContext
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

    suspend fun process(
        raw: String,
        context: String = "",
        packageName: String = "",
        fromWhisper: Boolean = false,
    ): Result = withContext(Dispatchers.IO) {
        val tone = toneOverride ?: prefs.tone
        val emojis = emojiSettings(tone, packageName)
        val target = Languages.byCode(prefs.translateTo)

        // Whisper's text is already punctuated. With Clean tone, no emojis and no translation
        // there's nothing for an AI to add, so skip it: faster, and saves the free limit.
        if (fromWhisper && tone == Tone.CLEAN && !emojis.enabled && target.mlKitCode.isEmpty()) {
            return@withContext Result(finish(OfflineFormatter.clean(raw, tone)), null)
        }

        val system = systemPrompt(tone, emojis, target, prefs.vocabulary, context)
        var problem: String? = null

        if (!prefs.privateMode && prefs.aiEnabled && prefs.apiKey.isNotBlank()) {
            if (prefs.geminiBlocked) {
                problem = "Gemini's free limit is used up until ${Limits.localTime(prefs.geminiBlockedUntil)}"
            } else {
                try {
                    val out = withRetries(Service.GEMINI) {
                        prefs.count("gemini")
                        stripWrapping(GeminiClient.generate(prefs.apiKey, prefs.model, system, raw))
                    }
                    if (out.isBlank()) throw ApiException("empty response")
                    return@withContext Result(finish(out), null)
                } catch (e: Exception) {
                    problem = "Gemini: ${e.message}"
                }
            }
        }

        // Backup: Groq's free AI model does the same clean-up with the key you already have.
        if (!prefs.privateMode && prefs.aiEnabled && prefs.groqKey.isNotBlank() && !prefs.groqChatBlocked) {
            try {
                val out = withRetries(Service.GROQ_AI) {
                    prefs.count("groq_ai")
                    stripWrapping(GroqClient.chat(prefs.groqKey, system, raw))
                }
                if (out.isNotBlank()) return@withContext Result(finish(out), null)
            } catch (e: Exception) {
                problem = listOfNotNull(problem, "Groq AI: ${e.message}").joinToString(" | ")
            }
        }

        val offlineResult = offline(raw, tone, emojis.enabled, target)
        val note = listOfNotNull(problem?.let { "Basic tidy-up only ($it)" }, offlineResult.second).joinToString(" · ").ifBlank { null }
        Result(finish(offlineResult.first), note)
    }

    /** Whisper transcribes, then [process] applies tone/emojis/translation. Throws if Whisper fails. */
    suspend fun processWhisper(audio: Audio, context: String = "", packageName: String = ""): Result = withContext(Dispatchers.IO) {
        check(!prefs.privateMode) { "Private mode is on; cloud transcription is disabled" }
        val language = prefs.speechLanguage.substringBefore('-').lowercase().takeIf { it.length == 2 }
        val prompt = whisperPrompt(prefs.vocabulary, context)
        val transcript = withAudioFallback(audio) { a ->
            withRetries(Service.WHISPER) {
                prefs.count("whisper")
                GroqClient.transcribe(prefs.groqKey, a, prompt, language)
            }
        }
        if (transcript.isBlank() || isWhisperHallucination(transcript)) return@withContext Result("", null)
        process(transcript, context, packageName, fromWhisper = true)
    }

    /** On-phone Whisper writes it down (nothing leaves the phone), then [process] tidies it. */
    suspend fun processLocal(audio: Audio, context: String = "", packageName: String = ""): Result = withContext(Dispatchers.Default) {
        val pcm = audio.wav.copyOfRange(44.coerceAtMost(audio.wav.size), audio.wav.size)
        val transcript = LocalWhisper.transcribe(appContext, prefs, pcm, whisperPrompt(prefs.vocabulary, ""))
        if (transcript.isBlank() || isWhisperHallucination(transcript)) return@withContext Result("", null)
        process(transcript, context, packageName, fromWhisper = true)
    }

    /** Gemini listens to the recording itself. Returns "" if there was no speech. Throws if it can't be done. */
    suspend fun processAudio(audio: Audio, context: String = "", packageName: String = ""): String = withContext(Dispatchers.IO) {
        check(!prefs.privateMode) { "Private mode is on; cloud transcription is disabled" }
        val tone = toneOverride ?: prefs.tone
        val system = systemPrompt(
            tone, emojiSettings(tone, packageName), Languages.byCode(prefs.translateTo), prefs.vocabulary, context
        ) + AUDIO_RULES
        val out = withAudioFallback(audio) { a ->
            withRetries(Service.GEMINI) {
                prefs.count("gemini")
                stripWrapping(GeminiClient.generateFromAudio(prefs.apiKey, prefs.model, system, AUDIO_INSTRUCTION, a))
            }
        }
        if (out.equals(NO_SPEECH, ignoreCase = true)) "" else finish(out)
    }

    /** If the compressed audio is rejected (not a limit), send the plain WAV instead. */
    private suspend fun <T> withAudioFallback(audio: Audio, call: suspend (Audio) -> T): T = try {
        call(audio)
    } catch (e: ApiException) {
        if (audio.isCompressed && e.blockForMs == 0L && !e.retryable) call(audio.uncompressed()) else throw e
    }

    private enum class Service { GEMINI, WHISPER, GROQ_AI }

    /** Up to 3 tries with a short wait, except for errors a retry can't fix. Remembers limits hit. */
    private suspend fun <T> withRetries(service: Service, block: () -> T): T {
        var last: Exception? = null
        for (attempt in 0 until 3) {
            try {
                return block()
            } catch (e: ApiException) {
                last = e
                if (e.blockForMs > 0) {
                    val until = System.currentTimeMillis() + e.blockForMs
                    when (service) {
                        Service.GEMINI -> prefs.geminiBlockedUntil = until
                        Service.WHISPER -> prefs.groqBlockedUntil = until
                        Service.GROQ_AI -> prefs.groqChatBlockedUntil = until
                    }
                }
                if (!e.retryable) throw e
            } catch (e: Exception) {
                last = e
            }
            if (attempt < 2) delay(1200L * (attempt + 1))
        }
        throw last ?: Exception("service unavailable")
    }

    private suspend fun offline(raw: String, tone: Tone, emojis: Boolean, target: TranslateTarget): Pair<String, String?> {
        var warning: String? = null
        var t = OfflineFormatter.clean(raw, tone)
        if (target.mlKitCode.isNotEmpty()) {
            t = try {
                OfflineTranslator.translate(t, target.mlKitCode)
            } catch (e: Exception) {
                warning = "Translation unavailable — original text kept"
                t
            }
        }
        if (emojis) t = OfflineFormatter.addEmojis(t, raw, tone)
        return t to warning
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
            "thanks for watching!", "thanks for watching.", "thank you for watching.",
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

