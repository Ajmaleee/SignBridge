package com.signbridge.gesture.recognition

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import com.signbridge.gesture.domain.FrameMetrics
import com.signbridge.gesture.domain.GestureResult
import com.signbridge.gesture.domain.HandObservation
import com.signbridge.gesture.domain.Handedness
import com.signbridge.gesture.domain.LandmarkPoint
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class HandLandmarkerEngine(
    private val context: Context,
    private val classifier: GestureClassifier,
    private val onResults: (List<GestureResult>, FrameMetrics) -> Unit,
    private val onError: (String) -> Unit
) {
    private var handLandmarker: HandLandmarker? = null
    private val isClosed = AtomicBoolean(false)
    private val lastInferenceStart = AtomicLong(0L)
    private val fpsWindow = FpsWindow()

    @Volatile
    var minHandDetectionConfidence: Float = 0.5f
    @Volatile
    var minHandPresenceConfidence: Float = 0.5f
    @Volatile
    var minTrackingConfidence: Float = 0.5f
    @Volatile
    var maxHands: Int = 2

    @Synchronized
    fun initialize() {
        if (handLandmarker != null || isClosed.get()) return
        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(MODEL_ASSET)
                .setDelegate(Delegate.CPU) // Snapdragon 429 Adreno; CPU is more predictable for this workload
                .build()

            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(maxHands)
                .setMinHandDetectionConfidence(minHandDetectionConfidence)
                .setMinHandPresenceConfidence(minHandPresenceConfidence)
                .setMinTrackingConfidence(minTrackingConfidence)
                .setResultListener(::handleResult)
                .setErrorListener { e ->
                    Log.e(TAG, "HandLandmarker error", e)
                    onError(e.message ?: "Recognition error")
                }
                .build()

            handLandmarker = HandLandmarker.createFromOptions(context, options)
            Log.i(TAG, "HandLandmarker initialized")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize HandLandmarker", t)
            onError("Failed to initialize recognizer: ${t.message ?: "unknown"}")
        }
    }

    fun isReady(): Boolean = handLandmarker != null && !isClosed.get()

    fun detectAsync(mpImage: MPImage, frameTimeMs: Long) {
        val landmarker = handLandmarker ?: return
        if (isClosed.get()) return
        try {
            lastInferenceStart.set(SystemClock.elapsedRealtime())
            landmarker.detectAsync(mpImage, frameTimeMs)
        } catch (t: Throwable) {
            Log.e(TAG, "detectAsync failed", t)
            onError("Inference failed: ${t.message ?: "unknown"}")
        }
    }

    private fun handleResult(result: HandLandmarkerResult, inputImage: MPImage) {
        if (isClosed.get()) return
        val now = SystemClock.elapsedRealtime()
        val inferenceMs = (now - lastInferenceStart.get()).coerceAtLeast(0L)
        val inferenceFps = fpsWindow.tick(now)

        val observations = mapObservations(result, now)
        val gestures = observations.map { obs ->
            val cls = classifier.classify(obs.landmarks, obs.handedness)
            GestureResult(
                gesture = cls.gesture,
                confidence = cls.confidence * obs.confidence.coerceIn(0f, 1f),
                handedness = obs.handedness,
                timestampMs = obs.timestampMs
            )
        }

        onResults(
            gestures,
            FrameMetrics(inferenceMs = inferenceMs, inferenceFps = inferenceFps, analysisFps = inferenceFps)
        )
    }

    private fun mapObservations(result: HandLandmarkerResult, timestampMs: Long): List<HandObservation> {
        val hands = result.landmarks()
        val handednesses = result.handedness()
        if (hands.isEmpty()) return emptyList()
        return hands.mapIndexedNotNull { index, lmList ->
            if (lmList.size < 21) return@mapIndexedNotNull null
            val pts = ArrayList<LandmarkPoint>(21)
            for (lm in lmList) {
                pts.add(LandmarkPoint(lm.x(), lm.y(), lm.z()))
            }
            val category = handednesses.getOrNull(index)?.firstOrNull()
            val label = category?.categoryName()
            val score = category?.score() ?: 1f
            HandObservation(
                handedness = Handedness.fromLabel(label),
                landmarks = pts,
                confidence = score,
                timestampMs = timestampMs
            )
        }
    }

    @Synchronized
    fun close() {
        if (isClosed.getAndSet(true)) return
        try {
            handLandmarker?.close()
        } catch (t: Throwable) {
            Log.w(TAG, "Error closing HandLandmarker", t)
        } finally {
            handLandmarker = null
        }
    }

    private class FpsWindow {
        private val samples = ArrayDeque<Long>()
        fun tick(now: Long): Float {
            samples.addLast(now)
            while (samples.isNotEmpty() && now - samples.first() > 1000L) samples.removeFirst()
            return if (samples.size <= 1) 0f else (samples.size - 1) * 1000f / (now - samples.first()).coerceAtLeast(1L)
        }
    }

    companion object {
        private const val TAG = "HandLandmarkerEngine"
        private const val MODEL_ASSET = "hand_landmarker.task"
    }
}
