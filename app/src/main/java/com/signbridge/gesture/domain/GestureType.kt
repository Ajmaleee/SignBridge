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
    UNKNOWN("Unknown");

    val isKnown: Boolean get() = this != UNKNOWN
}
