package com.signbridge.gesture.config

data class GestureConfig(
    val confidenceThreshold: Float = 0.65f,
    val holdDurationMs: Long = 250L,
    val sequenceTimeoutMs: Long = 1800L,
    val maxSequenceLength: Int = 8,
    val dedupeWindowMs: Long = 700L,
    val minTransitionIntervalMs: Long = 120L
)
