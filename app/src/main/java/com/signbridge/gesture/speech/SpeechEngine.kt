package com.signbridge.gesture.speech

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.util.Log
import com.signbridge.gesture.config.GestureConfig
import java.util.Locale

/**
 * Text-to-speech wrapper tuned for a deep, male-sounding voice:
 *  - picks the best male-sounding installed voice automatically (or the one chosen in settings),
 *  - lowers the pitch (default 0.55) and slows the rate slightly.
 */
class SpeechEngine(
    context: Context,
    private val onMessage: (String) -> Unit
) {
    data class VoiceOption(val name: String, val label: String)

    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private var config = GestureConfig()
    private var pending: Pair<String, Boolean>? = null
    private var utteranceCounter = 0
    private var voiceApplied = false

    private val human = HumanVoice(
        context.applicationContext,
        onFallback = { text, flush -> speakSystem(text, flush) },
        onMessage = onMessage
    )

    init {
        tts = TextToSpeech(context.applicationContext) { status -> onInit(status) }
    }

    private fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            Log.e(TAG, "TextToSpeech init failed: $status")
            onMessage("Text-to-speech is not available on this device")
            return
        }
        ready = true
        applyVoiceAndParams()
        pending?.let { (text, flush) -> speak(text, flush) }
        pending = null
    }

    fun applySettings(cfg: GestureConfig) {
        val voiceChanged = cfg.ttsVoiceName != config.ttsVoiceName
        config = cfg
        if (ready) applyVoiceAndParams(applyVoice = voiceChanged || !voiceApplied)
        if (!cfg.speechEnabled) stop()
    }

    private fun applyVoiceAndParams(applyVoice: Boolean = true) {
        val t = tts ?: return
        try {
            t.setPitch(config.ttsPitch)
            t.setSpeechRate(config.ttsRate)
            if (applyVoice) {
                val all = installedVoices()
                val wanted = config.ttsVoiceName?.let { n -> all.firstOrNull { it.name == n } }
                    ?: pickDeepMaleVoice(all)
                if (wanted != null) {
                    t.setVoice(wanted)
                } else {
                    t.setLanguage(Locale.US)
                }
                voiceApplied = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Applying voice settings failed", e)
        }
    }

    fun speak(text: String, flush: Boolean = true) {
        if (!config.speechEnabled || text.isBlank()) return
        if (config.humanVoiceEnabled && config.humanVoiceApiKey.isNotBlank()) {
            val voiceId = config.humanVoiceId.ifBlank { HumanVoice.DEFAULT_VOICE_ID }
            val speed = (config.ttsRate / 0.9f).coerceIn(0.7f, 1.3f)
            human.speak(text, flush, config.humanVoiceApiKey.trim(), voiceId, config.ttsVolume, speed)
            return
        }
        speakSystem(text, flush)
    }

    /** Humanlike voices of the ElevenLabs account (free plan: premade voices). */
    fun fetchHumanVoices(apiKey: String, callback: (List<HumanVoice.VoiceInfo>?, String?) -> Unit) {
        human.fetchVoices(apiKey.trim(), callback)
    }

    private fun speakSystem(text: String, flush: Boolean) {
        if (!config.speechEnabled || text.isBlank()) return
        val t = tts
        if (!ready || t == null) {
            pending = text to flush
            return
        }
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, config.ttsVolume) }
        val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        utteranceCounter++
        t.speak(text, mode, params, "sb-$utteranceCounter")
    }

    fun stop() {
        human.stop()
        try { tts?.stop() } catch (e: Exception) { Log.w(TAG, "stop failed", e) }
    }

    fun shutdown() {
        human.shutdown()
        ready = false
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (e: Exception) {
            Log.w(TAG, "shutdown failed", e)
        }
        tts = null
    }

    /** Voices for the settings picker: English first, male-sounding first. */
    fun voices(): List<VoiceOption> {
        val all = installedVoices()
        return all.sortedWith(
            compareByDescending<Voice> { it.locale.language == "en" }
                .thenByDescending { maleScore(it) }
                .thenBy { it.name }
        ).map { v ->
            val tags = buildList {
                if (maleScore(v) >= 8) add("male")
                if (v.isNetworkConnectionRequired) add("online")
            }
            val suffix = if (tags.isEmpty()) "" else " · " + tags.joinToString(", ")
            VoiceOption(v.name, "${v.name} (${v.locale.displayName})$suffix")
        }
    }

    private fun installedVoices(): List<Voice> {
        val t = tts ?: return emptyList()
        val set: Set<Voice> = try { t.voices ?: emptySet() } catch (e: Exception) { emptySet() }
        return set.filter { v ->
            val features = v.features
            features == null || !features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
        }
    }

    private fun pickDeepMaleVoice(all: List<Voice>): Voice? {
        val english = all.filter { it.locale.language == "en" }
        val best = english.maxByOrNull { maleScore(it) + localeBonus(it) } ?: return null
        return if (maleScore(best) > 0) best else null
    }

    private fun localeBonus(v: Voice): Int =
        (if (v.locale.country == "US") 2 else 0) + (if (!v.isNetworkConnectionRequired) 1 else 0)

    /** Heuristic: voice names expose gender only indirectly. */
    private fun maleScore(v: Voice): Int {
        val n = v.name.lowercase(Locale.ROOT)
        var score = 0
        if (n.contains("male") && !n.contains("female")) score += 10
        if (KNOWN_MALE_CODES.any { n.contains("-$it-") || n.endsWith("-$it") || n.contains("#$it") }) score += 8
        return score
    }

    private companion object {
        const val TAG = "SpeechEngine"

        /** Google TTS voice codes that are male (en-US, en-GB, en-AU, en-IN). */
        val KNOWN_MALE_CODES = listOf("iol", "iom", "tpd", "gbb", "gbd", "rjs", "aub", "aud", "enb", "end")
    }
}
