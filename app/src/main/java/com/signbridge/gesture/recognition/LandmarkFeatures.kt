package com.signbridge.gesture.recognition

import com.signbridge.gesture.domain.Handedness
import com.signbridge.gesture.domain.LandmarkPoint
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Turns raw MediaPipe landmarks into a translation/scale-invariant feature vector used for
 * trained (custom) gestures. Left hands are mirrored so one model serves both hands.
 */
object LandmarkFeatures {
    const val POINTS = 21
    const val SINGLE_SIZE = POINTS * 3
    const val DOUBLE_SIZE = SINGLE_SIZE * 2 + 3

    private const val WRIST = 0
    private const val MCP_MIDDLE = 9

    /** Single-hand features. [aspect] = imageWidth / imageHeight so x/y use the same units. */
    fun single(lm: List<LandmarkPoint>, handedness: Handedness, aspect: Float): FloatArray {
        val out = FloatArray(SINGLE_SIZE)
        fill(lm, flipX = handedness == Handedness.LEFT, aspect = aspect, out = out, offset = 0)
        return out
    }

    /** Two-hand features: both hands (no mirroring) + the relative position of the wrists. */
    fun double(left: List<LandmarkPoint>, right: List<LandmarkPoint>, aspect: Float): FloatArray {
        val out = FloatArray(DOUBLE_SIZE)
        fill(left, flipX = false, aspect = aspect, out = out, offset = 0)
        fill(right, flipX = false, aspect = aspect, out = out, offset = SINGLE_SIZE)
        val scale = (palmSize(left, aspect) + palmSize(right, aspect)) / 2f
        val lw = left[WRIST]
        val rw = right[WRIST]
        out[SINGLE_SIZE * 2] = (rw.x - lw.x) * aspect / scale
        out[SINGLE_SIZE * 2 + 1] = (rw.y - lw.y) / scale
        out[SINGLE_SIZE * 2 + 2] = (rw.z - lw.z) * aspect / scale
        return out
    }

    /** Root-mean-square distance between two equally sized vectors. */
    fun rms(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) {
            val d = a[i] - b[i]
            sum += d * d
        }
        return sqrt(sum / a.size)
    }

    private fun fill(lm: List<LandmarkPoint>, flipX: Boolean, aspect: Float, out: FloatArray, offset: Int) {
        val scale = palmSize(lm, aspect)
        val w = lm[WRIST]
        val sign = if (flipX) -1f else 1f
        for (i in 0 until POINTS) {
            val p = lm[i]
            out[offset + i * 3] = sign * (p.x - w.x) * aspect / scale
            out[offset + i * 3 + 1] = (p.y - w.y) / scale
            out[offset + i * 3 + 2] = (p.z - w.z) * aspect / scale
        }
    }

    private fun palmSize(lm: List<LandmarkPoint>, aspect: Float): Float {
        val a = lm[WRIST]
        val b = lm[MCP_MIDDLE]
        val dx = (a.x - b.x) * aspect
        val dy = a.y - b.y
        val dz = (a.z - b.z) * aspect
        return max(sqrt(dx * dx + dy * dy + dz * dz), 1e-4f)
    }
}
