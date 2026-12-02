package com.signbridge.gesture.domain

data class SequenceMatch(
    val id: String,
    val name: String,
    val gestures: List<GestureType>,
    val matchedAtMs: Long
)
