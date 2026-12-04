package com.signbridge.gesture.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.signbridge.gesture.R
import com.signbridge.gesture.config.GestureConfig
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Builds the settings list programmatically so every option is one line of code.
 * Colors/typography follow the app's glass theme (text_primary / text_secondary).
 */
class SettingsPanelBuilder(
    private val context: Context,
    private val container: LinearLayout,
    private val vm: GestureViewModel,
    private val host: Host
) {
    interface Host {
        fun pickVoice()
        fun openLibrary()
        fun setApiKey()
        fun pickHumanVoice()
    }

    private val density = context.resources.displayMetrics.density
    private val primary = ContextCompat.getColor(context, R.color.text_primary)
    private val secondary = ContextCompat.getColor(context, R.color.text_secondary)

    private fun dp(v: Int): Int = (v * density).roundToInt()

    /** (Re)build all rows from the current configuration. */
    fun build(c: GestureConfig) {
        container.removeAllViews()

        section("Hands & detection")
        slider("Hands to track", 1f, 2f, 1f, c.maxHands.toFloat(), { it.toInt().toString() }) { v ->
            vm.updateConfig { it.copy(maxHands = v.toInt()) }
        }
        slider("Detection confidence", 0.1f, 0.95f, 0.05f, c.minHandDetectionConfidence, pct) { v ->
            vm.updateConfig { it.copy(minHandDetectionConfidence = v) }
        }
        slider("Presence confidence", 0.1f, 0.95f, 0.05f, c.minHandPresenceConfidence, pct) { v ->
            vm.updateConfig { it.copy(minHandPresenceConfidence = v) }
        }
        slider("Tracking confidence", 0.1f, 0.95f, 0.05f, c.minTrackingConfidence, pct) { v ->
            vm.updateConfig { it.copy(minTrackingConfidence = v) }
        }
        slider("Camera resolution", 0f, 2f, 1f, c.analysisResolution.toFloat(),
            { GestureConfig.RESOLUTION_LABELS[it.toInt().coerceIn(0, 2)] }) { v ->
            vm.updateConfig { it.copy(analysisResolution = v.toInt()) }
        }
        switchRow("Use front camera", null, c.useFrontCamera) { on -> vm.updateConfig { it.copy(useFrontCamera = on) } }
        switchRow("GPU acceleration", "May be faster, falls back to CPU if unsupported", c.useGpuDelegate) { on ->
            vm.updateConfig { it.copy(useGpuDelegate = on) }
        }

        section("Gesture recognition")
        slider("Gesture confidence", 0.35f, 0.95f, 0.01f, c.confidenceThreshold, pct) { v ->
            vm.updateConfig { it.copy(confidenceThreshold = v) }
        }
        slider("Hold time to confirm", 0f, 1500f, 10f, c.holdDurationMs.toFloat(), ms) { v ->
            vm.updateConfig { it.copy(holdDurationMs = v.toLong()) }
        }
        slider("Min. time between gestures", 0f, 1000f, 10f, c.minTransitionIntervalMs.toFloat(), ms) { v ->
            vm.updateConfig { it.copy(minTransitionIntervalMs = v.toLong()) }
        }
        slider("Duplicate window", 0f, 2000f, 50f, c.dedupeWindowMs.toFloat(), ms) { v ->
            vm.updateConfig { it.copy(dedupeWindowMs = v.toLong()) }
        }
        slider("Trained gesture strictness", 0.10f, 0.60f, 0.01f, c.customMatchThreshold,
            { String.format(Locale.US, "%.2f  (lower = stricter)", it) }) { v ->
            vm.updateConfig { it.copy(customMatchThreshold = v) }
        }

        section("Sequences")
        slider("Pause that ends a sequence", 500f, 8000f, 100f, c.sequenceTimeoutMs.toFloat(), ms) { v ->
            vm.updateConfig { it.copy(sequenceTimeoutMs = v.toLong()) }
        }
        slider("Max sequence length", 2f, 16f, 1f, c.maxSequenceLength.toFloat(), { it.toInt().toString() }) { v ->
            vm.updateConfig { it.copy(maxSequenceLength = v.toInt()) }
        }
        slider("Read-aloud memory", 4f, 60f, 1f, c.transcriptMaxLength.toFloat(), { "${it.toInt()} gestures" }) { v ->
            vm.updateConfig { it.copy(transcriptMaxLength = v.toInt()) }
        }

        section("Palm hold = read aloud")
        switchRow("Read the sequence when I hold a palm", null, c.palmReadEnabled) { on ->
            vm.updateConfig { it.copy(palmReadEnabled = on) }
        }
        slider("Palm hold time", 1f, 10f, 0.5f, c.palmHoldMs / 1000f, { String.format(Locale.US, "%.1f s", it) }) { v ->
            vm.updateConfig { it.copy(palmHoldMs = (v * 1000f).roundToInt().toLong()) }
        }
        switchRow("Clear sequence after reading", null, c.clearAfterRead) { on ->
            vm.updateConfig { it.copy(clearAfterRead = on) }
        }

        section("Humanlike voice (free, optional)")
        note("Uses ElevenLabs' free plan: 10,000 credits a month, non-commercial. Needs internet and a free API key. " +
            "Every phrase is cached on the phone, so repeated gestures cost nothing and also play offline. " +
            "If anything fails, the system voice is used.")
        switchRow("Use humanlike voice", null, c.humanVoiceEnabled) { on ->
            vm.updateConfig { it.copy(humanVoiceEnabled = on) }
        }
        button("API key…  (${if (c.humanVoiceApiKey.isBlank()) "not set" else "set"})") { host.setApiKey() }
        button("Choose humanlike voice…  (now: ${c.humanVoiceName.ifBlank { "Adam, deep male (default)" }})") { host.pickHumanVoice() }
        button("Test voice") { vm.testVoice() }

        section("System voice (offline fallback)")
        switchRow("Speak aloud", null, c.speechEnabled) { on -> vm.updateConfig { it.copy(speechEnabled = on) } }
        switchRow("Say each gesture as it is detected", null, c.speakGestures) { on ->
            vm.updateConfig { it.copy(speakGestures = on) }
        }
        switchRow("Say matched sequences", null, c.speakSequences) { on ->
            vm.updateConfig { it.copy(speakSequences = on) }
        }
        switchRow("Announce left / right hand", null, c.announceHandSide) { on ->
            vm.updateConfig { it.copy(announceHandSide = on) }
        }
        slider("Pitch (low = deeper)", 0.3f, 1.5f, 0.05f, c.ttsPitch, { String.format(Locale.US, "%.2f", it) }) { v ->
            vm.updateConfig { it.copy(ttsPitch = v) }
        }
        slider("Speed", 0.5f, 1.5f, 0.05f, c.ttsRate, { String.format(Locale.US, "%.2f×", it) }) { v ->
            vm.updateConfig { it.copy(ttsRate = v) }
        }
        slider("Volume", 0f, 1f, 0.05f, c.ttsVolume, pct) { v -> vm.updateConfig { it.copy(ttsVolume = v) } }
        button("Choose voice…  (now: ${c.ttsVoiceName ?: "auto deep male"})") { host.pickVoice() }
        button("Reset to automatic deep male voice") { vm.updateConfig { it.copy(ttsVoiceName = null, ttsPitch = 0.55f, ttsRate = 0.9f) }; rebuildSoon() }
        button("Test voice") { vm.testVoice() }

        section("Display")
        slider("Landmark smoothing", 0f, 1f, 0.05f, c.landmarkSmoothing, pct) { v ->
            vm.updateConfig { it.copy(landmarkSmoothing = v) }
        }
        switchRow("Show hand landmarks", null, c.showLandmarks) { on -> vm.updateConfig { it.copy(showLandmarks = on) } }
        switchRow("Show debug (FPS / latency)", null, c.showDebug) { on -> vm.updateConfig { it.copy(showDebug = on) } }
        switchRow("Keep screen on", null, c.keepScreenOn) { on -> vm.updateConfig { it.copy(keepScreenOn = on) } }

        section("Gestures & sequences")
        button("Manage / add gestures and sequences…") { host.openLibrary() }

        section("Reset")
        button("Reset all settings to defaults") { vm.resetSettings(); rebuildSoon() }
    }

    private fun rebuildSoon() {
        container.post { build(vm.uiState.value.config) }
    }

    // ------------------------------------------------------------------ row helpers

    private val pct: (Float) -> String = { String.format(Locale.US, "%d%%", (it * 100f).roundToInt()) }
    private val ms: (Float) -> String = { "${it.roundToInt()} ms" }

    private fun note(text: String) {
        val tv = TextView(context).apply {
            this.text = text
            setTextColor(secondary)
            textSize = 12f
            setPadding(0, dp(2), 0, dp(6))
        }
        container.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun section(title: String) {
        val tv = TextView(context).apply {
            text = title.uppercase(Locale.getDefault())
            setTextColor(secondary)
            textSize = 12f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(22), 0, dp(4))
        }
        container.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun switchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(context).apply {
            text = title
            setTextColor(primary)
            textSize = 15f
        })
        if (subtitle != null) {
            texts.addView(TextView(context).apply {
                text = subtitle
                setTextColor(secondary)
                textSize = 12f
            })
        }
        val sw = MaterialSwitch(context).apply { isChecked = checked }
        sw.setOnCheckedChangeListener { _, on -> onChange(on) }
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        container.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun slider(
        title: String,
        min: Float,
        max: Float,
        step: Float,
        value: Float,
        format: (Float) -> String,
        onChange: (Float) -> Unit
    ) {
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        val label = TextView(context).apply {
            text = title
            setTextColor(primary)
            textSize = 14f
        }
        val valueText = TextView(context).apply {
            setTextColor(secondary)
            textSize = 13f
            gravity = Gravity.END
        }
        head.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(valueText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val steps = ((max - min) / step).roundToInt().coerceAtLeast(1)
        val bar = SeekBar(context).apply {
            this.max = steps
            progress = ((value.coerceIn(min, max) - min) / step).roundToInt()
            progressTintList = ColorStateList.valueOf(primary)
            thumbTintList = ColorStateList.valueOf(primary)
        }
        valueText.text = format(min + bar.progress * step)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val v = (min + progress * step).coerceIn(min, max)
                valueText.text = format(v)
                if (fromUser) onChange(v)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        container.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        container.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun button(text: String, onClick: () -> Unit) {
        val tv = TextView(context).apply {
            this.text = text
            setTextColor(primary)
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = ContextCompat.getDrawable(context, R.drawable.bg_chip)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(10)
        container.addView(tv, lp)
    }

    @Suppress("unused")
    private fun spacer(h: Int): View = View(context).also {
        container.addView(it, LinearLayout.LayoutParams(1, dp(h)))
    }
}
