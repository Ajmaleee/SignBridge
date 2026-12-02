package com.signbridge.gesture.domain

data class GestureResult(
    val gesture: GestureType,
    val confidence: Float,
    val handedness: Handedness,
    val timestampMs: Long,
    val held: Boolean = false
) {
    val isRecognized: Boolean get() = gesture.isKnown && confidence > 0f
}
