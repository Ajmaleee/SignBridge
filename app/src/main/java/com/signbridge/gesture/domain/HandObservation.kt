package com.signbridge.gesture.domain

data class LandmarkPoint(
    val x: Float,
    val y: Float,
    val z: Float
)

data class HandObservation(
    val handedness: Handedness,
    val landmarks: List<LandmarkPoint>,
    val confidence: Float,
    val timestampMs: Long
)

enum class Handedness(val label: String) {
    LEFT("Left"),
    RIGHT("Right"),
    UNKNOWN("Hand");

    companion object {
        fun fromLabel(label: String?): Handedness = when (label?.lowercase()) {
            "left" -> LEFT
            "right" -> RIGHT
            else -> UNKNOWN
        }
    }
}
