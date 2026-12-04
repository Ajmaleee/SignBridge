package com.signbridge.gesture.domain

data class SequenceMatch(
    val id: String,
    val name: String,
    /** Text read aloud for the match (falls back to the name). */
    val phrase: String,
    val steps: List<String>,
    val matchedAtMs: Long
)
