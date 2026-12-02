package com.signbridge.gesture.recognition

import com.signbridge.gesture.config.GestureConfig
import com.signbridge.gesture.domain.GestureResult
import com.signbridge.gesture.domain.GestureType
import com.signbridge.gesture.domain.Handedness

/**
 * Temporal stabilizer: hold detection, duplicate suppression, transition detection.
 * Stateless with respect to UI; keeps per-hand temporal state.
 */
class GestureStabilizer(
    private val configProvider: () -> GestureConfig
) {
    data class StableOutput(
        val result: GestureResult?,
        val isTransition: Boolean,
        val isNewCommitted: Boolean
    )

    // Backward-compatible name used by coordinator/UI.
    typealias StableResult = StableOutput

    private data class HandState(
        var candidate: GestureType = GestureType.UNKNOWN,
        var candidateSinceMs: Long = 0L,
        var committed: GestureType = GestureType.UNKNOWN,
        var committedAtMs: Long = 0L,
        var lastEmittedAtMs: Long = 0L
    )

    private val states = mutableMapOf<Handedness, HandState>()

    fun consume(raw: GestureResult?): StableOutput {
        val cfg = configProvider()
        if (raw == null) return StableOutput(null, false, false)

        val state = states.getOrPut(raw.handedness) { HandState() }
        val now = raw.timestampMs
        val gesture = if (raw.confidence >= cfg.confidenceThreshold) raw.gesture else GestureType.UNKNOWN

        if (gesture != state.candidate) {
            state.candidate = gesture
            state.candidateSinceMs = now
        }

        val heldLongEnough = gesture.isKnown && (now - state.candidateSinceMs >= cfg.holdDurationMs)
        if (!heldLongEnough) {
            return StableOutput(raw.copy(held = false), isTransition = false, isNewCommitted = false)
        }

        val isTransition = state.committed.isKnown && gesture != state.committed
        val isNewCommitted = gesture != state.committed && (now - state.committedAtMs >= cfg.minTransitionIntervalMs)

        val inDedupeWindow = gesture == state.committed && (now - state.lastEmittedAtMs < cfg.dedupeWindowMs)
        if (inDedupeWindow) {
            return StableOutput(raw.copy(held = true), isTransition = false, isNewCommitted = false)
        }

        if (isNewCommitted) {
            state.committed = gesture
            state.committedAtMs = now
            state.lastEmittedAtMs = now
        }

        return StableOutput(
            result = raw.copy(gesture = gesture, held = true),
            isTransition = isTransition && isNewCommitted,
            isNewCommitted = isNewCommitted
        )
    }

    fun reset(handedness: Handedness? = null) {
        if (handedness == null) states.clear() else states.remove(handedness)
    }
}
