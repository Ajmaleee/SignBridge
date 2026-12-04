package com.signbridge.gesture.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.signbridge.gesture.R
import com.signbridge.gesture.domain.Handedness
import com.signbridge.gesture.domain.RecognitionFrame
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max

/**
 * Draws the tracked hand skeletons (21 landmarks per hand) and a gesture label per hand on top
 * of the camera preview.
 *
 * Alignment: analysis frames are cropped by CameraX's ViewPort to exactly the visible preview
 * area, so normalized landmark coordinates map straight onto this view ("fill center").
 * Jitter: coordinates go through a One-Euro filter (strong smoothing when the hand is slow,
 * almost none when it moves fast, so it does not lag behind quick motion).
 */
class HandOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private class HandDraw {
        val pts = FloatArray(42)
        val filters = Array(42) { OneEuro() }
        var label: String = ""
        var left = false
        var active = false
        var lastSeenMs = 0L
    }

    private val slots = Array(4) { HandDraw() }

    /** 0 = raw landmarks, 1 = heavy smoothing. */
    var smoothing: Float = 0.5f

    private val density = resources.displayMetrics.density
    private val leftColor = ContextCompat.getColor(context, R.color.status_ok)
    private val rightColor = ContextCompat.getColor(context, R.color.text_primary)

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(150, 17, 18, 20)
    }
    private val labelText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_primary)
        textSize = 14f * density
        isFakeBoldText = true
    }
    private val rect = RectF()
    private val segments = FloatArray(CONNECTIONS.size / 2 * 4)

    /** Hides the skeleton when frames stop arriving, so a stale hand never lingers on screen. */
    private val clearRunnable = Runnable {
        for (s in slots) s.active = false
        invalidate()
    }

    fun setFrame(f: RecognitionFrame?) {
        removeCallbacks(clearRunnable)
        if (f == null || width == 0 || height == 0 || f.imageWidth <= 0 || f.imageHeight <= 0 || f.hands.isEmpty()) {
            for (s in slots) s.active = false
            invalidate()
            return
        }

        val scale = max(width.toFloat() / f.imageWidth, height.toFloat() / f.imageHeight)
        val dx = (width - f.imageWidth * scale) / 2f
        val dy = (height - f.imageHeight * scale) / 2f
        val s = smoothing.coerceIn(0f, 1f)
        val minCutoff = 1f + 10f * (1f - s)
        val t = f.timestampMs

        val seen = BooleanArray(slots.size)
        for (hand in f.hands) {
            val lm = hand.observation.landmarks
            if (lm.size < 21) continue
            val slotIndex = hand.observation.handedness.ordinal.coerceIn(0, slots.size - 1)
            val slot = slots[slotIndex]
            if (!slot.active) for (flt in slot.filters) flt.reset()
            seen[slotIndex] = true
            slot.active = true
            slot.lastSeenMs = t
            slot.left = hand.observation.handedness == Handedness.LEFT
            slot.label = if (hand.result.gesture.isKnown) hand.result.label else ""
            for (i in 0 until 21) {
                val px = lm[i].x * f.imageWidth * scale + dx
                val py = lm[i].y * f.imageHeight * scale + dy
                if (s < 0.02f) {
                    slot.pts[i * 2] = px
                    slot.pts[i * 2 + 1] = py
                } else {
                    slot.pts[i * 2] = slot.filters[i * 2].filter(px, t, minCutoff)
                    slot.pts[i * 2 + 1] = slot.filters[i * 2 + 1].filter(py, t, minCutoff)
                }
            }
        }
        for (i in slots.indices) if (!seen[i]) slots[i].active = false

        postDelayed(clearRunnable, STALE_MS)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        for (s in slots) s.active = false
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(clearRunnable)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        for (slot in slots) {
            if (!slot.active) continue
            val color = if (slot.left) leftColor else rightColor
            linePaint.color = Color.argb(210, Color.red(color), Color.green(color), Color.blue(color))
            pointPaint.color = color

            var k = 0
            var i = 0
            while (i < CONNECTIONS.size) {
                val a = CONNECTIONS[i]
                val b = CONNECTIONS[i + 1]
                segments[k++] = slot.pts[a * 2]
                segments[k++] = slot.pts[a * 2 + 1]
                segments[k++] = slot.pts[b * 2]
                segments[k++] = slot.pts[b * 2 + 1]
                i += 2
            }
            canvas.drawLines(segments, linePaint)

            val radius = 2.5f * density
            var top = Float.MAX_VALUE
            var minX = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            for (p in 0 until 21) {
                val px = slot.pts[p * 2]
                val py = slot.pts[p * 2 + 1]
                canvas.drawCircle(px, py, radius, pointPaint)
                if (py < top) top = py
                if (px < minX) minX = px
                if (px > maxX) maxX = px
            }

            if (slot.label.isNotEmpty()) {
                val tw = labelText.measureText(slot.label)
                val padH = 8f * density
                val padV = 5f * density
                val cx = (minX + maxX) / 2f
                val bottom = (top - 8f * density).coerceAtLeast(labelText.textSize + padV * 2)
                rect.set(cx - tw / 2f - padH, bottom - labelText.textSize - padV * 2, cx + tw / 2f + padH, bottom)
                canvas.drawRoundRect(rect, 10f * density, 10f * density, labelBg)
                canvas.drawText(slot.label, rect.left + padH, rect.bottom - padV - labelText.descent(), labelText)
            }
        }
    }

    /** One-Euro low-pass filter (Casiez et al.) for a single coordinate. */
    private class OneEuro {
        private var x = 0f
        private var dx = 0f
        private var lastT = 0L
        private var init = false

        fun reset() { init = false }

        fun filter(v: Float, tMs: Long, minCutoff: Float): Float {
            if (!init) {
                init = true
                x = v
                dx = 0f
                lastT = tMs
                return v
            }
            val dt = ((tMs - lastT).coerceAtLeast(1L)) / 1000f
            lastT = tMs
            val rawDx = (v - x) / dt
            val aD = alpha(dt, D_CUTOFF)
            dx = aD * rawDx + (1f - aD) * dx
            val cutoff = minCutoff + BETA * abs(dx)
            val a = alpha(dt, cutoff)
            x = a * v + (1f - a) * x
            return x
        }

        private fun alpha(dt: Float, cutoff: Float): Float {
            val tau = 1f / (2f * PI.toFloat() * cutoff)
            return 1f / (1f + tau / dt)
        }

        private companion object {
            const val BETA = 0.02f      // speed coefficient, in pixel units
            const val D_CUTOFF = 1.0f
        }
    }

    private companion object {
        const val STALE_MS = 250L

        /** MediaPipe hand skeleton as index pairs. */
        val CONNECTIONS = intArrayOf(
            0, 1, 1, 2, 2, 3, 3, 4,          // thumb
            0, 5, 5, 6, 6, 7, 7, 8,          // index
            5, 9, 9, 10, 10, 11, 11, 12,     // middle
            9, 13, 13, 14, 14, 15, 15, 16,   // ring
            13, 17, 17, 18, 18, 19, 19, 20,  // pinky
            0, 17                            // palm edge
        )
    }
}
