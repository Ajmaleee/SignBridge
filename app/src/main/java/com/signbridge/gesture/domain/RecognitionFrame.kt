package com.signbridge.gesture.domain

/** One tracked hand in a frame: raw landmarks, its classified gesture and its feature vector. */
class TrackedHand(
    val observation: HandObservation,
    val result: GestureResult,
    val features: FloatArray
)

/** Everything produced for one camera frame. */
class RecognitionFrame(
    val hands: List<TrackedHand>,
    /** Results fed to the stabilizer (a two-hand match replaces the per-hand results). */
    val results: List<GestureResult>,
    /** Feature vector for two-hand gestures; null unless exactly a left and a right hand are visible. */
    val twoHandFeatures: FloatArray?,
    val metrics: FrameMetrics,
    val imageWidth: Int,
    val imageHeight: Int,
    val timestampMs: Long
)
