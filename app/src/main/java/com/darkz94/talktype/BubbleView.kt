package com.darkz94.talktype

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.min

/** The floating mic bubble. Purple = ready, red = recording, amber = working, orange = tap to retry. */
@SuppressLint("ViewConstructor")
class BubbleView(context: Context) : View(context) {

    enum class State { IDLE, RECORDING, PROCESSING, RETRY }

    var state: State = State.IDLE
        set(value) {
            field = value
            contentDescription = when (value) {
                State.IDLE -> "Ready. Tap to start recording"
                State.RECORDING -> "Recording. Tap to stop"
                State.PROCESSING -> "Preparing your message"
                State.RETRY -> "Could not send. Tap to retry or hold to discard"
            }
            if (value != State.RECORDING) level = 0f
            invalidate()
        }

    var level: Float = 0f
        set(value) {
            // Smooth it a little so the halo doesn't flicker.
            field = field * 0.6f + value * 0.4f
            invalidate()
        }

    /** Short label shown in a small dot (e.g. the tone for the next message). */
    var badge: String? = null
        set(value) {
            field = value
            invalidate()
        }

    private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF6C4CE0.toInt()
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private var dotsPhase = 0
    private val dotsTick = object : Runnable {
        override fun run() {
            if (state == State.PROCESSING) {
                dotsPhase = (dotsPhase + 1) % 3
                invalidate()
            }
            postDelayed(this, 300)
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val whiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()

    init {
        // Needed for the soft drop shadow.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(dotsTick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(dotsTick)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawBody(canvas)
        val b = badge ?: return
        val outer = min(width, height) / 2f
        val br = outer * 0.34f
        val bx = width - br
        val by = br
        canvas.drawCircle(bx, by, br, badgeFill)
        badgeText.textSize = br * 1.05f
        canvas.drawText(b, bx, by - (badgeText.descent() + badgeText.ascent()) / 2, badgeText)
    }

    private fun drawBody(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val outer = min(width, height) / 2f
        val r = outer * 0.78f

        val color = when (state) {
            State.IDLE -> 0xFF6C4CE0.toInt()
            State.RECORDING -> 0xFFE53935.toInt()
            State.PROCESSING -> 0xFFF59E0B.toInt()
            State.RETRY -> 0xFFEA580C.toInt()
        }

        if (state == State.RECORDING) {
            halo.color = color
            halo.alpha = (60 + 120 * level).toInt()
            canvas.drawCircle(cx, cy, r + (outer - r) * (0.4f + 0.6f * level), halo)
        }

        fill.color = color
        fill.setShadowLayer(outer * 0.12f, 0f, outer * 0.04f, 0x55000000)
        canvas.drawCircle(cx, cy, r, fill)

        if (state == State.PROCESSING) {
            val dotR = r * 0.11f
            for (i in 0..2) {
                white.alpha = if (i == dotsPhase) 255 else 120
                canvas.drawCircle(cx + (i - 1) * r * 0.36f, cy, dotR, white)
            }
            white.alpha = 255
            return
        }

        if (state == State.RETRY) {
            // Circular "retry" arrow
            whiteStroke.strokeWidth = r * 0.12f
            val a = r * 0.42f
            rect.set(cx - a, cy - a, cx + a, cy + a)
            canvas.drawArc(rect, -60f, 290f, false, whiteStroke)
            // Arrow head at the end of the arc (pointing clockwise, top-right)
            val ang = Math.toRadians(-60.0)
            val ex = cx + a * Math.cos(ang).toFloat()
            val ey = cy + a * Math.sin(ang).toFloat()
            val h = r * 0.22f
            canvas.drawLine(ex, ey, ex - h, ey - h * 0.15f, whiteStroke)
            canvas.drawLine(ex, ey, ex + h * 0.15f, ey + h, whiteStroke)
            return
        }

        // Mic icon
        val m = r
        rect.set(cx - m * 0.17f, cy - m * 0.48f, cx + m * 0.17f, cy + m * 0.08f)
        canvas.drawRoundRect(rect, m * 0.17f, m * 0.17f, white)
        whiteStroke.strokeWidth = m * 0.08f
        rect.set(cx - m * 0.32f, cy - m * 0.28f, cx + m * 0.32f, cy + m * 0.26f)
        canvas.drawArc(rect, 0f, 180f, false, whiteStroke)
        canvas.drawLine(cx, cy + m * 0.26f, cx, cy + m * 0.42f, whiteStroke)
        canvas.drawLine(cx - m * 0.16f, cy + m * 0.42f, cx + m * 0.16f, cy + m * 0.42f, whiteStroke)
    }
}

