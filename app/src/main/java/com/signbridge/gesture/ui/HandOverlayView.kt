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
import kotlin.math.max

/**
 * Draws the tracked hand skeletons (21 landmarks per hand) and a small gesture label per hand
 * on top of the camera preview. Coordinates are mapped with the same "fill center" crop
 * PreviewView uses, so the overlay lines up in portrait and landscape.
 */
class HandOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var frame: RecognitionFrame? = null

    private val density = resources.displayMetrics.density
    private val leftColor = ContextCompat.getColor(context, R.color.status_ok)
    private val rightColor = ContextCompat.getColor(context, R.color.text_primary)

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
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

    fun setFrame(f: RecognitionFrame?) {
        frame = f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val f = frame ?: return
        if (f.imageWidth <= 0 || f.imageHeight <= 0 || f.hands.isEmpty()) return

        val scale = max(width.toFloat() / f.imageWidth, height.toFloat() / f.imageHeight)
        val dx = (width - f.imageWidth * scale) / 2f
        val dy = (height - f.imageHeight * scale) / 2f

        for (hand in f.hands) {
            val lm = hand.observation.landmarks
            if (lm.size < 21) continue
            val color = if (hand.observation.handedness == Handedness.LEFT) leftColor else rightColor
            linePaint.color = Color.argb(200, Color.red(color), Color.green(color), Color.blue(color))
            pointPaint.color = color

            var top = Float.MAX_VALUE
            var minX = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var k = 0
            var i = 0
            while (i < CONNECTIONS.size) {
                val a = lm[CONNECTIONS[i]]
                val b = lm[CONNECTIONS[i + 1]]
                segments[k++] = a.x * f.imageWidth * scale + dx
                segments[k++] = a.y * f.imageHeight * scale + dy
                segments[k++] = b.x * f.imageWidth * scale + dx
                segments[k++] = b.y * f.imageHeight * scale + dy
                i += 2
            }
            canvas.drawLines(segments, linePaint)

            val radius = 3.5f * density
            for (p in lm) {
                val px = p.x * f.imageWidth * scale + dx
                val py = p.y * f.imageHeight * scale + dy
                canvas.drawCircle(px, py, radius, pointPaint)
                if (py < top) top = py
                if (px < minX) minX = px
                if (px > maxX) maxX = px
            }

            val result = hand.result
            if (result.gesture.isKnown) {
                val text = result.label
                val tw = labelText.measureText(text)
                val padH = 8f * density
                val padV = 5f * density
                val cx = (minX + maxX) / 2f
                val bottom = (top - 8f * density).coerceAtLeast(labelText.textSize + padV * 2)
                rect.set(cx - tw / 2f - padH, bottom - labelText.textSize - padV * 2, cx + tw / 2f + padH, bottom)
                canvas.drawRoundRect(rect, 10f * density, 10f * density, labelBg)
                canvas.drawText(text, rect.left + padH, rect.bottom - padV - labelText.descent(), labelText)
            }
        }
    }

    private companion object {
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
