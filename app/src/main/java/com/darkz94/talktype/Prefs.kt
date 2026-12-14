package com.darkz94.talktype

import android.content.Context
import android.content.SharedPreferences

enum class Tone(val label: String, val instruction: String) {
    CLEAN(
        "Clean",
        "Clean: keep the speaker's own words and tone as much as possible. Only tidy it up."
    ),
    FORMAL(
        "Formal",
        "Formal: polite, professional and clear, as if writing to a client or manager. Full sentences, no slang."
    ),
    CASUAL(
        "Casual",
        "Casual: friendly and natural, like texting a friend or colleague. Contractions are fine."
    ),
    CHILL(
        "Chill",
        "Chill: very relaxed and laid-back. Short and easy-going; lowercase and light slang are fine."
    ),
    HOSTILE(
        "Hostile",
        "Hostile: blunt, sharp and clearly irritated. Direct and to the point, no pleasantries. " +
            "Do not add swear words, threats or insults the speaker did not say."
    ),
}

/** A language the message can be translated into. [mlKitCode] is used offline, [aiName] by Gemini. */
data class TranslateTarget(val label: String, val mlKitCode: String, val aiName: String)

object Languages {
    val OFF = TranslateTarget("Off", "", "")
    val targets = listOf(
        OFF,
        TranslateTarget("Portuguese (PT)", "pt", "European Portuguese (as spoken in Portugal, not Brazilian Portuguese)"),
        TranslateTarget("Afrikaans", "af", "Afrikaans"),
        TranslateTarget("Spanish", "es", "Spanish"),
        TranslateTarget("French", "fr", "French"),
        TranslateTarget("German", "de", "German"),
        TranslateTarget("Italian", "it", "Italian"),
    )

    fun byCode(code: String): TranslateTarget = targets.firstOrNull { it.mlKitCode == code } ?: OFF
}

class Prefs(context: Context) {
    private val appContext: Context = context.applicationContext
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("talktype", Context.MODE_PRIVATE)

    private val secrets = SecureKeys(context.applicationContext, sp)

    var privateMode: Boolean
        get() = sp.getBoolean("private_mode", false)
        set(v) = sp.edit().putBoolean("private_mode", v).apply()

    /** Language tag of the phone's downloaded offline speech pack (e.g. en-GB). */
    var offlineLanguage: String
        get() = sp.getString("offline_language", "") ?: ""
        set(v) = sp.edit().putString("offline_language", v).apply()

    /** Which on-phone Whisper model to use (tiny / base / small). */
    var localModel: String
        get() = sp.getString("local_model", "base") ?: "base"
        set(v) = sp.edit().putString("local_model", v).apply()

    var historyEnabled: Boolean
        get() = sp.getBoolean("history_enabled", true)
        set(v) = sp.edit().putBoolean("history_enabled", v).apply()

    var excludedApps: String
        get() = sp.getString("excluded_apps", "") ?: ""
        set(v) = sp.edit().putString("excluded_apps", v).apply()

    fun isExcluded(pkg: String): Boolean = pkg.isNotBlank() &&
        excludedApps.split(',', '\n').any { it.trim().equals(pkg, ignoreCase = true) }

    /** Remembers which settings sections you left open. */
    fun sectionOpen(key: String, default: Boolean) = sp.getBoolean("section_$key", default)
    fun setSectionOpen(key: String, open: Boolean) = sp.edit().putBoolean("section_$key", open).apply()

    var overlayEnabled: Boolean
        get() = sp.getBoolean("overlay_enabled", true)
        set(v) = sp.edit().putBoolean("overlay_enabled", v).apply()

    var onlyWithKeyboard: Boolean
        get() = sp.getBoolean("only_with_keyboard", true)
        set(v) = sp.edit().putBoolean("only_with_keyboard", v).apply()

    var tone: Tone
        get() = Tone.entries.firstOrNull { it.name == sp.getString("tone", null) } ?: Tone.CASUAL
        set(v) = sp.edit().putString("tone", v.name).apply()

    var emojis: Boolean
        get() = sp.getBoolean("emojis", true)
        set(v) = sp.edit().putBoolean("emojis", v).apply()

    /** Emojis the speaker likes, e.g. "😂🔥🙏👌". */
    var favoriteEmojis: String
        get() = sp.getString("favorite_emojis", "") ?: ""
        set(v) = sp.edit().putString("favorite_emojis", v).apply()

    /** Emojis never to use. */
    var avoidEmojis: String
        get() = sp.getString("avoid_emojis", "") ?: ""
        set(v) = sp.edit().putString("avoid_emojis", v).apply()

    /** 0 = default yellow, 1..5 = light → dark. */
    var skinTone: Int
        get() = sp.getInt("skin_tone", 0)
        set(v) = sp.edit().putInt("skin_tone", v).apply()

