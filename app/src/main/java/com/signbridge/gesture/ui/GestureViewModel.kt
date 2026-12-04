package com.signbridge.gesture.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.signbridge.gesture.config.GestureConfig
import com.signbridge.gesture.config.SequenceDefinition
import com.signbridge.gesture.config.SequencePresets
import com.signbridge.gesture.data.LibraryRepository
import com.signbridge.gesture.data.SettingsRepository
import com.signbridge.gesture.domain.CustomGesture
import com.signbridge.gesture.domain.FrameMetrics
import com.signbridge.gesture.domain.GestureResult
import com.signbridge.gesture.domain.GestureType
import com.signbridge.gesture.domain.Handedness
import com.signbridge.gesture.domain.Library
import com.signbridge.gesture.domain.RecognitionFrame
import com.signbridge.gesture.domain.SequenceMatch
import com.signbridge.gesture.recognition.CustomGestureClassifier
import com.signbridge.gesture.recognition.GestureRecognitionCoordinator
import com.signbridge.gesture.recognition.GestureSequenceEngine
import com.signbridge.gesture.recognition.LandmarkFeatures
import com.signbridge.gesture.speech.SpeechEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HandStatus(val handedness: Handedness, val label: String, val confidence: Float)

enum class TrainingMode { NONE, GESTURE, SEQUENCE }

data class TrainingUi(
    val mode: TrainingMode = TrainingMode.NONE,
    val title: String = "",
    val status: String = "",
    /** 0..1 while capturing gesture samples. */
    val progress: Float = 0f,
    /** Steps recorded so far when recording a sequence. */
    val steps: List<String> = emptyList(),
    val canSave: Boolean = false
)

data class UiState(
    val tracking: Boolean = false,
    val currentGesture: GestureResult? = null,
    val hands: List<HandStatus> = emptyList(),
    /** Gestures detected since the last read-aloud (what a 4 s palm will read). */
    val transcript: List<String> = emptyList(),
    val lastSequenceMatch: SequenceMatch? = null,
    val metrics: FrameMetrics = FrameMetrics(),
    val analysisFps: Float = 0f,
    val config: GestureConfig = GestureConfig(),
    val library: Library = Library(),
    /** 0 = inactive, otherwise 0..1 progress of the palm hold. */
    val palmProgress: Float = 0f,
    val settingsVisible: Boolean = false,
    val libraryVisible: Boolean = false,
    val training: TrainingUi = TrainingUi(),
    val errorMessage: String? = null
)

class GestureViewModel(app: Application) : AndroidViewModel(app) {

    private val settingsRepo = SettingsRepository(app)
    private val libraryRepo = LibraryRepository(app)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** One-shot messages for toasts. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    val customClassifier = CustomGestureClassifier()
    val speech = SpeechEngine(app) { msg -> _messages.tryEmit(msg) }

    private val _uiState = MutableStateFlow(UiState(config = settingsRepo.load(), library = libraryRepo.load()))
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val coordinator = GestureRecognitionCoordinator { _uiState.value.config }
    private val sequenceEngine = GestureSequenceEngine { _uiState.value.config }

    private val transcript = ArrayList<GestureResult>()
    private val transcriptSequences = ArrayList<String>()

    // palm-hold state
    private var palmStartMs = 0L
    private var palmLastSeenMs = 0L
    private var palmFired = false

    // training state
    private var trainingJob: Job? = null
    private var captureActive = false
    private var captureTwoHand = false
    private var lastCaptureHint = ""
    private val captured = ArrayList<FloatArray>()
    private var pendingName = ""
    private var pendingPhrase = ""
    private val recordedSteps = ArrayList<GestureResult>()

    private var saveSettingsJob: Job? = null

    init {
        sequenceEngine.labelResolver = { key -> labelForKey(key) }
        applyLibrary(_uiState.value.library)
        onConfigApplied(_uiState.value.config)
    }

    // ------------------------------------------------------------------ frames

