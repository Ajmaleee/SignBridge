package com.signbridge.gesture.data

import android.content.Context
import android.util.Base64
import android.util.Log
import com.signbridge.gesture.config.SequenceDefinition
import com.signbridge.gesture.config.SequencePresets
import com.signbridge.gesture.domain.CustomGesture
import com.signbridge.gesture.domain.Library
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer

/**
 * Stores the user's trained gestures and sequences as one small JSON file.
 * Landmark samples are packed as Base64 float arrays to keep the file compact.
 */
class LibraryRepository(context: Context) {

    private val file = File(context.applicationContext.filesDir, "library.json")

    fun load(): Library {
        if (!file.exists()) return Library(emptyList(), SequencePresets.defaults)
        return try {
            val root = JSONObject(file.readText())
            val gestures = ArrayList<CustomGesture>()
            val gArr = root.optJSONArray("gestures") ?: JSONArray()
            for (i in 0 until gArr.length()) {
                val o = gArr.getJSONObject(i)
                gestures.add(
                    CustomGesture(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        phrase = o.optString("phrase", ""),
                        twoHand = o.optBoolean("twoHand", false),
                        samples = decode(o.optString("data", ""), o.optInt("dim", 0))
                    )
                )
            }
            val sequences = ArrayList<SequenceDefinition>()
            val sArr = root.optJSONArray("sequences") ?: JSONArray()
            for (i in 0 until sArr.length()) {
                val o = sArr.getJSONObject(i)
                val steps = ArrayList<String>()
                val st = o.optJSONArray("steps") ?: JSONArray()
                for (j in 0 until st.length()) steps.add(st.getString(j))
                sequences.add(SequenceDefinition(o.getString("id"), o.getString("name"), steps, o.optString("phrase", "")))
            }
            Library(gestures, sequences)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to read library, starting with defaults", t)
            Library(emptyList(), SequencePresets.defaults)
        }
    }

    @Synchronized
    fun save(library: Library) {
        try {
            val root = JSONObject()
            val gArr = JSONArray()
            for (g in library.gestures) {
                gArr.put(
                    JSONObject()
                        .put("id", g.id)
                        .put("name", g.name)
                        .put("phrase", g.phrase)
                        .put("twoHand", g.twoHand)
                        .put("dim", g.samples.firstOrNull()?.size ?: 0)
                        .put("data", encode(g.samples))
                )
            }
            val sArr = JSONArray()
            for (s in library.sequences) {
                sArr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("name", s.name)
                        .put("phrase", s.phrase)
                        .put("steps", JSONArray(s.gestures))
                )
            }
            root.put("gestures", gArr).put("sequences", sArr)
            val tmp = File(file.parentFile, "library.json.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString())
                tmp.delete()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to save library", t)
        }
    }

    private fun encode(samples: List<FloatArray>): String {
        if (samples.isEmpty()) return ""
        val dim = samples[0].size
        val buf = ByteBuffer.allocate(samples.size * dim * 4)
        for (s in samples) for (v in s) buf.putFloat(v)
        return Base64.encodeToString(buf.array(), Base64.NO_WRAP)
    }

    private fun decode(data: String, dim: Int): List<FloatArray> {
        if (data.isEmpty() || dim <= 0) return emptyList()
        val bytes = Base64.decode(data, Base64.NO_WRAP)
        val buf = ByteBuffer.wrap(bytes)
        val count = bytes.size / (dim * 4)
        val out = ArrayList<FloatArray>(count)
        repeat(count) {
            val arr = FloatArray(dim)
            for (i in 0 until dim) arr[i] = buf.getFloat()
            out.add(arr)
        }
        return out
    }

    private companion object {
        const val TAG = "LibraryRepository"
    }
}
