package com.signbridge.gesture.speech

import android.content.Context
import android.media.MediaPlayer
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Natural-sounding speech from ElevenLabs' FREE plan (10,000 credits/month, non-commercial).
 *
 *  - Uses the cheap "flash" model (0.5 credit per character).
 *  - Every phrase is cached on disk, so repeated gestures ("Peace", "Fist"...) cost nothing after
 *    the first time and also play instantly, even offline.
 *  - Newer requests cancel older ones (a "flush"), so audio never lags behind the gestures.
 *  - On any failure (offline, bad key, quota used up) it hands the text to [onFallback], which speaks
 *    it with the system voice.
 */
class HumanVoice(
    context: Context,
    private val onFallback: (text: String, flush: Boolean) -> Unit,
    private val onMessage: (String) -> Unit
) {
    data class VoiceInfo(val id: String, val name: String, val description: String, val male: Boolean)

    private class Job(
        val text: String,
        val epoch: Int,
        val flush: Boolean,
        val apiKey: String,
        val voiceId: String,
        val volume: Float,
        val speed: Float
    )

    private class HttpError(val code: Int, val body: String) : IOException("HTTP $code")

    private val cacheDir = File(context.applicationContext.cacheDir, "tts").apply { mkdirs() }
    private val epoch = AtomicInteger(0)
    private val queue = LinkedBlockingQueue<Job>()
    private val running = AtomicBoolean(true)
    private val playLock = Any()
    private var player: MediaPlayer? = null
    private var playLatch: CountDownLatch? = null
    private var lastMessageAt = 0L

    private val worker = Thread({ loop() }, "human-voice").apply {
        isDaemon = true
        start()
    }

    init {
        pruneCache()
    }

    fun speak(text: String, flush: Boolean, apiKey: String, voiceId: String, volume: Float, speed: Float) {
        val clean = text.trim().take(MAX_CHARS)
        if (clean.isEmpty()) return
        if (flush) {
            epoch.incrementAndGet()
            queue.clear()
            stopPlayback()
        }
        queue.put(Job(clean, epoch.get(), flush, apiKey, voiceId, volume, speed))
    }

    fun stop() {
        epoch.incrementAndGet()
        queue.clear()
        stopPlayback()
    }

    fun shutdown() {
        running.set(false)
        stop()
        worker.interrupt()
    }

    // ------------------------------------------------------------------ worker

    private fun loop() {
        while (running.get()) {
            val job = try {
                queue.take()
            } catch (e: InterruptedException) {
                break
            }
            if (job.epoch != epoch.get()) continue
            try {
                val file = audioFor(job)
                if (job.epoch != epoch.get()) continue
                play(file, job)
            } catch (e: Exception) {
                Log.w(TAG, "Humanlike voice failed: ${e.message}")
                reportFailure(e)
                if (job.epoch == epoch.get()) onFallback(job.text, job.flush)
            }
        }
    }

    private fun audioFor(job: Job): File {
        val key = sha256("${job.voiceId}|$MODEL|${job.text}")
        val cached = File(cacheDir, "$key.mp3")
        if (cached.exists() && cached.length() > 0) {
            cached.setLastModified(System.currentTimeMillis())
            return cached
        }
        val url = URL("$BASE/text-to-speech/${job.voiceId}?output_format=mp3_44100_64")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 8000
            conn.readTimeout = 20000
            conn.doOutput = true
            conn.setRequestProperty("xi-api-key", job.apiKey)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "audio/mpeg")
            val body = JSONObject()
                .put("text", job.text)
                .put("model_id", MODEL)
                .put("voice_settings", JSONObject().put("stability", 0.5).put("similarity_boost", 0.75))
                .toString()
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                val err = try { conn.errorStream?.bufferedReader()?.readText().orEmpty() } catch (e: Exception) { "" }
                throw HttpError(code, err)
            }
            val tmp = File(cacheDir, "$key.part")
            conn.inputStream.use { input -> FileOutputStream(tmp).use { out -> input.copyTo(out) } }
            if (tmp.length() == 0L || !tmp.renameTo(cached)) {
                tmp.delete()
                throw IOException("Empty audio")
            }
            return cached
        } finally {
            conn.disconnect()
        }
    }

    private fun play(file: File, job: Job) {
        val latch = CountDownLatch(1)
        val mp = MediaPlayer()
        synchronized(playLock) {
            player = mp
            playLatch = latch
        }
        try {
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener { latch.countDown() }
            mp.setOnErrorListener { _, _, _ -> latch.countDown(); true }
            mp.prepare()
            mp.setVolume(job.volume, job.volume)
            if (job.epoch != epoch.get()) return
            mp.start()
            if (abs(job.speed - 1f) > 0.02f) {
                try {
                    mp.playbackParams = mp.playbackParams.setSpeed(job.speed)
                } catch (e: Exception) {
                    Log.w(TAG, "Playback speed not supported", e)
                }
            }
            latch.await(60, TimeUnit.SECONDS)
        } finally {
            synchronized(playLock) {
                if (player === mp) {
                    player = null
                    playLatch = null
                }
            }
            try { mp.release() } catch (e: Exception) { Log.w(TAG, "release failed", e) }
        }
    }

    private fun stopPlayback() {
        synchronized(playLock) {
            try { player?.stop() } catch (e: Exception) { /* not playing */ }
            playLatch?.countDown()
        }
    }

    // ------------------------------------------------------------------ voices list

    /** Loads the voices of this account (premade voices are available on the free plan). */
    fun fetchVoices(apiKey: String, callback: (voices: List<VoiceInfo>?, error: String?) -> Unit) {
        Thread({
            try {
                val conn = URL("$BASE/voices").openConnection() as HttpURLConnection
                try {
                    conn.connectTimeout = 8000
                    conn.readTimeout = 15000
                    conn.setRequestProperty("xi-api-key", apiKey)
                    val code = conn.responseCode
                    if (code != HttpURLConnection.HTTP_OK) {
                        val err = try { conn.errorStream?.bufferedReader()?.readText().orEmpty() } catch (e: Exception) { "" }
                        callback(null, describe(HttpError(code, err)))
                        return@Thread
                    }
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    val arr = json.optJSONArray("voices")
                    val list = ArrayList<VoiceInfo>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val labels = o.optJSONObject("labels")
                            val gender = labels?.optString("gender", "").orEmpty()
                            val parts = listOf(gender, labels?.optString("accent", "").orEmpty(),
                                labels?.optString("description", "").orEmpty()).filter { it.isNotBlank() }
                            list.add(VoiceInfo(o.getString("voice_id"), o.optString("name", "Voice"), parts.joinToString(", "), gender.equals("male", true)))
                        }
                    }
                    callback(list.sortedWith(compareByDescending<VoiceInfo> { it.male }.thenBy { it.name }), null)
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                callback(null, describe(e))
            }
        }, "human-voice-list").start()
    }

    // ------------------------------------------------------------------ helpers

    private fun reportFailure(e: Exception) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastMessageAt < MESSAGE_INTERVAL_MS) return
        lastMessageAt = now
        onMessage(describe(e) + " — using the system voice")
    }

    private fun describe(e: Exception): String {
        if (e is HttpError) {
            val body = e.body.lowercase()
            return when {
                e.code == 401 && body.contains("quota") -> "Free ElevenLabs credits used up for this month"
                e.code == 401 -> "ElevenLabs rejected the API key"
                e.code == 402 || e.code == 429 || body.contains("quota") -> "Free ElevenLabs credits used up or too many requests"
                e.code == 404 -> "ElevenLabs voice not found — pick a voice in Settings"
                e.code == 422 -> "ElevenLabs could not read that text"
                else -> "ElevenLabs error ${e.code}"
            }
        }
        if (e is IOException) return "No internet connection to ElevenLabs"
        return "Humanlike voice unavailable"
    }

    private fun pruneCache() {
        Thread({
            try {
                val files = cacheDir.listFiles()?.filter { it.isFile } ?: return@Thread
                var total = files.sumOf { it.length() }
                if (total <= MAX_CACHE_BYTES) return@Thread
                for (f in files.sortedBy { it.lastModified() }) {
                    if (total <= MAX_CACHE_BYTES * 3 / 4) break
                    total -= f.length()
                    f.delete()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cache prune failed", e)
            }
        }, "human-voice-prune").start()
    }

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "HumanVoice"
        private const val BASE = "https://api.elevenlabs.io/v1"
        private const val MODEL = "eleven_flash_v2_5"
        private const val MAX_CHARS = 400
        private const val MAX_CACHE_BYTES = 40L * 1024 * 1024
        private const val MESSAGE_INTERVAL_MS = 20_000L

        /** ElevenLabs premade voice "Adam": deep, male, American. Used until the user picks another. */
        const val DEFAULT_VOICE_ID = "pNInz6obpgDQGcFmaJgB"
        const val DEFAULT_VOICE_NAME = "Adam (deep male)"
    }
}