    fun onFrame(frame: RecognitionFrame) {
        val state = _uiState.value
        val cfg = state.config

        if (state.training.mode == TrainingMode.GESTURE) {
            captureFrame(frame)
            _uiState.update { it.copy(metrics = frame.metrics, tracking = frame.hands.isNotEmpty()) }
            return
        }

        val recording = state.training.mode == TrainingMode.SEQUENCE
        val stabilized = coordinator.consume(frame.results, frame.timestampMs)
        val known = stabilized.mapNotNull { it.result }.filter { it.gesture.isKnown }
        val primary = known.maxByOrNull { it.confidence }
        val handStatuses = known.map { HandStatus(it.handedness, it.label, it.confidence) }

        var lastMatch: SequenceMatch? = null
        for (s in stabilized) {
            val r = s.result ?: continue
            if (!s.isNewCommitted || !r.gesture.isKnown) continue

            if (recording) {
                recordedSteps.add(r)
                continue
            }
            val appended = sequenceEngine.append(r)
            if (!appended.accepted) continue

            addToTranscript(r, cfg)
            if (cfg.speakGestures) {
                val text = if (cfg.announceHandSide && frame.results.size > 1 && r.handedness != Handedness.BOTH) {
                    "${r.handedness.label} hand, ${r.spoken}"
                } else r.spoken
                speech.speak(text, flush = true)
            }
            val m = appended.match
            if (m != null) {
                lastMatch = m
                transcriptSequences.add(m.phrase)
                if (cfg.speakSequences) speech.speak(m.phrase, flush = false)
            }
        }

        val palm = if (recording) 0f else updatePalm(frame, cfg)

        _uiState.update { cur ->
            cur.copy(
                tracking = primary != null,
                currentGesture = primary,
                hands = handStatuses,
                transcript = transcript.map { it.label },
                lastSequenceMatch = lastMatch ?: cur.lastSequenceMatch,
                metrics = frame.metrics,
                palmProgress = palm,
                training = if (recording) recordingUi(cur.training) else cur.training,
                errorMessage = null
            )
        }
    }

    private fun addToTranscript(r: GestureResult, cfg: GestureConfig) {
        transcript.add(r)
        while (transcript.size > cfg.transcriptMaxLength) transcript.removeAt(0)
    }

    // ------------------------------------------------------------------ palm hold -> read aloud

    private fun updatePalm(frame: RecognitionFrame, cfg: GestureConfig): Float {
        if (!cfg.palmReadEnabled) {
            resetPalm()
            return 0f
        }
        val now = frame.timestampMs
        val palm = frame.results.any { it.gesture == GestureType.OPEN_PALM && it.confidence >= cfg.confidenceThreshold }
        if (palm) {
            if (palmStartMs == 0L || now - palmLastSeenMs > PALM_GRACE_MS) {
                palmStartMs = now
                palmFired = false
            }
            palmLastSeenMs = now
        } else if (palmStartMs != 0L && now - palmLastSeenMs > PALM_GRACE_MS) {
            resetPalm()
        }
        if (palmStartMs == 0L || palmFired) return 0f

        val elapsed = now - palmStartMs
        if (elapsed >= cfg.palmHoldMs) {
            palmFired = true
            readTranscriptAloud(cfg)
            return 0f
        }
        return if (elapsed < PALM_SHOW_AFTER_MS) 0f else (elapsed.toFloat() / cfg.palmHoldMs).coerceIn(0.01f, 1f)
    }

    private fun resetPalm() {
        palmStartMs = 0L
        palmLastSeenMs = 0L
        palmFired = false
    }

    private fun readTranscriptAloud(cfg: GestureConfig) {
        val items = transcript.toMutableList()
        // The palm that triggered the reading is not part of the message.
        while (items.isNotEmpty() && items.last().gesture == GestureType.OPEN_PALM) items.removeAt(items.lastIndex)
        if (items.isEmpty()) {
            _messages.tryEmit("Nothing to read yet")
            return
        }
        val text = buildString {
            append(items.joinToString(", ") { it.spoken })
            val seqs = transcriptSequences.distinct()
            if (seqs.isNotEmpty()) append(". ").append(seqs.joinToString(", "))
        }
        if (cfg.speechEnabled) speech.speak(text, flush = true) else _messages.tryEmit(text)
        if (cfg.clearAfterRead) {
            transcript.clear()
            transcriptSequences.clear()
            sequenceEngine.reset()
        }
    }

    // ------------------------------------------------------------------ training: gestures

    fun isGestureNameTaken(name: String, exceptId: String? = null): Boolean =
        _uiState.value.library.gestures.any { it.id != exceptId && it.name.equals(name.trim(), ignoreCase = true) }

    fun startGestureTraining(name: String, phrase: String, twoHand: Boolean) {
        cancelTraining()
        pendingName = name.trim()
        pendingPhrase = phrase.trim()
        captureTwoHand = twoHand
        captured.clear()
        captureActive = false
        lastCaptureHint = ""
        resetPalm()
        coordinator.reset()
        val what = if (twoHand) "both hands" else "your hand"
        trainingJob = viewModelScope.launch {
            for (i in COUNTDOWN_SECONDS downTo 1) {
                setTraining(
                    TrainingUi(
                        mode = TrainingMode.GESTURE,
                        title = "Training “$pendingName”",
                        status = "Get ready… $i — show $what in the pose",
                        progress = 0f
                    )
                )
                delay(1000)
            }
            captureActive = true
            setTraining(
                TrainingUi(
                    mode = TrainingMode.GESTURE,
                    title = "Training “$pendingName”",
                    status = "Hold the pose and tilt it slightly",
                    progress = 0f
                )
            )
        }
    }

