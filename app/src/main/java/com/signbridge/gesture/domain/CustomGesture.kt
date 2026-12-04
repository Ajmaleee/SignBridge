package com.signbridge.gesture.domain

import com.signbridge.gesture.config.SequenceDefinition
import com.signbridge.gesture.config.SequencePresets

/** A gesture trained by the user: a set of normalized landmark feature vectors. */
class CustomGesture(
    val id: String,
    val name: String,
    val phrase: String,
    val twoHand: Boolean,
    val samples: List<FloatArray>
) {
    fun copy(name: String = this.name, phrase: String = this.phrase): CustomGesture =
        CustomGesture(id, name, phrase, twoHand, samples)
}

/** Everything the user created or kept: custom gestures + sequences. */
data class Library(
    val gestures: List<CustomGesture> = emptyList(),
    val sequences: List<SequenceDefinition> = SequencePresets.defaults
)
