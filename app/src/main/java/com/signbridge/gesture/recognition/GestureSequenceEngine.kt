package com.signbridge.gesture.recognition

import com.signbridge.gesture.config.GestureConfig
import com.signbridge.gesture.config.SequenceDefinition
import com.signbridge.gesture.domain.GestureResult
import com.signbridge.gesture.domain.SequenceMatch

/** Ordered sequence matching over committed gestures (either hand, in time order). */
class GestureSequenceEngine(
    private val configProvider: () -> GestureConfig
) {
    data class AppendResult(val accepted: Boolean, val match: SequenceMatch?)

    private val history = ArrayDeque<GestureResult>()

    /** Longest sequences first so the most specific one wins. */
    var definitions: List<SequenceDefinition> = emptyList()
        private set

    /** Maps gesture keys to display names for [SequenceMatch.steps]. */
    var labelResolver: (String) -> String = { it }

    fun setDefinitions(defs: List<SequenceDefinition>) {
        definitions = defs.filter { it.gestures.isNotEmpty() }.sortedByDescending { it.gestures.size }
    }

    fun append(result: GestureResult): AppendResult {
        if (!result.gesture.isKnown) return AppendResult(accepted = false, match = null)
        val cfg = configProvider()

        val last = history.lastOrNull()
        if (last != null) {
            val gap = result.timestampMs - last.timestampMs
            if (gap > cfg.sequenceTimeoutMs) {
                history.clear()
            } else if (last.key == result.key && gap < cfg.dedupeWindowMs) {
                // Same gesture from the other hand / jitter: not a new step.
                return AppendResult(accepted = false, match = null)
            }
        }

        history.addLast(result)
        while (history.size > cfg.maxSequenceLength) history.removeFirst()
        return AppendResult(accepted = true, match = findMatch(result.timestampMs))
    }

    fun reset() {
        history.clear()
    }

    private fun findMatch(now: Long): SequenceMatch? {
        if (definitions.isEmpty() || history.isEmpty()) return null
        val keys = history.map { it.key }
        for (def in definitions) {
            val n = def.gestures.size
            if (keys.size < n) continue
            if (keys.takeLast(n) == def.gestures) {
                return SequenceMatch(def.id, def.name, def.spoken, def.gestures.map(labelResolver), now)
            }
        }
        return null
    }
}