    private fun captureFrame(frame: RecognitionFrame) {
        if (!captureActive) return
        val features: FloatArray? = if (captureTwoHand) {
            frame.twoHandFeatures
        } else {
            frame.hands.maxByOrNull { it.observation.confidence }?.features
        }
        if (features == null) {
            val hint = if (captureTwoHand) "Show both hands (one left, one right)" else "Show your hand to the camera"
            if (hint != lastCaptureHint) {
                lastCaptureHint = hint
                setTraining(_uiState.value.training.copy(status = hint))
            }
            return
        }
        lastCaptureHint = ""
        captured.add(features.copyOf())
        val progress = captured.size.toFloat() / TARGET_SAMPLES
        if (captured.size >= TARGET_SAMPLES) {
            finishGestureTraining()
        } else {
            setTraining(
                _uiState.value.training.copy(
                    status = "Hold the pose and tilt it slightly (${captured.size}/$TARGET_SAMPLES)",
                    progress = progress
                )
            )
        }
    }

    private fun finishGestureTraining() {
        captureActive = false
        val gesture = CustomGesture(newId(), pendingName, pendingPhrase, captureTwoHand, captured.toList())
        val spread = sampleSpread(gesture.samples)
        persistLibrary(_uiState.value.library.copy(gestures = _uiState.value.library.gestures + gesture))
        captured.clear()
        setTraining(TrainingUi())
        _messages.tryEmit(
            if (spread > 0.25f) "Saved “${gesture.name}”, but the pose varied a lot — retrain with a steadier hand for best accuracy"
            else "Saved gesture “${gesture.name}”"
        )
    }

    /** Average distance of the samples to their centroid (how steady the pose was). */
    private fun sampleSpread(samples: List<FloatArray>): Float {
        if (samples.isEmpty()) return 0f
        val dim = samples[0].size
        val centroid = FloatArray(dim)
        for (s in samples) for (i in 0 until dim) centroid[i] += s[i] / samples.size
        var total = 0f
        for (s in samples) total += LandmarkFeatures.rms(s, centroid)
        return total / samples.size
    }

    // ------------------------------------------------------------------ training: sequences

    fun startSequenceRecording(name: String, phrase: String) {
        cancelTraining()
        pendingName = name.trim()
        pendingPhrase = phrase.trim()
        recordedSteps.clear()
        resetPalm()
        coordinator.reset()
        sequenceEngine.reset()
        setTraining(recordingUi(TrainingUi(mode = TrainingMode.SEQUENCE, title = "Recording “$pendingName”")))
    }

    private fun recordingUi(base: TrainingUi): TrainingUi {
        val labels = recordedSteps.mapIndexed { i, r -> "${i + 1}. ${r.label}" }
        return base.copy(
            mode = TrainingMode.SEQUENCE,
            steps = labels,
            canSave = recordedSteps.size >= 2,
            status = if (labels.isEmpty()) "Perform the gestures in order — hold each one briefly"
            else "Keep going, or tap Save when you are done"
        )
    }

    fun undoSequenceStep() {
        if (recordedSteps.isNotEmpty()) recordedSteps.removeAt(recordedSteps.lastIndex)
        setTraining(recordingUi(_uiState.value.training))
    }

    fun saveRecordedSequence() {
        if (recordedSteps.size < 2) {
            _messages.tryEmit("Add at least two gestures")
            return
        }
        val def = SequenceDefinition(newId(), pendingName, recordedSteps.map { it.key }, pendingPhrase)
        persistLibrary(_uiState.value.library.copy(sequences = _uiState.value.library.sequences + def))
        recordedSteps.clear()
        sequenceEngine.reset()
        setTraining(TrainingUi())
        _messages.tryEmit("Saved sequence “${def.name}”")
    }

    fun cancelTraining() {
        trainingJob?.cancel()
        trainingJob = null
        captureActive = false
        captured.clear()
        recordedSteps.clear()
        if (_uiState.value.training.mode != TrainingMode.NONE) setTraining(TrainingUi())
    }

    private fun setTraining(t: TrainingUi) {
        _uiState.update { it.copy(training = t) }
    }

    // ------------------------------------------------------------------ library management

    fun updateGestureInfo(id: String, name: String, phrase: String) {
        val lib = _uiState.value.library
        persistLibrary(lib.copy(gestures = lib.gestures.map { if (it.id == id) it.copy(name = name.trim(), phrase = phrase.trim()) else it }))
    }

    fun updateSequenceInfo(id: String, name: String, phrase: String) {
        val lib = _uiState.value.library
        persistLibrary(lib.copy(sequences = lib.sequences.map { if (it.id == id) it.copy(name = name.trim(), phrase = phrase.trim()) else it }))
    }

