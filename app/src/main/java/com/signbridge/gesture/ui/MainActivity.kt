package com.signbridge.gesture.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.util.Size
import android.view.View
import android.widget.SeekBar
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.signbridge.gesture.R
import com.signbridge.gesture.camera.CameraFrameAnalyzer
import com.signbridge.gesture.databinding.ActivityMainBinding
import com.signbridge.gesture.domain.GestureResult
import com.signbridge.gesture.recognition.GestureClassifier
import com.signbridge.gesture.recognition.HandLandmarkerEngine
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: GestureViewModel by viewModels()

    private var cameraProvider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var analysisExecutor: ExecutorService? = null
    private var handEngine: HandLandmarkerEngine? = null
    private var frameAnalyzer: CameraFrameAnalyzer? = null
    @Volatile private var lensFacing: Int = CameraSelector.LENS_FACING_FRONT

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera() else showPermissionDenied()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupImmersiveMode()
        setupControls()
        observeState()

        analysisExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "gesture-analysis").apply { isDaemon = true } }
        initEngine()
        ensureCameraPermission()
    }

    override fun onResume() {
        super.onResume()
        setupImmersiveMode()
        if (hasCameraPermission()) startCamera()
    }

    override fun onPause() {
        super.onPause()
        // CameraX unbinds via lifecycle; engine stays alive for fast resume
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            cameraProvider?.unbindAll()
        } catch (e: Throwable) {
            Log.w(TAG, "unbindAll failed", e)
        }
        analysisExecutor?.shutdown()
        handEngine?.close()
        frameAnalyzer?.close()
    }

    private fun setupImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun setupControls() {
        binding.btnSettings.setOnClickListener { viewModel.toggleSettings() }
        binding.btnCloseSettings.setOnClickListener { viewModel.closeSettings() }
        binding.btnSwitchCamera.setOnClickListener { viewModel.toggleCamera() }
        binding.btnClearSequence.setOnClickListener { viewModel.clearSequence() }
        binding.btnDebugToggle.setOnClickListener { viewModel.toggleDebug() }
        binding.settingsScrim.setOnClickListener { viewModel.closeSettings() }

        binding.seekConfidence.setOnSeekBarChangeListener(simpleSeek { progress, fromUser ->
            if (fromUser) viewModel.setConfidenceThreshold(progress / 100f)
        })
        binding.seekHold.setOnSeekBarChangeListener(simpleSeek { progress, fromUser ->
            if (fromUser) viewModel.setHoldDuration(progress.toLong())
        })
        binding.seekTimeout.setOnSeekBarChangeListener(simpleSeek { progress, fromUser ->
            if (fromUser) viewModel.setSequenceTimeout(progress.toLong())
        })
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var lastLensFacing: Int? = null
                viewModel.uiState.collect { state ->
                    lensFacing = if (state.useFrontCamera) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
                    renderState(state)
                    if (lastLensFacing != null && lastLensFacing != lensFacing && hasCameraPermission()) {
                        bindCameraUseCases()
                    }
                    lastLensFacing = lensFacing
                }
            }
        }
    }

    private fun renderState(state: UiState) {
        val gesture = state.currentGesture
        binding.gestureLabel.text = gesture?.gesture?.displayName ?: getString(R.string.no_gesture)
        binding.gestureConfidence.text = if (gesture != null && gesture.gesture.isKnown) {
            "${(gesture.confidence * 100).toInt()}%"
        } else ""

        binding.trackingLabel.text = if (state.tracking) getString(R.string.tracking_on) else getString(R.string.tracking_off)
        val dotColor = ContextCompat.getColor(this, if (state.tracking) R.color.status_ok else R.color.status_off)
        binding.trackingDot.background?.mutate()?.setTint(dotColor)

        binding.sequenceText.text = formatSequence(state.recentGestures)
        binding.sequenceMatch.text = state.lastSequenceMatch?.name ?: ""

        val fps = if (state.metrics.inferenceFps > 0f) state.metrics.inferenceFps else state.analysisFps
        binding.fpsText.text = String.format(Locale.US, "%.1f fps", fps)
        binding.latencyText.text = "${state.metrics.inferenceMs} ms"
        binding.debugPanel.visibility = if (state.debugVisible) View.VISIBLE else View.GONE

        binding.settingsPanel.visibility = if (state.settingsVisible) View.VISIBLE else View.GONE
        binding.settingsScrim.visibility = if (state.settingsVisible) View.VISIBLE else View.GONE

        binding.seekConfidence.progress = (state.config.confidenceThreshold * 100).toInt()
        binding.seekHold.progress = state.config.holdDurationMs.toInt()
        binding.seekTimeout.progress = state.config.sequenceTimeoutMs.toInt()
        binding.confidenceValue.text = String.format(Locale.US, "%.2f", state.config.confidenceThreshold)
        binding.holdValue.text = "${state.config.holdDurationMs} ms"
        binding.timeoutValue.text = "${state.config.sequenceTimeoutMs} ms"

        binding.errorBanner.visibility = if (state.errorMessage != null) View.VISIBLE else View.GONE
        binding.errorBanner.text = state.errorMessage ?: ""
    }

    private fun formatSequence(items: List<GestureResult>): String {
        if (items.isEmpty()) return "—"
        return items.takeLast(5).joinToString("  ›  ") { it.gesture.displayName }
    }

    private fun initEngine() {
        val engine = HandLandmarkerEngine(
            context = applicationContext,
            classifier = GestureClassifier(),
            onResults = { results, metrics -> runOnUiThread { viewModel.onRecognitionResults(results, metrics) } },
            onError = { msg -> runOnUiThread { viewModel.onError(msg) } }
        )
        engine.initialize()
        handEngine = engine
        frameAnalyzer = CameraFrameAnalyzer(
            engine = engine,
            isFrontCamera = { lensFacing == CameraSelector.LENS_FACING_FRONT },
            onFps = { fps -> runOnUiThread { viewModel.onAnalysisFps(fps) } }
        )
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

    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return
        val executor = analysisExecutor ?: return
        val analyzer = frameAnalyzer ?: return

        val cameraSelector = CameraSelector.Builder().requireLensFacing(lensFacing).build()

        val previewUseCase = Preview.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .build()
            .also { it.setSurfaceProvider(binding.viewFinder.surfaceProvider) }

        val analysisUseCase = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setTargetResolution(Size(640, 480)) // low-res inference stream
            .build()
            .also { it.setAnalyzer(executor, analyzer) }

        preview = previewUseCase
        imageAnalysis = analysisUseCase

        try {
            provider.unbindAll()
            provider.bindToLifecycle(this, cameraSelector, previewUseCase, analysisUseCase)
            // PreviewView already mirrors the front camera preview, so no manual flip here.
            binding.viewFinder.scaleX = 1f
        } catch (e: Exception) {
            Log.e(TAG, "bindCameraUseCases failed", e)
            viewModel.onError(getString(R.string.camera_error))
        }
    }

    private fun simpleSeek(onChange: (Int, Boolean) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = onChange(progress, fromUser)
        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
        override fun onStopTrackingTouch(seekBar: SeekBar?) {}
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}
