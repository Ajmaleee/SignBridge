package com.signbridge.gesture.recognition

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import com.signbridge.gesture.domain.FrameMetrics
import com.signbridge.gesture.domain.GestureResult
import com.signbridge.gesture.domain.GestureType
import com.signbridge.gesture.domain.HandObservation
import com.signbridge.gesture.domain.Handedness
import com.signbridge.gesture.domain.LandmarkPoint
import com.signbridge.gesture.domain.RecognitionFrame
import com.signbridge.gesture.domain.TrackedHand
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * MediaPipe HandLandmarker (LIVE_STREAM) wrapper.
 * Tracks up to two hands, classifies each (built-in geometry + the user's trained gestures)
 * and also tries to match trained two-hand gestures.
 */
class HandLandmarkerEngine(
    private val context: Context,
    private val classifier: GestureClassifier,
    private val custom: CustomGestureClassifier,
    /** True when the front camera is active: the frame is mirrored, so MediaPipe's labels are right. */
    private val isFrontCamera: () -> Boolean,
    private val onFrame: (RecognitionFrame) -> Unit,
    private val onError: (String) -> Unit
) {
    data class Params(
        val maxHands: Int = 2,
        val minDetectionConfidence: Float = 0.5f,
        val minPresenceConfidence: Float = 0.5f,
        val minTrackingConfidence: Float = 0.5f,
        val useGpu: Boolean = false
    )

    @Volatile private var handLandmarker: HandLandmarker? = null
    private val released = AtomicBoolean(false)
    private val lastInferenceStart = AtomicLong(0L)
    private val fpsWindow = FpsWindow()

    @Volatile private var params = Params()

    /** Applies new parameters; rebuilds the landmarker only if something changed. */
    @Synchronized
    fun applyParams(p: Params) {
        if (p == params && handLandmarker != null) return
        params = p
        closeLandmarker()
        initialize()
    }

    @Synchronized
    fun initialize() {
        if (handLandmarker != null || released.get()) return
        val p = params
        val created = tryCreate(p, p.useGpu) ?: if (p.useGpu) {
            Log.w(TAG, "GPU delegate failed, falling back to CPU")
            tryCreate(p, false)
        } else null
        handLandmarker = created
        if (created != null) Log.i(TAG, "HandLandmarker initialized (maxHands=${p.maxHands}, gpu=${p.useGpu})")
    }

    private fun tryCreate(p: Params, gpu: Boolean): HandLandmarker? {
        return try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(MODEL_ASSET)
                .setDelegate(if (gpu) Delegate.GPU else Delegate.CPU)
                .build()
            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(p.maxHands)
                .setMinHandDetectionConfidence(p.minDetectionConfidence)
                .setMinHandPresenceConfidence(p.minPresenceConfidence)
                .setMinTrackingConfidence(p.minTrackingConfidence)
                .setResultListener { result, image -> handleResult(result, image) }
                .setErrorListener { e ->
                    Log.e(TAG, "HandLandmarker error", e)
                    onError(e.message ?: "Recognition error")
                }
                .build()
            HandLandmarker.createFromOptions(context, options)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize HandLandmarker (gpu=$gpu)", t)
            if (!gpu) onError("Failed to initialize recognizer: ${t.message ?: "unknown"}")
            null
        }
    }

    fun isReady(): Boolean = handLandmarker != null && !released.get()

    fun detectAsync(mpImage: MPImage, frameTimeMs: Long) {
        val landmarker = handLandmarker ?: return
        if (released.get()) return
        try {
            lastInferenceStart.set(SystemClock.elapsedRealtime())
            landmarker.detectAsync(mpImage, frameTimeMs)
        } catch (t: Throwable) {
            Log.e(TAG, "detectAsync failed", t)
        }
    }

    private fun handleResult(result: HandLandmarkerResult, input: MPImage) {
        if (released.get()) return
        val now = SystemClock.elapsedRealtime()
        val inferenceMs = (now - lastInferenceStart.get()).coerceAtLeast(0L)
        val fps = fpsWindow.tick(now)
        val w = input.width
        val h = input.height
        val aspect = if (h > 0) w.toFloat() / h.toFloat() else 1f

        val observations = mapObservations(result, now)
        val hands = observations.map { obs ->
            val cls = classifier.classify(obs.landmarks, obs.handedness)
            val features = LandmarkFeatures.single(obs.landmarks, obs.handedness, aspect)
            var gesture = cls.gesture
            var confidence = cls.confidence
            var cId: String? = null
            var cName: String? = null
            var cPhrase: String? = null
            // A trained gesture that matches wins over the built-in guess.
            val match = custom.classifySingle(features)
            if (match != null) {
                gesture = GestureType.CUSTOM
                confidence = match.confidence
                cId = match.gesture.id
                cName = match.gesture.name
                cPhrase = match.gesture.phrase
            }
            val r = GestureResult(
                gesture = gesture,
                confidence = confidence * obs.confidence.coerceIn(0f, 1f),
                handedness = obs.handedness,
                timestampMs = obs.timestampMs,
                customId = cId,
                customName = cName,
                customPhrase = cPhrase
            )
            TrackedHand(obs, r, features)
        }

        // Two-hand gestures: need exactly one left and one right hand.
        var twoHandFeatures: FloatArray? = null
        var results: List<GestureResult> = hands.map { it.result }
        if (hands.size == 2) {
            val left = hands.firstOrNull { it.observation.handedness == Handedness.LEFT }
            val right = hands.firstOrNull { it.observation.handedness == Handedness.RIGHT }
            if (left != null && right != null) {
                val f = LandmarkFeatures.double(left.observation.landmarks, right.observation.landmarks, aspect)
                twoHandFeatures = f
                val m = custom.classifyDouble(f)
                if (m != null) {
                    val conf = (left.observation.confidence + right.observation.confidence) / 2f
                    results = listOf(
                        GestureResult(
                            gesture = GestureType.CUSTOM,
                            confidence = m.confidence * conf.coerceIn(0f, 1f),
                            handedness = Handedness.BOTH,
                            timestampMs = now,
                            customId = m.gesture.id,
                            customName = m.gesture.name,
                            customPhrase = m.gesture.phrase
                        )
                    )
                }
            }
        }

        onFrame(
            RecognitionFrame(
                hands = hands,
                results = results,
                twoHandFeatures = twoHandFeatures,
                metrics = FrameMetrics(inferenceMs = inferenceMs, inferenceFps = fps, analysisFps = fps),
                imageWidth = w,
                imageHeight = h,
                timestampMs = now
            )
        )
    }

    private fun mapObservations(result: HandLandmarkerResult, timestampMs: Long): List<HandObservation> {
        val hands = result.landmarks()
        val handednesses = result.handedness()
        if (hands.isEmpty()) return emptyList()
        val swap = !isFrontCamera()
        val list = ArrayList<HandObservation>(hands.size)
        for (index in hands.indices) {
            val lmList = hands[index]
            if (lmList.size < 21) continue
            val pts = ArrayList<LandmarkPoint>(21)
            for (lm in lmList) pts.add(LandmarkPoint(lm.x(), lm.y(), lm.z()))
            val category = handednesses.getOrNull(index)?.firstOrNull()
            var side = Handedness.fromLabel(category?.categoryName())
            // MediaPipe assumes a mirrored (selfie) image; the back camera is not mirrored.
            if (swap) side = side.opposite()
            list.add(HandObservation(side, pts, category?.score() ?: 1f, timestampMs))
        }
        // Two hands with the same label: assign left/right by position in the (upright) frame.
        if (list.size == 2 && list[0].handedness == list[1].handedness && list[0].handedness != Handedness.UNKNOWN) {
            val leftMost = if (list[0].landmarks[0].x <= list[1].landmarks[0].x) 0 else 1
            list[leftMost] = list[leftMost].copy(handedness = Handedness.LEFT)
            list[1 - leftMost] = list[1 - leftMost].copy(handedness = Handedness.RIGHT)
        }
        return list
    }

    @Synchronized
    private fun closeLandmarker() {
        try {
            handLandmarker?.close()
        } catch (t: Throwable) {
            Log.w(TAG, "Error closing HandLandmarker", t)
        } finally {
            handLandmarker = null
        }
    }

    /** Final release (activity destroyed). */
    @Synchronized
    fun close() {
        if (released.getAndSet(true)) return
        closeLandmarker()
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
