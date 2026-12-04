package com.signbridge.gesture.recognition

import com.signbridge.gesture.domain.CustomGesture
import kotlin.math.min

/**
 * k-nearest-neighbour matcher over the user's trained gestures.
 * Thread-safe: the library is swapped atomically, matching runs on the MediaPipe thread.
 */
class CustomGestureClassifier {

    data class Match(val gesture: CustomGesture, val distance: Float, val confidence: Float)

    @Volatile private var singles: List<CustomGesture> = emptyList()
    @Volatile private var doubles: List<CustomGesture> = emptyList()

    /** Max RMS distance for a match. */
    @Volatile var threshold: Float = 0.30f

    fun setGestures(list: List<CustomGesture>) {
        val usable = list.filter { it.samples.isNotEmpty() }
        singles = usable.filter { !it.twoHand }
        doubles = usable.filter { it.twoHand }
    }

    fun classifySingle(features: FloatArray): Match? = best(singles, features)

    fun classifyDouble(features: FloatArray): Match? = best(doubles, features)

    private fun best(candidates: List<CustomGesture>, f: FloatArray): Match? {
        if (candidates.isEmpty()) return null
        val limit = threshold
        var bestGesture: CustomGesture? = null
        var bestD = Float.MAX_VALUE
        var secondD = Float.MAX_VALUE
        for (g in candidates) {
            val d = score(g, f)
            if (d < bestD) {
                secondD = bestD
                bestD = d
                bestGesture = g
            } else if (d < secondD) {
                secondD = d
            }
        }
        val winner = bestGesture ?: return null
        if (bestD > limit) return null
        // Two trained gestures that look alike: refuse to guess.
        if (secondD < Float.MAX_VALUE && bestD > secondD * 0.85f) return null
        val confidence = (0.6f + 0.4f * (1f - bestD / limit)).coerceIn(0f, 1f)
        return Match(winner, bestD, confidence)
    }

    /** Mean of the three closest sample distances (robust against a single noisy sample). */
    private fun score(g: CustomGesture, f: FloatArray): Float {
        val k = min(3, g.samples.size)
        val nearest = FloatArray(k) { Float.MAX_VALUE }
        var usable = 0
        for (s in g.samples) {
            if (s.size != f.size) continue
            usable++
            val d = LandmarkFeatures.rms(s, f)
            // insert into the k smallest
            var idx = -1
            for (i in 0 until k) {
                if (d < nearest[i]) { idx = i; break }
            }
            if (idx >= 0) {
                for (j in k - 1 downTo idx + 1) nearest[j] = nearest[j - 1]
                nearest[idx] = d
            }
        }
        if (usable == 0) return Float.MAX_VALUE
        val n = min(k, usable)
        var sum = 0f
        for (i in 0 until n) sum += nearest[i]
        return sum / n
    }
}
