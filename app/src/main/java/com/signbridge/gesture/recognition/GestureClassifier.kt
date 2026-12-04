package com.signbridge.gesture.recognition

import com.signbridge.gesture.domain.GestureType
import com.signbridge.gesture.domain.Handedness
import com.signbridge.gesture.domain.LandmarkPoint
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Lightweight geometric classifier on MediaPipe hand landmarks.
 * Works independently of UI and can be extended/replaced.
 */
class GestureClassifier {

    data class Classification(
        val gesture: GestureType,
        val confidence: Float
    )

    fun classify(landmarks: List<LandmarkPoint>, handedness: Handedness): Classification {
        if (landmarks.size < 21) return Classification(GestureType.UNKNOWN, 0f)

        val thumb = isThumbExtended(landmarks, handedness)
        val index = isFingerExtended(landmarks, TIP_INDEX, PIP_INDEX, MCP_INDEX)
        val middle = isFingerExtended(landmarks, TIP_MIDDLE, PIP_MIDDLE, MCP_MIDDLE)
        val ring = isFingerExtended(landmarks, TIP_RING, PIP_RING, MCP_RING)
        val pinky = isFingerExtended(landmarks, TIP_PINKY, PIP_PINKY, MCP_PINKY)

        val extendedCount = listOf(thumb, index, middle, ring, pinky).count { it }
        val pinch = isPinching(landmarks)
        val thumbDir = thumbDirection(landmarks)
        val palmFacing = palmFacingScore(landmarks)

        val candidates = mutableListOf<Classification>()

        fun add(gesture: GestureType, score: Float) {
            candidates += Classification(gesture, score.coerceIn(0f, 1f))
        }

        // Pinch
        if (pinch && !middle && !ring && !pinky) {
            add(GestureType.PINCH, 0.75f + if (index || thumb) 0.15f else 0f)
        }
        // Open palm
        if (extendedCount >= 4 && palmFacing > 0.45f) {
            add(GestureType.OPEN_PALM, 0.6f + 0.08f * extendedCount + 0.1f * palmFacing)
        }
        // Fist
        if (extendedCount == 0) {
            add(GestureType.FIST, 0.88f - 0.2f * palmFacing)
        }
        // Pointing
        if (index && !middle && !ring && !pinky) {
            add(GestureType.POINTING, 0.86f + if (!thumb) 0.06f else 0f)
        }
        // Peace
        if (index && middle && !ring && !pinky) {
            add(GestureType.PEACE, 0.9f)
        }
        // Three
        if (index && middle && ring && !pinky) {
            add(GestureType.THREE, 0.86f)
        }
        // Rock
        if (index && pinky && !middle && !ring) {
            add(GestureType.ROCK, 0.9f)
        }
        // Thumbs up/down
        if (thumb && !index && !middle && !ring && !pinky) {
            if (thumbDir > 0.35f) add(GestureType.THUMBS_UP, 0.82f + thumbDir * 0.15f)
            if (thumbDir < -0.35f) add(GestureType.THUMBS_DOWN, 0.82f + (-thumbDir) * 0.15f)
        }

        val best = candidates.maxByOrNull { it.confidence } ?: Classification(GestureType.UNKNOWN, 0f)
        // Penalize ambiguous low-margin cases
        val sorted = candidates.sortedByDescending { it.confidence }
        val margin = if (sorted.size >= 2) sorted[0].confidence - sorted[1].confidence else sorted.firstOrNull()?.confidence ?: 0f
        val adjusted = if (margin < 0.08f) best.copy(confidence = best.confidence * 0.75f) else best
        return if (adjusted.confidence < 0.45f) Classification(GestureType.UNKNOWN, adjusted.confidence) else adjusted
    }

    private fun isFingerExtended(lm: List<LandmarkPoint>, tip: Int, pip: Int, mcp: Int): Boolean {
        val wrist = lm[WRIST]
        val tipD = distance(lm[tip], wrist)
        val pipD = distance(lm[pip], wrist)
        val mcpD = distance(lm[mcp], wrist)
        val straight = tipD > pipD * 1.05f && pipD > mcpD * 1.02f
        val vertical = (lm[pip].y - lm[tip].y) > 0.02f
        return straight || (tipD > pipD * 1.1f && vertical)
    }

    private fun isThumbExtended(lm: List<LandmarkPoint>, handedness: Handedness): Boolean {
        val tip = lm[TIP_THUMB]
        val ip = lm[IP_THUMB]
        val mcp = lm[MCP_THUMB]
        val indexMcp = lm[MCP_INDEX]
        val spread = distance(tip, indexMcp)
        val base = distance(mcp, indexMcp)
        val lateral = when (handedness) {
            Handedness.LEFT -> tip.x < ip.x - 0.015f
            Handedness.RIGHT -> tip.x > ip.x + 0.015f
            Handedness.UNKNOWN, Handedness.BOTH -> abs(tip.x - ip.x) > 0.03f
        }
        return spread > base * 1.2f && lateral
    }

    private fun isPinching(lm: List<LandmarkPoint>): Boolean {
        val d = distance(lm[TIP_THUMB], lm[TIP_INDEX])
        val ref = distance(lm[MCP_INDEX], lm[WRIST]).coerceAtLeast(0.0001f)
        return d < ref * 0.35f
    }

    private fun thumbDirection(lm: List<LandmarkPoint>): Float {
        // positive when thumb tip is above wrist (up), negative when below (down)
        val dy = lm[WRIST].y - lm[TIP_THUMB].y
        val dx = abs(lm[TIP_THUMB].x - lm[WRIST].x)
        return dy / (dx + 0.1f)
    }

    private fun palmFacingScore(lm: List<LandmarkPoint>): Float {
        // crude heuristic: open palm tends to have larger hand span and tips above wrist
        val span = distance(lm[TIP_INDEX], lm[TIP_PINKY])
        val size = distance(lm[WRIST], lm[MCP_MIDDLE]).coerceAtLeast(0.0001f)
        val tipsAbove = listOf(TIP_INDEX, TIP_MIDDLE, TIP_RING, TIP_PINKY).count { lm[it].y < lm[WRIST].y - 0.05f }
        return ((span / size).coerceIn(0f, 1.8f) / 1.8f) * 0.6f + (tipsAbove / 4f) * 0.4f
    }

    private fun distance(a: LandmarkPoint, b: LandmarkPoint): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private companion object {
        const val WRIST = 0
        const val MCP_THUMB = 2
        const val IP_THUMB = 3
        const val TIP_THUMB = 4
        const val MCP_INDEX = 5
        const val PIP_INDEX = 6
        const val TIP_INDEX = 8
        const val MCP_MIDDLE = 9
        const val PIP_MIDDLE = 10
        const val TIP_MIDDLE = 12
        const val MCP_RING = 13
        const val PIP_RING = 14
        const val TIP_RING = 16
        const val MCP_PINKY = 17
        const val PIP_PINKY = 18
        const val TIP_PINKY = 20
    }
}
