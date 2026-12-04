package com.signbridge.gesture.data

import android.content.Context
import android.content.SharedPreferences
import com.signbridge.gesture.config.GestureConfig

/** Persists [GestureConfig] in SharedPreferences. */
class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("gesture_settings", Context.MODE_PRIVATE)

    fun load(): GestureConfig {
        val d = GestureConfig()
        return GestureConfig(
            confidenceThreshold = prefs.getFloat("confidenceThreshold", d.confidenceThreshold),
            holdDurationMs = prefs.getLong("holdDurationMs", d.holdDurationMs),
            sequenceTimeoutMs = prefs.getLong("sequenceTimeoutMs", d.sequenceTimeoutMs),
            maxSequenceLength = prefs.getInt("maxSequenceLength", d.maxSequenceLength),
            dedupeWindowMs = prefs.getLong("dedupeWindowMs", d.dedupeWindowMs),
            minTransitionIntervalMs = prefs.getLong("minTransitionIntervalMs", d.minTransitionIntervalMs),
            customMatchThreshold = prefs.getFloat("customMatchThreshold", d.customMatchThreshold),
            maxHands = prefs.getInt("maxHands", d.maxHands),
            minHandDetectionConfidence = prefs.getFloat("minHandDetectionConfidence", d.minHandDetectionConfidence),
            minHandPresenceConfidence = prefs.getFloat("minHandPresenceConfidence", d.minHandPresenceConfidence),
            minTrackingConfidence = prefs.getFloat("minTrackingConfidence", d.minTrackingConfidence),
            useGpuDelegate = prefs.getBoolean("useGpuDelegate", d.useGpuDelegate),
            analysisResolution = prefs.getInt("analysisResolution", d.analysisResolution),
            useFrontCamera = prefs.getBoolean("useFrontCamera", d.useFrontCamera),
            palmReadEnabled = prefs.getBoolean("palmReadEnabled", d.palmReadEnabled),
            palmHoldMs = prefs.getLong("palmHoldMs", d.palmHoldMs),
            clearAfterRead = prefs.getBoolean("clearAfterRead", d.clearAfterRead),
            transcriptMaxLength = prefs.getInt("transcriptMaxLength", d.transcriptMaxLength),
            speechEnabled = prefs.getBoolean("speechEnabled", d.speechEnabled),
            speakGestures = prefs.getBoolean("speakGestures", d.speakGestures),
            speakSequences = prefs.getBoolean("speakSequences", d.speakSequences),
            announceHandSide = prefs.getBoolean("announceHandSide", d.announceHandSide),
            ttsPitch = prefs.getFloat("ttsPitch", d.ttsPitch),
            ttsRate = prefs.getFloat("ttsRate", d.ttsRate),
            ttsVolume = prefs.getFloat("ttsVolume", d.ttsVolume),
            ttsVoiceName = prefs.getString("ttsVoiceName", d.ttsVoiceName),
            humanVoiceEnabled = prefs.getBoolean("humanVoiceEnabled", d.humanVoiceEnabled),
            humanVoiceApiKey = prefs.getString("humanVoiceApiKey", d.humanVoiceApiKey) ?: "",
            humanVoiceId = prefs.getString("humanVoiceId", d.humanVoiceId) ?: "",
            humanVoiceName = prefs.getString("humanVoiceName", d.humanVoiceName) ?: "",
            landmarkSmoothing = prefs.getFloat("landmarkSmoothing", d.landmarkSmoothing),
            showLandmarks = prefs.getBoolean("showLandmarks", d.showLandmarks),
            showDebug = prefs.getBoolean("showDebug", d.showDebug),
            keepScreenOn = prefs.getBoolean("keepScreenOn", d.keepScreenOn)
        )
    }

    fun save(c: GestureConfig) {
        prefs.edit()
            .putFloat("confidenceThreshold", c.confidenceThreshold)
            .putLong("holdDurationMs", c.holdDurationMs)
            .putLong("sequenceTimeoutMs", c.sequenceTimeoutMs)
            .putInt("maxSequenceLength", c.maxSequenceLength)
            .putLong("dedupeWindowMs", c.dedupeWindowMs)
            .putLong("minTransitionIntervalMs", c.minTransitionIntervalMs)
            .putFloat("customMatchThreshold", c.customMatchThreshold)
            .putInt("maxHands", c.maxHands)
            .putFloat("minHandDetectionConfidence", c.minHandDetectionConfidence)
            .putFloat("minHandPresenceConfidence", c.minHandPresenceConfidence)
            .putFloat("minTrackingConfidence", c.minTrackingConfidence)
            .putBoolean("useGpuDelegate", c.useGpuDelegate)
            .putInt("analysisResolution", c.analysisResolution)
            .putBoolean("useFrontCamera", c.useFrontCamera)
            .putBoolean("palmReadEnabled", c.palmReadEnabled)
            .putLong("palmHoldMs", c.palmHoldMs)
            .putBoolean("clearAfterRead", c.clearAfterRead)
            .putInt("transcriptMaxLength", c.transcriptMaxLength)
            .putBoolean("speechEnabled", c.speechEnabled)
            .putBoolean("speakGestures", c.speakGestures)
            .putBoolean("speakSequences", c.speakSequences)
            .putBoolean("announceHandSide", c.announceHandSide)
            .putFloat("ttsPitch", c.ttsPitch)
            .putFloat("ttsRate", c.ttsRate)
            .putFloat("ttsVolume", c.ttsVolume)
            .putString("ttsVoiceName", c.ttsVoiceName)
            .putBoolean("humanVoiceEnabled", c.humanVoiceEnabled)
            .putString("humanVoiceApiKey", c.humanVoiceApiKey)
            .putString("humanVoiceId", c.humanVoiceId)
            .putString("humanVoiceName", c.humanVoiceName)
            .putFloat("landmarkSmoothing", c.landmarkSmoothing)
            .putBoolean("showLandmarks", c.showLandmarks)
            .putBoolean("showDebug", c.showDebug)
            .putBoolean("keepScreenOn", c.keepScreenOn)
            .apply()
    }
}
