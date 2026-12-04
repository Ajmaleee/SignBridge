package com.signbridge.gesture.domain

data class GestureResult(
    val gesture: GestureType,
    val confidence: Float,
    val handedness: Handedness,
    val timestampMs: Long,
    val held: Boolean = false,
    val customId: String? = null,
    val customName: String? = null,
    val customPhrase: String? = null
) {
    val isRecognized: Boolean get() = gesture.isKnown && confidence > 0f

    /** Stable identity used for sequence matching ("PEACE", "custom:<id>"). */
    val key: String
        get() = if (gesture == GestureType.CUSTOM && customId != null) "custom:$customId" else gesture.name

    /** Human readable name for the UI. */
    val label: String
        get() = if (gesture == GestureType.CUSTOM && customName != null) customName else gesture.displayName

    /** Text read aloud for this gesture. */
    val spoken: String
        get() = if (gesture == GestureType.CUSTOM && !customPhrase.isNullOrBlank()) customPhrase else label

    fun asUnknown(): GestureResult =
        copy(gesture = GestureType.UNKNOWN, customId = null, customName = null, customPhrase = null)
}
