package com.signbridge.gesture.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.signbridge.gesture.config.GestureConfig
import com.signbridge.gesture.config.SequenceDefinition
import com.signbridge.gesture.config.SequencePresets
import com.signbridge.gesture.domain.FrameMetrics
import com.signbridge.gesture.domain.GestureResult
import com.signbridge.gesture.domain.GestureType
import com.signbridge.gesture.domain.SequenceMatch
import com.signbridge.gesture.recognition.GestureRecognitionCoordinator
import com.signbridge.gesture.recognition.GestureSequenceEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class UiState(
    val tracking: Boolean = false,
    val currentGesture: GestureResult? = null,
    val recentGestures: List<GestureResult> = emptyList(),
    val lastSequenceMatch: SequenceMatch? = null,
    val metrics: FrameMetrics = FrameMetrics(),
    val analysisFps: Float = 0f,
    val config: GestureConfig = GestureConfig(),
    val sequenceDefinitions: List<SequenceDefinition> = SequencePresets.defaults,
    val debugVisible: Boolean = false,
    val settingsVisible: Boolean = false,
    val errorMessage: String? = null,
    val useFrontCamera: Boolean = true
)

class GestureViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val coordinator = GestureRecognitionCoordinator { _uiState.value.config }
    private val sequenceEngine = GestureSequenceEngine { _uiState.value.config }.apply {
        setDefinitions(SequencePresets.defaults)
    }

    fun onRecognitionResults(results: List<GestureResult>, metrics: FrameMetrics) {
        val stabilized = coordinator.consume(results)
        val committed = stabilized.filter { candidate ->
            candidate.isNewCommitted && candidate.result?.gesture?.isKnown == true
        }
        val primary = stabilized
            .mapNotNull { stable -> stable.result }
            .filter { result -> result.gesture.isKnown }
            .maxByOrNull { result -> result.confidence }

        var matched: SequenceMatch? = null
        for (s in committed) {
            val r = s.result ?: continue
            matched = sequenceEngine.append(r) ?: matched
        }

        _uiState.update { state ->
            val recent = if (committed.isNotEmpty()) sequenceEngine.snapshot().takeLast(6) else state.recentGestures
            state.copy(
                tracking = primary?.gesture?.isKnown == true,
                currentGesture = primary ?: if (results.isEmpty()) null else state.currentGesture,
                recentGestures = recent,
                lastSequenceMatch = matched ?: state.lastSequenceMatch,
                metrics = metrics,
                errorMessage = null
            )
        }
    }

    fun onAnalysisFps(fps: Float) {
        _uiState.update { it.copy(analysisFps = fps) }
    }

    fun onError(message: String) {
        _uiState.update { it.copy(errorMessage = message, tracking = false) }
    }

    fun clearError() { _uiState.update { it.copy(errorMessage = null) } }

    fun clearSequence() {
        sequenceEngine.reset()
        coordinator.reset()
        _uiState.update { it.copy(recentGestures = emptyList(), lastSequenceMatch = null, currentGesture = null, tracking = false) }
    }

    fun toggleDebug() { _uiState.update { it.copy(debugVisible = !it.debugVisible) } }
    fun toggleSettings() { _uiState.update { it.copy(settingsVisible = !it.settingsVisible) } }
    fun closeSettings() { _uiState.update { it.copy(settingsVisible = false) } }

    fun setConfidenceThreshold(value: Float) = updateConfig { it.copy(confidenceThreshold = value.coerceIn(0.35f, 0.95f)) }
    fun setHoldDuration(ms: Long) = updateConfig { it.copy(holdDurationMs = ms.coerceIn(0L, 1500L)) }
    fun setSequenceTimeout(ms: Long) = updateConfig { it.copy(sequenceTimeoutMs = ms.coerceIn(500L, 5000L)) }

    fun toggleCamera() {
        _uiState.update { it.copy(useFrontCamera = !it.useFrontCamera) }
        clearSequence()
    }

    fun setSequenceDefinitions(defs: List<SequenceDefinition>) {
        sequenceEngine.setDefinitions(defs)
        _uiState.update { it.copy(sequenceDefinitions = defs) }
    }

    private fun updateConfig(transform: (GestureConfig) -> GestureConfig) {
        _uiState.update { it.copy(config = transform(it.config)) }
    }

    override fun onCleared() {
        super.onCleared()
        // engine closed by activity
    }
}
