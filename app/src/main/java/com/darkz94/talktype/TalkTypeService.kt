package com.darkz94.talktype

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Watches for a focused text box, shows the mic bubble, records on tap,
 * and types the finished message into that text box.
 */
class TalkTypeService : AccessibilityService(), SpeechController.Listener {

    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs
    private lateinit var speech: SpeechController
    private lateinit var headset: HeadsetMic
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var bubble: BubbleView? = null
    private var params: WindowManager.LayoutParams? = null
    private var target: AccessibilityNodeInfo? = null
    private var state = BubbleView.State.IDLE

    // Gemini listening mode
    private var recorder: AudioRecorder? = null
    private var pendingAudio: Audio? = null
    private var screenContext: String = ""
    private var targetPackage: String = ""

    private val checkFocus = Runnable { updateFromFocus() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs = Prefs(this)
        speech = SpeechController(this, this)
        headset = HeadsetMic(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !::prefs.isInitialized) return
        handler.removeCallbacks(checkFocus)
        handler.postDelayed(checkFocus, 120)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (::speech.isInitialized) speech.cancel()
        recorder?.cancel()
        if (::headset.isInitialized) headset.disable()
        hideBubble()
        scope.cancel()
        super.onDestroy()
    }

    // ---------- Focus tracking ----------

    private fun updateFromFocus() {
        // Never hide the bubble mid-recording or while the message is being prepared.
        if (state != BubbleView.State.IDLE) return
        if (!prefs.overlayEnabled) {
            hideBubble()
            return
        }
        val node = findFocusedEditable()
        val keyboardOk = !prefs.onlyWithKeyboard || isKeyboardVisible()
        if (node != null && keyboardOk) {
            target = node
            showBubble()
        } else {
            target = null
            hideBubble()
        }
    }

    private fun isKeyboardVisible(): Boolean = try {
        windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
    } catch (e: Exception) {
        true
    }

