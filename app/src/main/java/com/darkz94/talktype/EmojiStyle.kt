package com.darkz94.talktype

/**
 * Personal emoji style: skin tone, emojis to never use, and work apps where emojis are skipped.
 * These are enforced on the final text, so they apply even if the AI forgets.
 */
object EmojiStyle {

    /** Index 0 = default yellow, 1..5 = light → dark. */
    val SKIN_TONES = listOf("Default", "Light", "Medium-light", "Medium", "Medium-dark", "Dark")

    fun modifier(tone: Int): String =
        if (tone in 1..5) String(Character.toChars(0x1F3FA + tone)) else ""

    /** Hand ✋ in the chosen tone, for the settings chips. */
    fun sample(tone: Int): String = "✋" + modifier(tone)

    private val WORK_APPS = listOf(
        "com.google.android.gm",                // Gmail
        "com.microsoft.office.outlook",
        "com.microsoft.teams",
        "com.Slack",
        "com.slack",
        "com.linkedin.android",
        "com.google.android.apps.dynamite",     // Google Chat
        "com.google.android.apps.docs",         // Docs / Drive
        "com.microsoft.office.word",
        "com.samsung.android.email",
        "com.android.email",
    )

    fun isWorkApp(pkg: String): Boolean = pkg.isNotEmpty() && WORK_APPS.any { pkg.startsWith(it) }

    /** Emojis that support skin tones (hands and people). */
    private val SKIN_BASES: Set<Int> = setOf(
        0x1F44D, 0x1F44E, 0x1F44C, 0x1F64F, 0x1F44B, 0x1F64C, 0x1F44F, 0x1F4AA, 0x270C, 0x1F91E,
        0x1F919, 0x1F44A, 0x270A, 0x1F918, 0x1F91F, 0x261D, 0x1F446, 0x1F447, 0x1F448, 0x1F449,
        0x1F590, 0x270B, 0x1F91A, 0x1FAF0, 0x1FAF6, 0x1F937, 0x1F926, 0x1F64B, 0x1F646, 0x1F645,
        0x1F481, 0x1F64E, 0x1F64D, 0x1F483, 0x1F57A, 0x1F90C, 0x1F90F, 0x1F932, 0x1F450,
    )

    private fun isModifier(cp: Int) = cp in 0x1F3FB..0x1F3FF

    /** The emojis in a user-typed list, ignoring spaces, commas, skin tones and joiners. */
    fun baseEmojis(input: String): Set<Int> =
        input.codePoints().toArray()
            .filter { it >= 0x2190 && !isModifier(it) && it != 0xFE0F && it != 0x200D }
            .toSet()

    /** Removes "never use" emojis and applies the skin tone. */
    fun finish(text: String, avoid: String, skinTone: Int): String =
        applySkinTone(removeAvoided(text, baseEmojis(avoid)), skinTone)

    fun removeAvoided(text: String, avoid: Set<Int>): String {
        if (avoid.isEmpty()) return text
        val sb = StringBuilder()
        var i = 0
        var removed = false
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (cp in avoid) {
                removed = true
                while (i < text.length) {
                    val n = text.codePointAt(i)
                    if (isModifier(n) || n == 0xFE0F) i += Character.charCount(n) else break
                }
                continue
            }
            sb.appendCodePoint(cp)
        }
        if (!removed) return text
        return sb.toString().replace(Regex("[ \\t]{2,}"), " ").replace(Regex(" ([.,!?])"), "$1").trim()
    }

    fun applySkinTone(text: String, tone: Int): String {
        if (tone !in 1..5) return text
        val mod = 0x1F3FA + tone
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            sb.appendCodePoint(cp)
            if (cp in SKIN_BASES) {
                val next = if (i < text.length) text.codePointAt(i) else -1
                if (!isModifier(next)) {
                    sb.appendCodePoint(mod)
                    if (next == 0xFE0F) i += 1 // the tone replaces the "show as emoji" marker
                }
            }
        }
        return sb.toString()
    }
}
