package com.signbridge.gesture.recognition

import com.signbridge.gesture.config.GestureConfig
import com.signbridge.gesture.domain.GestureResult

/**
 * Temporal stabilizer for ONE hand: hold detection, transition detection and re-arming.
 * A gesture is committed once it has been seen continuously for the hold duration.
 */
class GestureStabilizer(
    private val configProvider: () -> GestureConfig
) {
    data class StableOutput(
        val result: GestureResult?,
        val isTransition: Boolean,
        val isNewCommitted: Boolean
    )

    private var candidateKey = ""
    private var candidateSinceMs = 0L
    private var committedKey = ""
    private var committedAtMs = 0L

    fun consume(raw: GestureResult?): StableOutput {
        val cfg = configProvider()
        if (raw == null) return StableOutput(null, isTransition = false, isNewCommitted = false)

        val now = raw.timestampMs
        val effective = if (raw.gesture.isKnown && raw.confidence >= cfg.confidenceThreshold) raw else raw.asUnknown()
        val key = if (effective.gesture.isKnown) effective.key else ""

        if (key != candidateKey) {
            candidateKey = key
            candidateSinceMs = now
        }

        if (key.isEmpty()) {
            // Neutral for a moment: allow the same gesture to be committed again later.
            if (now - candidateSinceMs >= REARM_MS) committedKey = ""
            return StableOutput(effective.copy(held = false), isTransition = false, isNewCommitted = false)
        }

        if (now - candidateSinceMs < cfg.holdDurationMs) {
            return StableOutput(effective.copy(held = false), isTransition = false, isNewCommitted = false)
        }

        val isNew = key != committedKey && (now - committedAtMs >= cfg.minTransitionIntervalMs)
        val isTransition = isNew && committedKey.isNotEmpty()
        if (isNew) {
            committedKey = key
            committedAtMs = now
        }
        return StableOutput(effective.copy(held = true), isTransition = isTransition, isNewCommitted = isNew)
    }

    fun reset() {
        candidateKey = ""
        candidateSinceMs = 0L
        committedKey = ""
        committedAtMs = 0L
    }

    private companion object {
        const val REARM_MS = 400L
    }
}
