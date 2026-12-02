package com.signbridge.gesture.config

import com.signbridge.gesture.domain.GestureType

data class SequenceDefinition(
    val id: String,
    val name: String,
    val gestures: List<GestureType>
)

object SequencePresets {
    val defaults: List<SequenceDefinition> = listOf(
        SequenceDefinition("peace_fist", "Peace to Fist", listOf(GestureType.PEACE, GestureType.FIST)),
        SequenceDefinition("palm_point", "Palm to Point", listOf(GestureType.OPEN_PALM, GestureType.POINTING)),
        SequenceDefinition("thumbs_up_down", "Thumbs Up to Down", listOf(GestureType.THUMBS_UP, GestureType.THUMBS_DOWN))
    )
}
