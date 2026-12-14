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
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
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

    // Tone picked from the bubble for the next message only, and the tone locked in for this recording.
    private var oneOffTone: Tone? = null
    private var recordingTone: Tone? = null

    // Undo
    private data class LastInsert(
        val node: AccessibilityNodeInfo, val before: String, val after: String, val inserted: String, val cursor: Int,
    )
    private var lastInsert: LastInsert? = null
    private var undoView: View? = null
    private var pickerView: View? = null
    private val hideUndo = Runnable { removeOverlay(undoView); undoView = null }
    private val hidePicker = Runnable { removeOverlay(pickerView); pickerView = null }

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
        hideUndo.run()
        hidePicker.run()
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
            updateBadge()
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

    /** A text box TalkType may type into: editable, not a password field, not in an excluded app. */
    private fun allowed(n: AccessibilityNodeInfo): Boolean =
        n.isEditable && !n.isPassword && !prefs.isExcluded(n.packageName?.toString().orEmpty())

    /**
     * The focused text box, or null.
     * Looks in the active window first, then every app window (the one with keyboard focus first),
     * because while your finger is on the bubble Android can treat the bubble as the "active" window.
     * A focused password field or excluded app gives null, so the bubble stays away from it.
     */
    private fun findFocusedEditable(): AccessibilityNodeInfo? = focusedInput()?.takeIf { allowed(it) }

    /** True when the focused box is one TalkType must not touch (password field / excluded app). */
    private fun focusIsBlocked(): Boolean = focusedInput()?.let { it.isEditable && !allowed(it) } ?: false

    private fun focusedInput(): AccessibilityNodeInfo? {
        try {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?.takeIf { it.isEditable }?.let { return it }
            val appWindows = windows
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .sortedByDescending { (if (it.isFocused) 2 else 0) + (if (it.isActive) 1 else 0) }
            for (w in appWindows) {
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
        val size = dp(listOf(48, 60, 72)[prefs.bubbleSize.coerceIn(0, 2)])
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
        view.alpha = idleAlpha()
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
                        if (prefs.snapToEdge) {
                            lp.x = if (lp.x + size / 2 < dm.widthPixels / 2) 0 else (dm.widthPixels - size).coerceAtLeast(0)
                            try { wm.updateViewLayout(view, lp) } catch (_: Exception) {}
                        }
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
        handler.removeCallbacks(hideUndo); hideUndo.run()
        handler.removeCallbacks(hidePicker); hidePicker.run()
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
        bubble?.alpha = if (s == BubbleView.State.IDLE) idleAlpha() else 1f
    }

    private fun idleAlpha() = prefs.bubbleOpacity.coerceIn(30, 100) / 100f

    private fun currentPackage(): String =
        target?.packageName?.toString() ?: rootInActiveWindow?.packageName?.toString().orEmpty()

    /** Tone for the next message: one-off pick → this app's tone → the main setting. */
    private fun effectiveTone(pkg: String = currentPackage()): Tone =
        oneOffTone ?: prefs.appTone(pkg) ?: prefs.tone

    private fun updateBadge() {
        val t = effectiveTone()
        bubble?.badge = if (t == prefs.tone && oneOffTone == null) null else t.label.take(2)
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
            showTonePicker()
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
        if (focusIsBlocked()) {
            toast("TalkType is off in this text box (password field or excluded app)")
            updateFromFocus()
            return
        }
        // Use the focused box; if Android can't report it right now, keep the one the bubble appeared for.
        val destination = findFocusedEditable() ?: target?.takeIf { it.refresh() && allowed(it) }
        if (destination == null) toast("Couldn't find the text box – your message will be copied instead")
        target = destination
        handler.removeCallbacks(hideUndo); hideUndo.run()
        handler.removeCallbacks(hidePicker); hidePicker.run()
        lastInsert = null
        screenContext = if (prefs.screenContext && !prefs.privateMode) ScreenContext.capture(this, target) else ""
        targetPackage = currentPackage()
        recordingTone = effectiveTone(targetPackage)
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
                else AudioTools.prepare(
                    trimmed, rec.wavOf(trimmed), cacheDir,
                    compress = prefs.compressAudio && prefs.effectiveEngine != Prefs.ENGINE_LOCAL,
                )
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
                val tp = TextProcessor(this@TalkTypeService, recordingTone)
                val result: TextProcessor.Result = if (prefs.effectiveEngine == Prefs.ENGINE_LOCAL) {
                    tp.processLocal(wav, context, pkg)
                } else if (prefs.effectiveEngine == Prefs.ENGINE_WHISPER) {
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
            val result = TextProcessor(this@TalkTypeService, recordingTone).process(text, screenContext, targetPackage)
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
        updateBadge()
        handler.removeCallbacks(checkFocus)
        handler.postDelayed(checkFocus, 300)
    }

    // ---------- Typing into the chat box ----------

    private fun insertText(text: String) {
        prefs.count("messages")
        val focused = findFocusedEditable()
        val original = target
        val node: AccessibilityNodeInfo? = if (original == null) {
            focused // we never knew the box, so use whatever box you're in now
        } else {
            val still = original.takeIf { it.refresh() && allowed(it) }
            when {
                still == null -> null                       // the original box is gone (chat closed)
                focused == null || focused == still -> still // same box, or focus briefly unreadable
                else -> null                                 // you moved to a different box: don't type there
            }
        }
        if (node == null) {
            prefs.addHistory(text, "")
            oneOffTone = null
            copyToClipboard(text)
            toast("Destination changed. Message copied — paste it where you want it.", long = true)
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
        oneOffTone = null // the one-off tone has been used
        prefs.addHistory(text, ScreenContext.appName(this, node.packageName?.toString().orEmpty()))
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            lastInsert = LastInsert(node, existing, newText, insert, start)
            showUndo()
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

    // ---------- Undo ----------

    private fun undoLast() {
        val li = lastInsert ?: return
        lastInsert = null
        handler.removeCallbacks(hideUndo); hideUndo.run()
        val node = li.node.takeIf { it.refresh() && allowed(it) }
        if (node == null) {
            toast("Couldn't undo – the chat box is gone")
            return
        }
        val current = currentText(node)
        val ins = li.inserted
        val firstAt = if (ins.isNotEmpty()) current.indexOf(ins) else -1
        val restored = when {
            current == li.after -> li.before
            // You typed a bit more after it: remove the dictated text only if it's there exactly once.
            firstAt >= 0 && current.indexOf(ins, firstAt + 1) < 0 ->
                current.removeRange(firstAt, firstAt + ins.length)
            else -> {
                toast("The text changed, so it couldn't be undone")
                return
            }
        }
        val ok = node.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, restored) }
        )
        if (ok) {
            val c = li.cursor.coerceIn(0, restored.length)
            node.performAction(
                AccessibilityNodeInfo.ACTION_SET_SELECTION,
                Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, c)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, c)
                }
            )
            buzz()
        } else {
            toast("Couldn't undo in this app")
        }
    }

    private fun showUndo() {
        handler.removeCallbacks(hideUndo); hideUndo.run()
        val bp = params ?: return
        val pill = pill("↶  Undo", selected = false).apply { setOnClickListener { undoLast() } }
        undoView = addBeside(pill, bp)
        handler.postDelayed(hideUndo, 6000)
    }

    // ---------- Quick tone picker (hold the bubble) ----------

    private fun showTonePicker() {
        handler.removeCallbacks(hidePicker); hidePicker.run()
        handler.removeCallbacks(hideUndo); hideUndo.run()
        val bp = params ?: return
        val pkg = currentPackage()
        val app = ScreenContext.appName(this, pkg)
        val current = effectiveTone(pkg)
        var pinMode = false

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply { setColor(0xF0202124.toInt()); cornerRadius = dp(18).toFloat() }
        }
        val title = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt()); textSize = 13f
            text = "Tone for the next message"
            setPadding(dp(4), 0, dp(4), dp(6))
        }
        col.addView(title)

        val chips = mutableListOf<TextView>()
        Tone.entries.chunked(3).forEach { rowTones ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowTones.forEach { t ->
                val chip = pill(t.label, selected = t == current).apply {
                    setOnClickListener {
                        if (pinMode) {
                            prefs.setAppTone(pkg, t)
                            oneOffTone = null
                            toast("${t.label} is now the tone for $app")
                        } else {
                            oneOffTone = t
                            toast("Next message: ${t.label}")
                        }
                        updateBadge()
                        handler.removeCallbacks(hidePicker); hidePicker.run()
                    }
                }
                chips += chip
                row.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            col.addView(row)
        }

        if (pkg.isNotEmpty()) {
            val pin = pill("📌 Always in $app", selected = false)
            pin.setOnClickListener {
                pinMode = !pinMode
                styleChip(pin, pinMode)
                title.text = if (pinMode) "Pick the tone to always use in $app" else "Tone for the next message"
            }
            col.addView(pin, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(3), dp(6), dp(3), dp(3)) })
            if (prefs.appTone(pkg) != null) {
                val reset = pill("Use my main tone in $app", selected = false)
                reset.setOnClickListener {
                    prefs.setAppTone(pkg, null)
                    oneOffTone = null
                    updateBadge()
                    toast("$app now uses your main tone")
                    handler.removeCallbacks(hidePicker); hidePicker.run()
                }
                col.addView(reset, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
        }

        col.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                handler.removeCallbacks(hidePicker); hidePicker.run()
            }
            false
        }
        buzz()
        pickerView = addAbove(col, bp)
        handler.postDelayed(hidePicker, 10_000)
    }

    // ---------- Small overlay helpers ----------

    private fun styleChip(tv: TextView, selected: Boolean) {
        tv.background = GradientDrawable().apply {
            setColor(if (selected) 0xFF6C4CE0.toInt() else 0xFF3C4043.toInt())
            cornerRadius = dp(16).toFloat()
        }
    }

    private fun pill(label: String, selected: Boolean): TextView = TextView(this).apply {
        text = label
        textSize = 15f
        setTextColor(0xFFFFFFFF.toInt())
        setPadding(dp(14), dp(8), dp(14), dp(8))
        styleChip(this, selected)
    }

    private fun overlayParams(): WindowManager.LayoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    /** Places [v] next to the bubble, on whichever side has room. */
    private fun addBeside(v: View, bp: WindowManager.LayoutParams): View? {
        val dm = resources.displayMetrics
        v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val w = v.measuredWidth
        val h = v.measuredHeight
        val lp = overlayParams().apply {
            x = if (bp.x + bp.width / 2 > dm.widthPixels / 2) bp.x - w - dp(8) else bp.x + bp.width + dp(8)
            x = x.coerceIn(0, (dm.widthPixels - w).coerceAtLeast(0))
            y = bp.y + (bp.height - h) / 2
        }
        return try { wm.addView(v, lp); v } catch (e: Exception) { null }
    }

    /** Places [v] above the bubble (or below if there's no room). */
    private fun addAbove(v: View, bp: WindowManager.LayoutParams): View? {
        val dm = resources.displayMetrics
        v.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels - dp(16), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.UNSPECIFIED
        )
        val w = v.measuredWidth
        val h = v.measuredHeight
        val lp = overlayParams().apply {
            x = (bp.x + bp.width - w).coerceIn(dp(8), (dm.widthPixels - w - dp(8)).coerceAtLeast(dp(8)))
            y = if (bp.y - h - dp(8) >= 0) bp.y - h - dp(8) else bp.y + bp.height + dp(8)
        }
        return try { wm.addView(v, lp); v } catch (e: Exception) { null }
    }

    private fun removeOverlay(v: View?) {
        if (v == null) return
        try { wm.removeView(v) } catch (_: Exception) {}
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

