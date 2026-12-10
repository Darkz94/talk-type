package com.darkz94.talktype

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Collects a little of what's on screen (app + the most recent visible text, e.g. the chat name
 * and last messages) so names get spelled right and the style fits the app.
 * Password fields and the text box itself are skipped.
 */
object ScreenContext {

    private const val MAX_CHARS = 1200

    fun capture(service: AccessibilityService, target: AccessibilityNodeInfo?): String {
        return try {
            val root = target?.window?.root ?: service.rootInActiveWindow ?: return ""
            val pkg = root.packageName?.toString().orEmpty()
            val app = appName(service, pkg)

            val lines = mutableListOf<String>()
            collect(root, lines, 0)
            var text = lines.joinToString("\n")
            if (text.length > MAX_CHARS) text = text.takeLast(MAX_CHARS).substringAfter('\n')

            buildString {
                append("App: ").append(app)
                if (text.isNotBlank()) append("\nVisible on screen (most recent last):\n").append(text)
            }
        } catch (e: Exception) {
            ""
        }
    }

    /** The last bit of visible text, short enough for Whisper's spelling hint. */
    fun shortHint(context: String, maxChars: Int = 300): String =
        context.substringAfter("most recent last):\n", "").takeLast(maxChars)

    private fun appName(service: AccessibilityService, pkg: String): String = try {
        val pm = service.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        when {
            pkg.contains("whatsapp") -> "WhatsApp"
            pkg.contains("gm") && pkg.startsWith("com.google") -> "Gmail"
            pkg.contains("telegram") -> "Telegram"
            pkg.contains("outlook") -> "Outlook"
            pkg.contains("instagram") -> "Instagram"
            pkg.contains("facebook.orca") -> "Messenger"
            pkg.contains("messaging") || pkg.contains("mms") -> "Messages"
            else -> pkg
        }
    }

    private fun collect(node: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int) {
        if (node == null || depth > 40 || out.size > 300) return
        if (!node.isVisibleToUser || node.isPassword) return
        if (!node.isEditable) {
            val t = node.text?.toString()?.trim()
            if (!t.isNullOrEmpty() && t.length <= 500 && out.lastOrNull() != t) out.add(t)
        }
        for (i in 0 until node.childCount) {
            collect(node.getChild(i), out, depth + 1)
        }
    }
}