    var noEmojisInWorkApps: Boolean
        get() = sp.getBoolean("no_emojis_work", true)
        set(v) = sp.edit().putBoolean("no_emojis_work", v).apply()

    var matchChatEmojis: Boolean
        get() = sp.getBoolean("match_chat_emojis", true)
        set(v) = sp.edit().putBoolean("match_chat_emojis", v).apply()

    var aiEnabled: Boolean
        get() = sp.getBoolean("ai_enabled", true)
        set(v) = sp.edit().putBoolean("ai_enabled", v).apply()

    var apiKey: String
        get() = secrets.get("api_key")
        set(v) = secrets.put("api_key", v.trim())

    var model: String
        get() = sp.getString("model", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL
        set(v) = sp.edit().putString("model", v.trim()).apply()

    /** ML Kit language code, or "" for no translation. */
    var translateTo: String
        get() = sp.getString("translate_to", "") ?: ""
        set(v) = sp.edit().putString("translate_to", v).apply()

    var speechLanguage: String
        get() = sp.getString("speech_language", null)?.takeIf { it.isNotBlank() } ?: "en-ZA"
        set(v) = sp.edit().putString("speech_language", v.trim()).apply()

    var preferOffline: Boolean
        get() = sp.getBoolean("prefer_offline", false)
        set(v) = sp.edit().putBoolean("prefer_offline", v).apply()

    /**
     * Who listens: "whisper" = Groq Whisper writes it down, Gemini tidies it (best),
     * "gemini" = Gemini listens and writes in one step, "phone" = Android's recogniser (offline).
     */
    var engine: String
        get() = sp.getString("engine", ENGINE_WHISPER) ?: ENGINE_WHISPER
        set(v) = sp.edit().putString("engine", v).apply()

    var groqKey: String
        get() = secrets.get("groq_key")
        set(v) = secrets.put("groq_key", v.trim())

    val canGeminiAudio: Boolean
        get() = aiEnabled && apiKey.isNotBlank()

    /** The engine that will actually be used, given which keys are filled in. */
    val effectiveEngine: String
        get() {
            val localOk = LocalWhisper.ready(appContext, this) != null
            // Private mode: only ever listen on the phone (on-phone Whisper if downloaded).
            if (privateMode) return if (localOk) ENGINE_LOCAL else ENGINE_PHONE
            if (engine == ENGINE_LOCAL) return if (localOk) ENGINE_LOCAL else ENGINE_PHONE
            val whisperOk = groqKey.isNotBlank() && !groqBlocked
            val geminiOk = canGeminiAudio && !geminiBlocked
            return when {
                engine == ENGINE_PHONE -> ENGINE_PHONE
                engine == ENGINE_WHISPER && whisperOk -> ENGINE_WHISPER
                geminiOk -> ENGINE_GEMINI
                whisperOk -> ENGINE_WHISPER
                else -> ENGINE_PHONE // limits hit or no keys: keep working with phone speech
            }
        }

    /** When a free limit is hit, that service is skipped until this time. */
    var geminiBlockedUntil: Long
        get() = sp.getLong("gemini_blocked_until", 0L)
        set(v) = sp.edit().putLong("gemini_blocked_until", v).apply()

    var groqBlockedUntil: Long
        get() = sp.getLong("groq_blocked_until", 0L)
        set(v) = sp.edit().putLong("groq_blocked_until", v).apply()

    val geminiBlocked: Boolean get() = System.currentTimeMillis() < geminiBlockedUntil
    val groqBlocked: Boolean get() = System.currentTimeMillis() < groqBlockedUntil

    /** Send the app name and a little visible text along, so names are spelled right. */
    var screenContext: Boolean
        get() = sp.getBoolean("screen_context", false)
        set(v) = sp.edit().putBoolean("screen_context", v).apply()

    /** Adds a word to My words (if it isn't there already). Returns false if it was already there. */
    fun addWord(word: String): Boolean {
        val w = word.trim()
        if (w.isEmpty()) return false
        val existing = vocabulary.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (existing.any { it.equals(w, ignoreCase = true) }) return false
        vocabulary = if (vocabulary.isBlank()) w else vocabulary.trimEnd() + "\n" + w
        return true
    }

    var useEarphoneMic: Boolean
        get() = sp.getBoolean("earphone_mic", true)
        set(v) = sp.edit().putBoolean("earphone_mic", v).apply()

    var noiseReduction: Boolean
        get() = sp.getBoolean("noise_reduction", true)
        set(v) = sp.edit().putBoolean("noise_reduction", v).apply()

    /** Names and words the speaker uses a lot, one per line or comma-separated. */
    var vocabulary: String
        get() = sp.getString("vocabulary", "") ?: ""
        set(v) = sp.edit().putString("vocabulary", v).apply()

    var muteBeeps: Boolean
        get() = sp.getBoolean("mute_beeps", true)
        set(v) = sp.edit().putBoolean("mute_beeps", v).apply()

    /** Send compressed audio (much smaller/faster). Turn off if a phone's encoder misbehaves. */
    var compressAudio: Boolean
        get() = sp.getBoolean("compress_audio", true)
        set(v) = sp.edit().putBoolean("compress_audio", v).apply()

    var groqChatBlockedUntil: Long
        get() = sp.getLong("groq_chat_blocked_until", 0L)
        set(v) = sp.edit().putLong("groq_chat_blocked_until", v).apply()

    val groqChatBlocked: Boolean get() = System.currentTimeMillis() < groqChatBlockedUntil

    // ---------- Tone per app ----------

    fun appTones(): Map<String, Tone> {
        val json = try { org.json.JSONObject(sp.getString("app_tones", "{}") ?: "{}") } catch (e: Exception) { org.json.JSONObject() }
        val out = linkedMapOf<String, Tone>()
        json.keys().forEach { pkg -> Tone.entries.firstOrNull { it.name == json.optString(pkg) }?.let { out[pkg] = it } }
        return out
    }

    fun appTone(pkg: String): Tone? = if (pkg.isEmpty()) null else appTones()[pkg]

    /** Set (or clear, with null) the tone used automatically in one app. */
    fun setAppTone(pkg: String, tone: Tone?) {
        if (pkg.isEmpty()) return
        val json = org.json.JSONObject()
        appTones().forEach { (k, v) -> if (k != pkg) json.put(k, v.name) }
        if (tone != null) json.put(pkg, tone.name)
        sp.edit().putString("app_tones", json.toString()).apply()
    }

    // ---------- History ----------

    data class HistoryItem(val time: Long, val app: String, val text: String)

    fun history(): List<HistoryItem> = try {
        val arr = org.json.JSONArray(sp.getString("history", "[]") ?: "[]")
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            HistoryItem(o.optLong("t"), o.optString("app"), o.optString("text"))
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun addHistory(text: String, app: String) {
        if (privateMode || !historyEnabled) return
        val items = listOf(HistoryItem(System.currentTimeMillis(), app, text)) + history()
        val arr = org.json.JSONArray()
        items.take(20).forEach { arr.put(org.json.JSONObject().put("t", it.time).put("app", it.app).put("text", it.text)) }
        sp.edit().putString("history", arr.toString()).apply()
    }

    fun deleteHistory(time: Long, app: String, text: String) {
        val arr = org.json.JSONArray()
        history().filterNot { it.time == time && it.app == app && it.text == text }
            .forEach { arr.put(org.json.JSONObject().put("t", it.time).put("app", it.app).put("text", it.text)) }
        sp.edit().putString("history", arr.toString()).apply()
    }

    fun clearHistory() = sp.edit().putString("history", "[]").apply()

    // ---------- Bubble look ----------

    /** 0 = small, 1 = medium, 2 = large. */
    var bubbleSize: Int
        get() = sp.getInt("bubble_size", 1)
        set(v) = sp.edit().putInt("bubble_size", v).apply()

    /** How solid the bubble is while waiting, in percent (100, 75 or 50). */
    var bubbleOpacity: Int
        get() = sp.getInt("bubble_opacity", 100)
        set(v) = sp.edit().putInt("bubble_opacity", v).apply()

    var snapToEdge: Boolean
        get() = sp.getBoolean("snap_to_edge", true)
        set(v) = sp.edit().putBoolean("snap_to_edge", v).apply()

    // ---------- Today's usage ----------

    private fun today(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

    /** Adds one to today's counter [what] ("messages", "gemini", "whisper", "groq_ai"). */
    fun count(what: String) {
        val day = today()
        if (sp.getString("usage_day", "") != day) {
            sp.edit().putString("usage_day", day)
                .putInt("usage_messages", 0).putInt("usage_gemini", 0)
                .putInt("usage_whisper", 0).putInt("usage_groq_ai", 0).apply()
        }
        sp.edit().putInt("usage_$what", sp.getInt("usage_$what", 0) + 1).apply()
    }

    fun usageToday(what: String): Int =
        if (sp.getString("usage_day", "") == today()) sp.getInt("usage_$what", 0) else 0

    /** The last thing that went wrong, shown in the app so it isn't missed. */
    var lastError: String
        get() = sp.getString("last_error", "") ?: ""
        set(v) = sp.edit().putString("last_error", v).apply()

    var bubbleX: Int
        get() = sp.getInt("bubble_x", -1)
        set(v) = sp.edit().putInt("bubble_x", v).apply()

    var bubbleY: Int
        get() = sp.getInt("bubble_y", -1)
        set(v) = sp.edit().putInt("bubble_y", v).apply()

    companion object {
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
        const val ENGINE_GEMINI = "gemini"
        const val ENGINE_PHONE = "phone"
        const val ENGINE_WHISPER = "whisper"
        const val ENGINE_LOCAL = "local"
        const val MODEL_ACCURATE = "gemini-3.5-flash"
    }
}

