package com.darkz94.talktype

/**
 * The no-internet fallback: tidies up raw speech and adds emojis from a keyword list.
 * Used when AI rewrite is off, there's no API key, no connection, or the daily limit is hit.
 */
object OfflineFormatter {

    private val fillers = Regex("\\b(u+m+|u+h+|e+r+m+|u+h+m+)\\b,?\\s*", RegexOption.IGNORE_CASE)
    private val questionStarts = Regex(
        "^(what|why|how|when|where|who|which|is|are|am|can|could|do|does|did|will|would|should|have|has|shall|may|you keen|keen)\\b",
        RegexOption.IGNORE_CASE
    )

    fun clean(raw: String, tone: Tone): String {
        var t = raw.replace(fillers, "").replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) return t

        t = t.replace(Regex("\\bi\\b"), "I")

        // Capitalise the first letter of each sentence.
        val sb = StringBuilder(t)
        var capNext = true
        for (i in sb.indices) {
            val c = sb[i]
            if (capNext && c.isLetter()) {
                sb.setCharAt(i, c.uppercaseChar())
                capNext = false
            } else if (c == '.' || c == '!' || c == '?') {
                capNext = true
            }
        }
        t = sb.toString()

        val isQuestion = questionStarts.containsMatchIn(t)
        if (t.last() !in ".!?") {
            t += when {
                isQuestion -> "?"
                tone == Tone.CHILL || tone == Tone.CASUAL -> ""
                else -> "."
            }
        }
        if (tone == Tone.CHILL) t = t.lowercase().replace(Regex("\\bi\\b"), "i")
        return t
    }

    private val emojiRules: List<Pair<Regex, String>> = listOf(
        "haha|lol|lmao|funny|hilarious|joke" to "😂",
        "thank|appreciate|shot" to "🙏",
        "love|miss you" to "❤️",
        "birthday|congrat|well done|celebrat" to "🎉",
        "sorry|apologi" to "😔",
        "sad|unfortunately" to "😢",
        "angry|annoyed|irritat|frustrat|pissed|gatvol" to "😤",
        "braai|fire|lit" to "🔥",
        "hungry|food|eat|dinner|lunch|breakfast|pizza" to "🍔",
        "beer|drinks|dop" to "🍻",
        "coffee" to "☕",
        "tired|sleep|bed" to "😴",
        "awesome|amazing|lekker|nice|great|cool" to "🙌",
        "okay|ok|sure|deal|sounds good|no problem" to "👍",
        "on my way|omw|driving|traffic|coming" to "🚗",
        "work|meeting|office" to "💼",
        "money|pay|paid|cash" to "💰",
        "game|gaming|play" to "🎮",
        "morning" to "☀️",
        "goodnight|good night|tonight" to "🌙",
        "hello|hey|howzit|hi" to "👋",
        "weekend|holiday|beach" to "🏖️",
    ).map { (words, emoji) -> Regex("\\b(?:$words)", RegexOption.IGNORE_CASE) to emoji }

    /** Adds up to 2 fitting emojis to the end of [text], matched against the original English [source]. */
    fun addEmojis(text: String, source: String, tone: Tone): String {
        if (text.isBlank()) return text
        val max = if (tone == Tone.FORMAL) 1 else 2
        val picked = emojiRules.filter { it.first.containsMatchIn(source) }.map { it.second }.distinct().take(max)
        // ("never use" emojis and skin tone are applied afterwards by EmojiStyle.finish)
        if (picked.isEmpty()) return text
        return text.trimEnd() + " " + picked.joinToString("")
    }
}