    /** Removes a trained gesture and every sequence that used it. */
    fun deleteGesture(id: String) {
        val lib = _uiState.value.library
        val key = "custom:$id"
        persistLibrary(
            lib.copy(
                gestures = lib.gestures.filter { it.id != id },
                sequences = lib.sequences.filter { key !in it.gestures }
            )
        )
    }

    fun sequencesUsing(gestureId: String): List<SequenceDefinition> =
        _uiState.value.library.sequences.filter { "custom:$gestureId" in it.gestures }

    fun deleteSequence(id: String) {
        val lib = _uiState.value.library
        persistLibrary(lib.copy(sequences = lib.sequences.filter { it.id != id }))
    }

    fun restoreDefaultSequences() {
        val lib = _uiState.value.library
        val missing = SequencePresets.defaults.filter { d -> lib.sequences.none { it.id == d.id } }
        persistLibrary(lib.copy(sequences = lib.sequences + missing))
        _messages.tryEmit(if (missing.isEmpty()) "Default sequences are already present" else "Default sequences restored")
    }

    fun labelForKey(key: String): String {
        if (key.startsWith("custom:")) {
            return _uiState.value.library.gestures.firstOrNull { "custom:${it.id}" == key }?.name ?: "(deleted)"
        }
        return GestureType.values().firstOrNull { it.name == key }?.displayName ?: key
    }

    /** Built-in + trained gestures as (key, label), e.g. for building sequences by hand. */
    fun availableGestureKeys(): List<Pair<String, String>> =
        GestureType.builtIns.map { it.name to it.displayName } +
            _uiState.value.library.gestures.map { "custom:${it.id}" to it.name }

    private fun persistLibrary(lib: Library) {
        _uiState.update { it.copy(library = lib) }
        applyLibrary(lib)
        viewModelScope.launch(Dispatchers.IO) { libraryRepo.save(lib) }
    }

    private fun applyLibrary(lib: Library) {
        customClassifier.setGestures(lib.gestures)
        sequenceEngine.setDefinitions(lib.sequences)
    }

    // ------------------------------------------------------------------ settings

    fun updateConfig(transform: (GestureConfig) -> GestureConfig) {
        val updated = transform(_uiState.value.config)
        _uiState.update { it.copy(config = updated) }
        onConfigApplied(updated)
        saveSettingsJob?.cancel()
        saveSettingsJob = viewModelScope.launch {
            delay(400)
            settingsRepo.save(updated)
        }
    }

    fun resetSettings() {
        updateConfig { GestureConfig(useFrontCamera = it.useFrontCamera) }
    }

    private fun onConfigApplied(cfg: GestureConfig) {
        customClassifier.threshold = cfg.customMatchThreshold
        speech.applySettings(cfg)
    }

    fun toggleSpeech() {
        updateConfig { it.copy(speechEnabled = !it.speechEnabled) }
    }

    fun testVoice() {
        speech.speak("Hello. I am your gesture voice.", flush = true)
    }

    fun toggleDebug() = updateConfig { it.copy(showDebug = !it.showDebug) }

    fun toggleCamera() {
        updateConfig { it.copy(useFrontCamera = !it.useFrontCamera) }
        clearSequence()
    }

    // ------------------------------------------------------------------ misc UI state

    fun onAnalysisFps(fps: Float) {
        _uiState.update { it.copy(analysisFps = fps) }
    }

    fun onError(message: String) {
        _uiState.update { it.copy(errorMessage = message, tracking = false) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun clearSequence() {
        sequenceEngine.reset()
        coordinator.reset()
        transcript.clear()
        transcriptSequences.clear()
        resetPalm()
        _uiState.update {
            it.copy(transcript = emptyList(), lastSequenceMatch = null, currentGesture = null, hands = emptyList(), tracking = false, palmProgress = 0f)
        }
    }

    fun showSettings(visible: Boolean) {
        _uiState.update { it.copy(settingsVisible = visible, libraryVisible = if (visible) false else it.libraryVisible) }
    }

    fun showLibrary(visible: Boolean) {
        _uiState.update { it.copy(libraryVisible = visible, settingsVisible = if (visible) false else it.settingsVisible) }
    }

    fun toggleSettings() = showSettings(!_uiState.value.settingsVisible)

    override fun onCleared() {
        super.onCleared()
        speech.shutdown()
    }

    private fun newId(): String = System.currentTimeMillis().toString(36) + (0..999).random().toString(36)

    private companion object {
        const val PALM_GRACE_MS = 500L
        const val PALM_SHOW_AFTER_MS = 600L
        const val COUNTDOWN_SECONDS = 3
        const val TARGET_SAMPLES = 40
    }
}
