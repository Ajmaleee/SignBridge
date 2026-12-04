package com.signbridge.gesture.config

/** Every user-adjustable setting. Persisted by SettingsRepository. */
data class GestureConfig(
    // ---- Recognition ----
    val confidenceThreshold: Float = 0.65f,
    val holdDurationMs: Long = 250L,
    val sequenceTimeoutMs: Long = 2500L,
    val maxSequenceLength: Int = 8,
    val dedupeWindowMs: Long = 700L,
    val minTransitionIntervalMs: Long = 120L,
    /** Max RMS landmark distance for a trained gesture to match (lower = stricter). */
    val customMatchThreshold: Float = 0.30f,

    // ---- Detection / camera ----
    val maxHands: Int = 2,
    val minHandDetectionConfidence: Float = 0.6f,
    val minHandPresenceConfidence: Float = 0.6f,
    val minTrackingConfidence: Float = 0.5f,
    val useGpuDelegate: Boolean = false,
    val analysisResolution: Int = 1,
    val useFrontCamera: Boolean = true,

    // ---- Palm hold = read the sequence aloud ----
    val palmReadEnabled: Boolean = true,
    val palmHoldMs: Long = 4000L,
    val clearAfterRead: Boolean = true,
    val transcriptMaxLength: Int = 24,

    // ---- Speech ----
    val speechEnabled: Boolean = true,
    val speakGestures: Boolean = true,
    val speakSequences: Boolean = true,
    val announceHandSide: Boolean = false,
    /** Low pitch = deep voice. */
    val ttsPitch: Float = 0.55f,
    val ttsRate: Float = 0.9f,
    val ttsVolume: Float = 1.0f,
    /** null = automatically pick the deepest male-sounding voice available. */
    val ttsVoiceName: String? = null,

    // ---- Humanlike voice (ElevenLabs free plan, optional, needs internet + free API key) ----
    val humanVoiceEnabled: Boolean = false,
    val humanVoiceApiKey: String = "",
    val humanVoiceId: String = "",
    val humanVoiceName: String = "",

    // ---- Display ----
    val showLandmarks: Boolean = true,
    /** 0 = raw landmarks, 1 = heavy smoothing of the drawn skeleton. */
    val landmarkSmoothing: Float = 0.5f,
    val showDebug: Boolean = false,
    val keepScreenOn: Boolean = true
) {
    val analysisWidth: Int
        get() = when (analysisResolution) { 0 -> 320; 2 -> 960; else -> 640 }
    val analysisHeight: Int
        get() = when (analysisResolution) { 0 -> 240; 2 -> 720; else -> 480 }

    /** Settings that require rebuilding the MediaPipe landmarker. */
    val engineKey: List<Any>
        get() = listOf(maxHands, minHandDetectionConfidence, minHandPresenceConfidence, minTrackingConfidence, useGpuDelegate)

    /** Settings that require rebinding the camera. */
    val cameraKey: List<Any>
        get() = listOf(useFrontCamera, analysisResolution)

    companion object {
        val RESOLUTION_LABELS = listOf("320×240 (fastest)", "640×480 (balanced)", "960×720 (most accurate)")
    }
}
