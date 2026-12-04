package com.signbridge.gesture.config

import com.signbridge.gesture.domain.GestureType

/**
 * @param gestures ordered gesture keys: built-ins use the enum name ("PEACE"), custom gestures "custom:<id>".
 * @param phrase text read aloud on a match; the name is used when blank.
 */
data class SequenceDefinition(
    val id: String,
    val name: String,
    val gestures: List<String>,
    val phrase: String = ""
) {
    val spoken: String get() = phrase.ifBlank { name }
}

object SequencePresets {
    val defaults: List<SequenceDefinition> = listOf(
        SequenceDefinition("peace_fist", "Peace to Fist", listOf(GestureType.PEACE.name, GestureType.FIST.name)),
        SequenceDefinition("palm_point", "Palm to Point", listOf(GestureType.OPEN_PALM.name, GestureType.POINTING.name)),
        SequenceDefinition("thumbs_up_down", "Thumbs Up to Down", listOf(GestureType.THUMBS_UP.name, GestureType.THUMBS_DOWN.name))
    )
}
