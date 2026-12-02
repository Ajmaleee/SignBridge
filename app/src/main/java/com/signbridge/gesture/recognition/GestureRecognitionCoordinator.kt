package com.signbridge.gesture.recognition

import com.signbridge.gesture.config.GestureConfig
import com.signbridge.gesture.domain.GestureResult
import com.signbridge.gesture.domain.GestureType
import com.signbridge.gesture.domain.Handedness

/**
 * Coordinates per-hand stabilization and exposes clean committed gesture events.
 * Recognition is independent of UI; this class can be reused by tests or other surfaces.
 */
class GestureRecognitionCoordinator(
    private val configProvider: () -> GestureConfig
) {
    private val stabilizers = mutableMapOf<Handedness, GestureStabilizer>()

    fun consume(results: List<GestureResult>): List<GestureStabilizer.StableResult> {
        val byHand = results.groupBy { it.handedness }
        val outputs = mutableListOf<GestureStabilizer.StableResult>()
        for ((hand, handResults) in byHand) {
            val stabilizer = stabilizers.getOrPut(hand) { GestureStabilizer(configProvider) }
            val best = handResults.maxByOrNull { it.confidence }
            outputs.add(stabilizer.consume(best))
        }
        // decay missing hands? keep simple: no update means stabilizer holds prior state until new frame arrives
        return outputs
    }

    fun reset() {
        stabilizers.clear()
    }
}
