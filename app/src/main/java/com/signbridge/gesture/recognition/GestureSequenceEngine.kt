package com.signbridge.gesture.recognition

import com.signbridge.gesture.config.GestureConfig
import com.signbridge.gesture.config.SequenceDefinition
import com.signbridge.gesture.domain.GestureResult
import com.signbridge.gesture.domain.GestureType
import com.signbridge.gesture.domain.SequenceMatch

class GestureSequenceEngine(
    private val configProvider: () -> GestureConfig
) {
    private val _history = ArrayDeque<GestureResult>()
    val history: List<GestureResult> get() = _history.toList()

    var definitions: List<SequenceDefinition> = emptyList()
        private set

    fun setDefinitions(defs: List<SequenceDefinition>) {
        definitions = defs
    }

    fun append(result: GestureResult): SequenceMatch? {
        val cfg = configProvider()
        if (!result.gesture.isKnown) return null
        prune(result.timestampMs, cfg.sequenceTimeoutMs)

        val last = _history.lastOrNull()
        if (last != null && last.gesture == result.gesture && last.handedness == result.handedness) {
            // Duplicate suppression at sequence level
            return null
        }

        _history.addLast(result)
        while (_history.size > cfg.maxSequenceLength) _history.removeFirst()

        return findMatch(result.timestampMs)
    }

    fun reset() {
        _history.clear()
    }

    fun snapshot(): List<GestureResult> = history

    private fun prune(now: Long, timeoutMs: Long) {
        while (_history.isNotEmpty() && now - _history.first().timestampMs > timeoutMs) {
            _history.removeFirst()
        }
    }

    private fun findMatch(now: Long): SequenceMatch? {
        if (definitions.isEmpty() || _history.isEmpty()) return null
        val histTypes = _history.map { it.gesture }
        for (def in definitions) {
            val n = def.gestures.size
            if (n == 0 || histTypes.size < n) continue
            if (histTypes.takeLast(n) == def.gestures) {
                return SequenceMatch(def.id, def.name, def.gestures, now)
            }
        }
        return null
    }
}
