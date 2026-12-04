package com.signbridge.gesture.domain

enum class GestureType(val displayName: String) {
    OPEN_PALM("Open Palm"),
    FIST("Fist"),
    POINTING("Pointing"),
    PEACE("Peace"),
    THUMBS_UP("Thumbs Up"),
    THUMBS_DOWN("Thumbs Down"),
    ROCK("Rock"),
    PINCH("Pinch"),
    THREE("Three"),

    /** A gesture the user trained on the spot. Identity lives in GestureResult.customId. */
    CUSTOM("Custom"),
    UNKNOWN("Unknown");

    val isKnown: Boolean get() = this != UNKNOWN

    companion object {
        /** Gestures that can be used as steps in a sequence (custom ones are added dynamically). */
        val builtIns: List<GestureType> = values().filter { it != UNKNOWN && it != CUSTOM }
    }
}
