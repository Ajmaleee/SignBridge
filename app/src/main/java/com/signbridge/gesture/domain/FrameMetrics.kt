package com.signbridge.gesture.domain

data class FrameMetrics(
    val inferenceMs: Long = 0L,
    val inferenceFps: Float = 0f,
    val analysisFps: Float = 0f
)