    private fun findFocusedEditable(): AccessibilityNodeInfo? {
        try {
            val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null && focused.isEditable) return focused
            for (w in windows) {
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val f = w.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: continue
                if (f.isEditable) return f
            }
        } catch (_: Exception) {
        }
        return null
    }

    // ---------- Bubble ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        if (bubble != null) return
        val size = dp(60)
        val dm = resources.displayMetrics
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.bubbleX.takeIf { it >= 0 } ?: (dm.widthPixels - size - dp(8))
            y = prefs.bubbleY.takeIf { it >= 0 } ?: (dm.heightPixels * 0.30f).toInt()
            x = x.coerceIn(0, (dm.widthPixels - size).coerceAtLeast(0))
            y = y.coerceIn(0, (dm.heightPixels - size).coerceAtLeast(0))
        }

        val view = BubbleView(this)
        view.state = state
        view.contentDescription = "TalkType microphone"

        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var downAt = 0L

        view.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY
                    startX = lp.x; startY = lp.y
                    dragging = false
                    downAt = ev.eventTime
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        lp.x = (startX + dx).toInt().coerceIn(0, (dm.widthPixels - size).coerceAtLeast(0))
                        lp.y = (startY + dy).toInt().coerceIn(0, (dm.heightPixels - size).coerceAtLeast(0))
                        try {
                            wm.updateViewLayout(view, lp)
                        } catch (_: Exception) {
                        }
                    }
                }

                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        prefs.bubbleX = lp.x
                        prefs.bubbleY = lp.y
                    } else if (ev.eventTime - downAt > 600) {
                        onBubbleLongPress()
                    } else {
                        onBubbleTap()
                    }
                }
            }
            true
        }

        try {
            wm.addView(view, lp)
            bubble = view
            params = lp
        } catch (e: Exception) {
            bubble = null
        }
    }

    private fun hideBubble() {
        val b = bubble ?: return
        try {
            wm.removeView(b)
        } catch (_: Exception) {
        }
        bubble = null
        params = null
    }

    private fun setState(s: BubbleView.State) {
        state = s
        bubble?.state = s
    }

    private fun buzz() {
        try {
            val v = getSystemService(Vibrator::class.java) ?: return
            v.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    private fun onBubbleTap() {
        when (state) {
            BubbleView.State.IDLE -> startRecording()
            BubbleView.State.RECORDING -> {
                buzz()
                if (recorder != null) finishGeminiRecording() else speech.stop()
            }
            BubbleView.State.PROCESSING -> Unit
            BubbleView.State.RETRY -> pendingAudio?.let { sendAudio(it) } ?: backToIdle()
        }
    }

    private fun onBubbleLongPress() {
        when (state) {
            BubbleView.State.RETRY -> {
                pendingAudio = null
                buzz()
                toast("Recording discarded")
                backToIdle()
            }
            BubbleView.State.IDLE -> rememberSelectedWord()
            else -> onBubbleTap()
        }
    }

    /** Hold the bubble with a word selected in the text box → it's added to My words. */
    private fun rememberSelectedWord() {
        val node = target?.takeIf { it.refresh() && it.isEditable } ?: findFocusedEditable()
        val text = node?.let { currentText(it) }.orEmpty()
        val start = node?.textSelectionStart ?: -1
        val end = node?.textSelectionEnd ?: -1
        val selected = if (start in 0 until end && end <= text.length) text.substring(start, end).trim() else ""
        if (selected.isNotEmpty() && selected.length <= 60) {
            buzz()
            toast(if (prefs.addWord(selected)) "Added \"$selected\" to My words" else "\"$selected\" is already in My words")
        } else {
            toast("Select a word in the text box first, then hold the bubble to remember it")
        }
    }

    private fun startRecording() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            toast("Allow the microphone in TalkType first")
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        // Remember the text box now, in case focus moves while we work.
        findFocusedEditable()?.let { target = it }
        screenContext = if (prefs.screenContext) ScreenContext.capture(this, target) else ""
        targetPackage = target?.packageName?.toString() ?: rootInActiveWindow?.packageName?.toString().orEmpty()
        buzz()
        setState(BubbleView.State.RECORDING)
        if (prefs.useEarphoneMic) headset.enable()
        if (prefs.effectiveEngine != Prefs.ENGINE_PHONE) {
            val rec = AudioRecorder(
                preferredDevice = headset.inputDevice,
                noiseReduction = prefs.noiseReduction,
                onLevel = { bubble?.level = it },
                onMaxReached = {
                    if (state == BubbleView.State.RECORDING && recorder != null) {
                        toast("5 minute limit reached – sending")
                        finishGeminiRecording()
                    }
                },
            )
            if (rec.start()) {
                recorder = rec
                return
            }
            toast("Couldn't open the mic – using phone speech instead")
        }
        speech.start()
    }

    // ---------- Whisper / Gemini listening ----------

    private fun finishGeminiRecording() {
        val rec = recorder ?: return
        recorder = null
        val pcm = rec.stop()
        headset.disable()
        if (rec.peak == 0) {
            toast("The mic was silenced by Android. Switch Speech to 'Phone' in TalkType.")
            backToIdle()
            return
        }
        setState(BubbleView.State.PROCESSING)
        scope.launch {
            // Cut silence and compress off the main thread.
            val audio = kotlinx.coroutines.withContext(Dispatchers.Default) {
                val trimmed = AudioTools.trimSilence(pcm)
                if (trimmed.size < AudioRecorder.RATE * 2 * 3 / 10) null // under 0.3 s of speech
                else AudioTools.prepare(trimmed, rec.wavOf(trimmed), cacheDir, prefs.compressAudio)
            }
            if (audio == null) {
                toast("Didn't catch that")
                backToIdle()
            } else {
                sendAudio(audio)
            }
        }
    }

    private fun sendAudio(wav: Audio) {
        setState(BubbleView.State.PROCESSING)
        val context = screenContext
        val pkg = targetPackage
        scope.launch {
            try {
                val tp = TextProcessor(this@TalkTypeService)
                val result: TextProcessor.Result = if (prefs.effectiveEngine == Prefs.ENGINE_WHISPER) {
                    try {
                        tp.processWhisper(wav, context, pkg)
                    } catch (e: Exception) {
                        // Whisper down or limit hit: let Gemini listen instead, if it can.
                        if (!prefs.canGeminiAudio) throw Exception("Whisper: ${e.message}")
                        val viaGemini = try {
                            tp.processAudio(wav, context, pkg)
                        } catch (g: Exception) {
                            throw Exception("Whisper: ${e.message} | Gemini: ${g.message}")
                        }
                        TextProcessor.Result(viaGemini, "Whisper unavailable (${e.message}), used Gemini")
                    }
                } else {
                    TextProcessor.Result(tp.processAudio(wav, context, pkg), null)
                }
                pendingAudio = null
                if (result.text.isBlank()) toast("Didn't hear any speech") else insertText(result.text)
                result.note?.let { toast(it) }
                backToIdle()
            } catch (e: Exception) {
                // Keep the recording so nothing is lost: tap to retry, hold to discard.
                pendingAudio = wav
                setState(BubbleView.State.RETRY)
                val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
                prefs.lastError = "$time – ${e.message}"
                if (prefs.effectiveEngine == Prefs.ENGINE_PHONE && prefs.engine != Prefs.ENGINE_PHONE) {
                    // A free limit was hit: this recording can't be sent, but the next ones will use phone speech.
                    toast("${e.message}. Hold the bubble to discard this one; your next messages will use phone speech until the limit resets.", long = true)
                } else {
                    toast("Couldn't send: ${e.message}\nTap the bubble to retry, hold to discard.", long = true)
                }
            }
        }
    }

    // ---------- Speech callbacks ----------

    override fun onLevel(level: Float) {
        bubble?.level = level
    }

    override fun onFinished(text: String) {
        headset.disable()
        if (text.isBlank()) {
            toast("Didn't catch that")
            backToIdle()
            return
        }
        setState(BubbleView.State.PROCESSING)
        scope.launch {
            val result = TextProcessor(this@TalkTypeService).process(text, screenContext, targetPackage)
            insertText(result.text)
            result.note?.let { toast(it) }
            backToIdle()
        }
    }

    override fun onFailed(message: String) {
        headset.disable()
        toast(message)
        backToIdle()
    }

    private fun backToIdle() {
        setState(BubbleView.State.IDLE)
        handler.removeCallbacks(checkFocus)
        handler.postDelayed(checkFocus, 300)
    }

    // ---------- Typing into the chat box ----------

    private fun insertText(text: String) {
        prefs.count("messages")
        val node = target?.takeIf { it.refresh() && it.isEditable } ?: findFocusedEditable()
        if (node == null) {
            copyToClipboard(text)
            toast("Copied – paste it into your chat")
            return
        }

        val existing = currentText(node)
        var start = node.textSelectionStart
        var end = node.textSelectionEnd
        if (start < 0 || end < 0 || start > existing.length || end > existing.length) {
            start = existing.length
            end = existing.length
        }
        if (start > end) start = end.also { end = start }

        val before = existing.substring(0, start)
        val after = existing.substring(end)
        val insert = (if (before.isNotEmpty() && !before.last().isWhitespace()) " " else "") + text
        val newText = before + insert + after

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            val cursor = before.length + insert.length
            node.performAction(
                AccessibilityNodeInfo.ACTION_SET_SELECTION,
                Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
                }
            )
        } else {
            copyToClipboard(text)
            if (!node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                toast("Copied – long-press the chat box to paste")
            }
        }
    }

    /**
     * The text already typed in the box. Apps like WhatsApp report their grey placeholder
     * ("Message") as if it were real text, so we detect and ignore that.
     */
    private fun currentText(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString() ?: return ""
        if (text.isBlank()) return ""
        if (Build.VERSION.SDK_INT >= 26) {
            if (node.isShowingHintText) return ""
            val hint = node.hintText?.toString()
            if (!hint.isNullOrBlank() && text.trim() == hint.trim()) return ""
        }
        val cursorAtStart = node.textSelectionStart <= 0 && node.textSelectionEnd <= 0
        if (cursorAtStart && text.trim().lowercase() in PLACEHOLDERS) return ""
        return text
    }

    private fun copyToClipboard(text: String) {
        getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("TalkType", text))
    }

    private fun toast(msg: String, long: Boolean = false) {
        Toast.makeText(this, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    companion object {
        private val PLACEHOLDERS = setOf(
            "message", "type a message", "type a message…", "type a message...", "write a message",
            "write a message…", "write a message...", "text message", "send a message", "aa",
            "message…", "message...", "reply", "write a reply", "add a comment", "add a comment…",
            "search", "chat", "imessage", "rcs message", "sms",
        )
    }
}
