package com.signbridge.gesture.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.signbridge.gesture.R
import com.signbridge.gesture.camera.CameraFrameAnalyzer
import com.signbridge.gesture.config.GestureConfig
import com.signbridge.gesture.databinding.ActivityMainBinding
import com.signbridge.gesture.domain.Library
import com.signbridge.gesture.domain.RecognitionFrame
import com.signbridge.gesture.recognition.GestureClassifier
import com.signbridge.gesture.recognition.HandLandmarkerEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), SettingsPanelBuilder.Host {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: GestureViewModel by viewModels()
    private lateinit var settingsBuilder: SettingsPanelBuilder

    private var cameraProvider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var analysisExecutor: ExecutorService? = null
    private var initExecutor: ExecutorService? = null
    private var handEngine: HandLandmarkerEngine? = null
    private var frameAnalyzer: CameraFrameAnalyzer? = null

    private val pendingFrame = AtomicReference<RecognitionFrame?>(null)
    @Volatile private var lastFpsPostMs = 0L

    private var viewPortRetries = 0
    private var lastRenderedLibrary: Library? = null
    private var settingsWasVisible = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera() else showPermissionDenied()
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            scheduleRebind()
        }
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupImmersiveMode()
        applyPanelLayout()
        setupControls()

        settingsBuilder = SettingsPanelBuilder(this, binding.settingsContent, viewModel, this)
        settingsBuilder.build(viewModel.uiState.value.config)

        analysisExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "gesture-analysis").apply { isDaemon = true } }
        initExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "gesture-init").apply { isDaemon = true } }
        initEngine()
        observeState()
        ensureCameraPermission()

        onBackPressedDispatcher.addCallback(this) {
            val s = viewModel.uiState.value
            when {
                s.training.mode != TrainingMode.NONE -> viewModel.cancelTraining()
                s.libraryVisible -> viewModel.showLibrary(false)
                s.settingsVisible -> viewModel.showSettings(false)
                else -> {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        setupImmersiveMode()
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displayListener, null)
        if (hasCameraPermission()) startCamera()
    }

    override fun onPause() {
        super.onPause()
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener)
        viewModel.speech.stop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyPanelLayout()
        scheduleRebind()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            cameraProvider?.unbindAll()
        } catch (e: Throwable) {
            Log.w(TAG, "unbindAll failed", e)
        }
        analysisExecutor?.shutdown()
        initExecutor?.shutdown()
        handEngine?.close()
        frameAnalyzer?.close()
    }

    // ------------------------------------------------------------------ window / layout

    private fun setupImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    /** Panels are full-width sheets in portrait and fixed-width side sheets in landscape. */
    private fun applyPanelLayout() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        for (panel in listOf(binding.settingsPanel, binding.libraryPanel)) {
            val lp = panel.layoutParams as FrameLayout.LayoutParams
            lp.width = if (landscape) dp(520) else ViewGroup.LayoutParams.MATCH_PARENT
            lp.gravity = Gravity.END
            panel.layoutParams = lp
        }
        for (card in listOf(binding.bottomPanel, binding.trainingCard)) {
            val lp = card.layoutParams as FrameLayout.LayoutParams
            lp.width = if (landscape) dp(640) else ViewGroup.LayoutParams.MATCH_PARENT
            lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            card.layoutParams = lp
        }
    }

    // ------------------------------------------------------------------ controls

    private fun setupControls() {
        binding.btnSettings.setOnClickListener { viewModel.toggleSettings() }
        binding.btnCloseSettings.setOnClickListener { viewModel.showSettings(false) }
        binding.btnLibrary.setOnClickListener { viewModel.showLibrary(true) }
        binding.btnCloseLibrary.setOnClickListener { viewModel.showLibrary(false) }
        binding.btnSwitchCamera.setOnClickListener { viewModel.toggleCamera() }
        binding.btnDebugToggle.setOnClickListener { viewModel.toggleDebug() }
        binding.btnMute.setOnClickListener { viewModel.toggleSpeech() }
        binding.settingsScrim.setOnClickListener {
            viewModel.showSettings(false)
            viewModel.showLibrary(false)
        }
        binding.sequenceText.setOnClickListener { viewModel.clearSequence() }

        binding.btnAddGesture.setOnClickListener { addGestureFlow() }
        binding.btnAddSequence.setOnClickListener { addSequenceFlow() }
        binding.btnRestoreDefaults.setOnClickListener { viewModel.restoreDefaultSequences() }

        binding.btnTrainUndo.setOnClickListener { viewModel.undoSequenceStep() }
        binding.btnTrainSave.setOnClickListener { viewModel.saveRecordedSequence() }
        binding.btnTrainCancel.setOnClickListener { viewModel.cancelTraining() }
    }

    // SettingsPanelBuilder.Host
    override fun pickVoice() {
        val voices = viewModel.speech.voices()
        if (voices.isEmpty()) {
            toast("No voices found — install a text-to-speech engine in Android settings")
            return
        }
        val current = viewModel.uiState.value.config.ttsVoiceName
        val labels = voices.map { it.label }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Voice")
            .setSingleChoiceItems(labels, voices.indexOfFirst { it.name == current }) { dialog, which ->
                viewModel.updateConfig { it.copy(ttsVoiceName = voices[which].name) }
                viewModel.testVoice()
                dialog.dismiss()
                settingsBuilder.build(viewModel.uiState.value.config)
            }
            .setNeutralButton("Auto (deep male)") { _, _ ->
                viewModel.updateConfig { it.copy(ttsVoiceName = null) }
                settingsBuilder.build(viewModel.uiState.value.config)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // SettingsPanelBuilder.Host
    override fun openLibrary() {
        viewModel.showLibrary(true)
    }

    // SettingsPanelBuilder.Host
    override fun setApiKey() {
        val pad = dp(20)
        val input = EditText(this).apply {
            hint = "Paste your ElevenLabs API key"
            setText(viewModel.uiState.value.config.humanVoiceApiKey)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine()
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("ElevenLabs API key (free)")
            .setMessage("1. Create a free account at elevenlabs.io\n2. Profile → API Keys → Create\n3. Paste the key here.\n\nThe key is stored only on this device.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val key = input.text.toString().trim()
                viewModel.updateConfig { it.copy(humanVoiceApiKey = key, humanVoiceEnabled = key.isNotEmpty()) }
                settingsBuilder.build(viewModel.uiState.value.config)
                if (key.isNotEmpty()) viewModel.testVoice()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // SettingsPanelBuilder.Host
    override fun pickHumanVoice() {
        val key = viewModel.uiState.value.config.humanVoiceApiKey
        if (key.isBlank()) {
            toast("Set your free ElevenLabs API key first")
            return
        }
        toast("Loading voices…")
        viewModel.speech.fetchHumanVoices(key) { voices, error ->
            runOnUiThread {
                if (voices == null) {
                    toast(error ?: "Could not load voices")
                    return@runOnUiThread
                }
                if (voices.isEmpty()) {
                    toast("No voices found on this account")
                    return@runOnUiThread
                }
                val labels = voices.map { v ->
                    if (v.description.isBlank()) v.name else "${v.name} — ${v.description}"
                }.toTypedArray()
                val currentId = viewModel.uiState.value.config.humanVoiceId
                MaterialAlertDialogBuilder(this)
                    .setTitle("Humanlike voice (male voices first)")
                    .setSingleChoiceItems(labels, voices.indexOfFirst { it.id == currentId }) { dialog, which ->
                        val chosen = voices[which]
                        viewModel.updateConfig {
                            it.copy(humanVoiceId = chosen.id, humanVoiceName = chosen.name, humanVoiceEnabled = true)
                        }
                        viewModel.testVoice()
                        dialog.dismiss()
                        settingsBuilder.build(viewModel.uiState.value.config)
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
        }
    }

    // ------------------------------------------------------------------ training flows & dialogs

    private fun addGestureFlow() {
        showItemDialog("New gesture", "", "", showTwoHand = true, positive = "Start training") { name, phrase, twoHand ->
            if (viewModel.isGestureNameTaken(name)) {
                toast("A gesture named “$name” already exists")
            } else {
                viewModel.showLibrary(false)
                viewModel.startGestureTraining(name, phrase, twoHand)
            }
        }
    }

    private fun addSequenceFlow() {
        showItemDialog("New sequence", "", "", showTwoHand = false, positive = "Start recording") { name, phrase, _ ->
            viewModel.showLibrary(false)
            viewModel.startSequenceRecording(name, phrase)
        }
    }

    private fun showItemDialog(
        title: String,
        initialName: String,
        initialPhrase: String,
        showTwoHand: Boolean,
        positive: String,
        onOk: (name: String, phrase: String, twoHand: Boolean) -> Unit
    ) {
        val pad = dp(20)
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, 0)
        }
        val nameInput = EditText(this).apply {
            hint = "Name (e.g. Hello)"
            setText(initialName)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine()
        }
        val phraseInput = EditText(this).apply {
            hint = "Spoken phrase (optional, defaults to the name)"
            setText(initialPhrase)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine()
        }
        val twoHandSwitch = MaterialSwitch(this).apply {
            text = "Uses both hands together"
            visibility = if (showTwoHand) View.VISIBLE else View.GONE
        }
        form.addView(nameInput)
        form.addView(phraseInput)
        form.addView(twoHandSwitch)

        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(form)
            .setPositiveButton(positive) { _, _ ->
                val name = nameInput.text.toString().trim()
                if (name.isEmpty()) {
                    toast("Please enter a name")
                } else {
                    onOk(name, phraseInput.text.toString().trim(), twoHandSwitch.isChecked)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirm(title: String, message: String, onYes: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Delete") { _, _ -> onYes() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    // ------------------------------------------------------------------ state

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.uiState.collectLatest { state -> renderState(state) } }
                launch { viewModel.messages.collectLatest { msg -> toast(msg) } }
            }
        }
        // Rebuild the landmarker when detection settings change (debounced while sliders move).
        lifecycleScope.launch {
            viewModel.uiState.map { it.config.engineKey }.distinctUntilChanged().drop(1).collectLatest {
                delay(500)
                val cfg = viewModel.uiState.value.config
                initExecutor?.execute { handEngine?.applyParams(engineParams(cfg)) }
            }
        }
        // Rebind the camera when the lens or resolution changes.
        lifecycleScope.launch {
            viewModel.uiState.map { it.config.cameraKey }.distinctUntilChanged().drop(1).collectLatest {
                delay(350)
                if (hasCameraPermission()) bindCameraUseCases()
            }
        }
    }

    private fun renderState(state: UiState) {
        val cfg = state.config

        val gesture = state.currentGesture
        binding.gestureLabel.text = gesture?.label ?: getString(R.string.no_gesture)
        binding.gestureConfidence.text =
            if (gesture != null && gesture.gesture.isKnown) "${(gesture.confidence * 100).toInt()}%" else ""
        binding.handsText.text = if (state.hands.size > 1) {
            state.hands.joinToString("   ") { "${it.handedness.label} · ${it.label} ${(it.confidence * 100).toInt()}%" }
        } else ""

        binding.trackingLabel.text = if (state.tracking) getString(R.string.tracking_on) else getString(R.string.tracking_off)
        val dotColor = ContextCompat.getColor(this, if (state.tracking) R.color.status_ok else R.color.status_off)
        binding.trackingDot.background?.mutate()?.setTint(dotColor)

        binding.sequenceText.text = if (state.transcript.isEmpty()) "—" else state.transcript.takeLast(6).joinToString("  ›  ")
        binding.sequenceMatch.text = state.lastSequenceMatch?.name ?: ""

        val palm = state.palmProgress
        val palmActive = palm > 0f
        binding.palmProgress.visibility = if (palmActive) View.VISIBLE else View.GONE
        binding.palmLabel.visibility = if (palmActive) View.VISIBLE else View.GONE
        if (palmActive) {
            binding.palmProgress.progress = (palm * 100).toInt()
            val remaining = ceil((1f - palm) * cfg.palmHoldMs / 1000f).toInt().coerceAtLeast(0)
            binding.palmLabel.text = "Hold palm… reading aloud in ${remaining}s"
        }

        val fps = if (state.metrics.inferenceFps > 0f) state.metrics.inferenceFps else state.analysisFps
        binding.fpsText.text = String.format(Locale.US, "%.1f fps", fps)
        binding.latencyText.text = "${state.metrics.inferenceMs} ms"
        binding.debugPanel.visibility = if (cfg.showDebug) View.VISIBLE else View.GONE

        binding.handOverlay.visibility = if (cfg.showLandmarks) View.VISIBLE else View.GONE
        binding.handOverlay.smoothing = cfg.landmarkSmoothing
        binding.viewFinder.keepScreenOn = cfg.keepScreenOn
        binding.btnMute.alpha = if (cfg.speechEnabled) 1f else 0.4f

        // Panels
        binding.settingsPanel.visibility = if (state.settingsVisible) View.VISIBLE else View.GONE
        binding.libraryPanel.visibility = if (state.libraryVisible) View.VISIBLE else View.GONE
        binding.settingsScrim.visibility = if (state.settingsVisible || state.libraryVisible) View.VISIBLE else View.GONE
        if (state.settingsVisible && !settingsWasVisible) settingsBuilder.build(cfg)
        settingsWasVisible = state.settingsVisible
        if (state.libraryVisible) {
            if (lastRenderedLibrary !== state.library) {
                lastRenderedLibrary = state.library
                renderLibrary(state.library)
            }
        } else {
            lastRenderedLibrary = null
        }

        renderTraining(state.training)

        binding.errorBanner.visibility = if (state.errorMessage != null) View.VISIBLE else View.GONE
        binding.errorBanner.text = state.errorMessage ?: ""
    }

    private fun renderTraining(t: TrainingUi) {
        val active = t.mode != TrainingMode.NONE
        binding.trainingCard.visibility = if (active) View.VISIBLE else View.GONE
        binding.bottomPanel.visibility = if (active) View.GONE else View.VISIBLE
        if (!active) return
        binding.trainingTitle.text = t.title
        binding.trainingStatus.text = t.status
        val gestureMode = t.mode == TrainingMode.GESTURE
        binding.trainingProgress.visibility = if (gestureMode) View.VISIBLE else View.GONE
        binding.trainingProgress.progress = (t.progress * 100).toInt()
        binding.trainingSteps.visibility = if (gestureMode) View.GONE else View.VISIBLE
        binding.trainingSteps.text = if (t.steps.isEmpty()) "—" else t.steps.joinToString("   ")
        binding.btnTrainUndo.visibility = if (gestureMode) View.GONE else View.VISIBLE
        binding.btnTrainSave.visibility = if (gestureMode) View.GONE else View.VISIBLE
        binding.btnTrainSave.alpha = if (t.canSave) 1f else 0.4f
    }

    // ------------------------------------------------------------------ library list

    private fun renderLibrary(lib: Library) {
        val box = binding.libraryContent
        box.removeAllViews()

        addLibraryHeader(box, "Trained gestures")
        if (lib.gestures.isEmpty()) addLibraryEmpty(box, "None yet — tap “+ Gesture” and show a pose to the camera.")
        for (g in lib.gestures) {
            val subtitle = buildString {
                append(g.samples.size).append(" samples · ").append(if (g.twoHand) "two hands" else "one hand")
                if (g.phrase.isNotBlank()) append(" · says “").append(g.phrase).append("”")
            }
            addLibraryRow(
                box, g.name, subtitle,
                onClick = {
                    showItemDialog("Edit gesture", g.name, g.phrase, showTwoHand = false, positive = "Save") { name, phrase, _ ->
                        if (viewModel.isGestureNameTaken(name, g.id)) toast("A gesture named “$name” already exists")
                        else viewModel.updateGestureInfo(g.id, name, phrase)
                    }
                },
                onDelete = {
                    val used = viewModel.sequencesUsing(g.id)
                    val extra = if (used.isEmpty()) "" else "\n\nThis also deletes ${used.size} sequence(s) that use it."
                    confirm("Delete “${g.name}”?", "The trained pose will be removed.$extra") { viewModel.deleteGesture(g.id) }
                }
            )
        }

        addLibraryHeader(box, "Sequences")
        if (lib.sequences.isEmpty()) addLibraryEmpty(box, "None yet — tap “+ Sequence”, then perform the gestures in order.")
        for (s in lib.sequences) {
            val steps = s.gestures.joinToString(" › ") { viewModel.labelForKey(it) }
            val subtitle = if (s.phrase.isNotBlank()) "$steps · says “${s.phrase}”" else steps
            addLibraryRow(
                box, s.name, subtitle,
                onClick = {
                    showItemDialog("Edit sequence", s.name, s.phrase, showTwoHand = false, positive = "Save") { name, phrase, _ ->
                        viewModel.updateSequenceInfo(s.id, name, phrase)
                    }
                },
                onDelete = { confirm("Delete “${s.name}”?", steps) { viewModel.deleteSequence(s.id) } }
            )
        }
    }

    private fun addLibraryHeader(box: LinearLayout, text: String) {
        box.addView(TextView(this).apply {
            this.text = text.uppercase(Locale.getDefault())
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            textSize = 12f
            letterSpacing = 0.08f
            setPadding(0, dp(18), 0, dp(4))
        })
    }

    private fun addLibraryEmpty(box: LinearLayout, text: String) {
        box.addView(TextView(this).apply {
            this.text = text
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            textSize = 13f
            setPadding(0, dp(4), 0, dp(4))
        })
    }

    private fun addLibraryRow(box: LinearLayout, title: String, subtitle: String, onClick: () -> Unit, onDelete: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_chip)
            setPadding(dp(14), dp(10), dp(6), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = title
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            textSize = 16f
            maxLines = 1
        })
        texts.addView(TextView(this).apply {
            text = subtitle
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            textSize = 12f
            maxLines = 2
        })
        val del = TextView(this).apply {
            text = "✕"
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            isClickable = true
            isFocusable = true
            setOnClickListener { onDelete() }
        }
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(del, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(6)
        box.addView(row, lp)
    }

    // ------------------------------------------------------------------ engine / camera

    private fun engineParams(c: GestureConfig) = HandLandmarkerEngine.Params(
        maxHands = c.maxHands,
        minDetectionConfidence = c.minHandDetectionConfidence,
        minPresenceConfidence = c.minHandPresenceConfidence,
        minTrackingConfidence = c.minTrackingConfidence,
        useGpu = c.useGpuDelegate
    )

    private fun initEngine() {
        val engine = HandLandmarkerEngine(
            context = applicationContext,
            classifier = GestureClassifier(),
            custom = viewModel.customClassifier,
            isFrontCamera = { viewModel.uiState.value.config.useFrontCamera },
            onFrame = { frame -> deliverFrame(frame) },
            onError = { msg -> runOnUiThread { viewModel.onError(msg) } }
        )
        handEngine = engine
        val cfg = viewModel.uiState.value.config
        // Model loading can take a moment: keep it off the UI thread.
        initExecutor?.execute { engine.applyParams(engineParams(cfg)) }

        frameAnalyzer = CameraFrameAnalyzer(
            engine = engine,
            isFrontCamera = { viewModel.uiState.value.config.useFrontCamera },
            onFps = { fps ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastFpsPostMs > 500L) {
                    lastFpsPostMs = now
                    runOnUiThread { viewModel.onAnalysisFps(fps) }
                }
            }
        )
    }

    /** Hands the newest frame to the UI thread; older undelivered frames are dropped. */
    private fun deliverFrame(frame: RecognitionFrame) {
        if (pendingFrame.getAndSet(frame) != null) return
        runOnUiThread {
            val f = pendingFrame.getAndSet(null) ?: return@runOnUiThread
            if (isFinishing || isDestroyed) return@runOnUiThread
            binding.handOverlay.setFrame(if (viewModel.uiState.value.config.showLandmarks) f else null)
            viewModel.onFrame(f)
        }
    }

    private fun ensureCameraPermission() {
        // When permission is already granted, onResume() starts the camera.
        if (!hasCameraPermission()) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun showPermissionDenied() {
        viewModel.onError(getString(R.string.camera_permission_denied))
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                cameraProvider = providerFuture.get()
                bindCameraUseCases()
            } catch (e: Exception) {
                Log.e(TAG, "Camera provider init failed", e)
                viewModel.onError(getString(R.string.camera_error))
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun currentRotation(): Int = binding.viewFinder.display?.rotation ?: Surface.ROTATION_0

    private val rebindRunnable = Runnable {
        if (hasCameraPermission()) bindCameraUseCases()
    }

    /**
     * After a rotation the preview's visible area changes, so the shared ViewPort (which crops the
     * analysis frames to exactly what is on screen) has to be recreated. Debounced.
     */
    private fun scheduleRebind() {
        binding.root.removeCallbacks(rebindRunnable)
        binding.root.postDelayed(rebindRunnable, 250L)
    }

    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return
        val executor = analysisExecutor ?: return
        val analyzer = frameAnalyzer ?: return
        val cfg = viewModel.uiState.value.config
        val lens = if (cfg.useFrontCamera) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        val cameraSelector = CameraSelector.Builder().requireLensFacing(lens).build()
        val rotation = currentRotation()

        val previewUseCase = Preview.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .setTargetRotation(rotation)
            .build()
            .also { it.setSurfaceProvider(binding.viewFinder.surfaceProvider) }

        val analysisUseCase = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setTargetResolution(Size(cfg.analysisWidth, cfg.analysisHeight))
            .setTargetRotation(rotation)
            .build()
            .also { it.setAnalyzer(executor, analyzer) }

        preview = previewUseCase
        imageAnalysis = analysisUseCase

        // Shared ViewPort: preview and analysis then show exactly the same area, which keeps the
        // landmark overlay perfectly aligned with the hand. It is null until the view is laid out.
        val viewPort = binding.viewFinder.viewPort
        if (viewPort == null && viewPortRetries < 8) {
            viewPortRetries++
            binding.viewFinder.postDelayed({ bindCameraUseCases() }, 120L)
            return
        }
        viewPortRetries = 0

        try {
            provider.unbindAll()
            val group = UseCaseGroup.Builder()
                .addUseCase(previewUseCase)
                .addUseCase(analysisUseCase)
            if (viewPort != null) group.setViewPort(viewPort)
            provider.bindToLifecycle(this, cameraSelector, group.build())
            binding.viewFinder.scaleX = 1f
        } catch (e: Exception) {
            Log.e(TAG, "bindCameraUseCases failed", e)
            viewModel.onError(getString(R.string.camera_error))
        }
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}
