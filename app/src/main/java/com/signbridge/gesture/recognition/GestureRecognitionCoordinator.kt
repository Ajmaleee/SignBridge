package com.signbridge.gesture.recognition

import com.signbridge.gesture.config.GestureConfig
import com.signbridge.gesture.domain.GestureResult
import com.signbridge.gesture.domain.Handedness

/**
 * Keeps one stabilizer per hand (left, right, both) and exposes clean committed gesture events.
 * Recognition is independent of UI; this class can be reused by tests or other surfaces.
 */
class GestureRecognitionCoordinator(
    private val configProvider: () -> GestureConfig
) {
    private class Slot(val stabilizer: GestureStabilizer, var lastSeenMs: Long)

    private val slots = mutableMapOf<Handedness, Slot>()

    /** Call once per frame, also when no hand is visible, so absent hands can be re-armed. */
    fun consume(results: List<GestureResult>, nowMs: Long): List<GestureStabilizer.StableOutput> {
        val byHand = results.groupBy { it.handedness }
        val outputs = mutableListOf<GestureStabilizer.StableOutput>()
        for ((hand, handResults) in byHand) {
            val slot = slots.getOrPut(hand) { Slot(GestureStabilizer(configProvider), nowMs) }
            slot.lastSeenMs = nowMs
            outputs.add(slot.stabilizer.consume(handResults.maxByOrNull { it.confidence }))
        }
        for ((hand, slot) in slots) {
            if (hand !in byHand && nowMs - slot.lastSeenMs > ABSENT_RESET_MS) slot.stabilizer.reset()
        }
        return outputs
    }

    fun reset() {
        slots.clear()
    }

    private companion object {
        const val ABSENT_RESET_MS = 700L
    }
}
