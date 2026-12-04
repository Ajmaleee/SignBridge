package com.signbridge.gesture.camera

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.signbridge.gesture.recognition.HandLandmarkerEngine
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Converts CameraX frames to MPImage and forwards to MediaPipe.
 * Keeps only latest frame by CameraX strategy; this analyzer drops if engine busy.
 */
class CameraFrameAnalyzer(
    private val engine: HandLandmarkerEngine,
    private val isFrontCamera: () -> Boolean,
    private val onFps: (Float) -> Unit
) : ImageAnalysis.Analyzer {

    private val busy = AtomicBoolean(false)
    private var bitmapBuffer: Bitmap? = null
    private var rotatedBitmap: Bitmap? = null
    private val fpsWindow = FpsWindow()

    override fun analyze(imageProxy: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        onFps(fpsWindow.tick(now))

        if (!engine.isReady()) {
            imageProxy.close()
            return
        }
        if (!busy.compareAndSet(false, true)) {
            // Drop frame - never accumulate
            imageProxy.close()
            return
        }

        try {
            val bitmap = imageProxyToBitmap(imageProxy)
            val transformed = transformFrame(bitmap, imageProxy.cropRect, imageProxy.imageInfo.rotationDegrees, isFrontCamera())
            val mpImage = BitmapImageBuilder(transformed).build()
            val frameTimeMs = imageProxy.imageInfo.timestamp / 1_000_000L
            engine.detectAsync(mpImage, frameTimeMs)
        } catch (t: Throwable) {
            // Ensure we don't jam the pipeline
            android.util.Log.e(TAG, "Frame analysis failed", t)
        } finally {
            busy.set(false)
            imageProxy.close()
        }
    }

    private fun imageProxyToBitmap(imageProxy: ImageProxy): Bitmap {
        // Use RGBA_8888 output from CameraX where possible; fallback to YUV conversion.
        val plane = imageProxy.planes.firstOrNull()
        val width = imageProxy.width
        val height = imageProxy.height
        val bitmap = ensureBitmap(width, height)

        if (imageProxy.format == android.graphics.PixelFormat.RGBA_8888 && plane != null) {
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val rowBytes = width * pixelStride
            buffer.rewind()
            if (rowStride == rowBytes) {
                bitmap.copyPixelsFromBuffer(buffer)
            } else {
                val row = ByteArray(rowStride)
                val pixels = IntArray(width * height)
                var out = 0
                for (y in 0 until height) {
                    buffer.position(y * rowStride)
                    buffer.get(row, 0, minOf(rowStride, buffer.remaining()))
                    var xOff = 0
                    for (x in 0 until width) {
                        val r = row[xOff].toInt() and 0xFF
                        val g = row[xOff + 1].toInt() and 0xFF
                        val b = row[xOff + 2].toInt() and 0xFF
                        val a = row[xOff + 3].toInt() and 0xFF
                        pixels[out++] = (a shl 24) or (r shl 16) or (g shl 8) or b
                        xOff += pixelStride
                    }
                }
                bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            }
            return bitmap
        }

        // Fallback: convert YUV_420_888 to ARGB bitmap
        yuvToArgb(imageProxy, bitmap)
        return bitmap
    }

    private fun ensureBitmap(width: Int, height: Int): Bitmap {
        val existing = bitmapBuffer
        if (existing != null && existing.width == width && existing.height == height) return existing
        existing?.recycle()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmapBuffer = it }
    }

    /**
     * Crops to what CameraX's ViewPort says is visible in the preview, rotates the frame upright
     * and mirrors it for the front camera. This keeps landmark coordinates aligned 1:1 with
     * what the user sees on screen (portrait, landscape, any aspect ratio).
     */
    private fun transformFrame(source: Bitmap, cropRect: android.graphics.Rect?, rotationDegrees: Int, mirror: Boolean): Bitmap {
        var crop = cropRect
        if (crop == null || crop.width() <= 0 || crop.height() <= 0) {
            crop = android.graphics.Rect(0, 0, source.width, source.height)
        }
        val cw = crop.width()
        val ch = crop.height()
        val swap = rotationDegrees % 180 != 0
        val outW = if (swap) ch else cw
        val outH = if (swap) cw else ch

        val existing = rotatedBitmap
        val target = if (existing != null && existing.width == outW && existing.height == outH && !existing.isRecycled) {
            existing
        } else {
            existing?.recycle()
            Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).also { rotatedBitmap = it }
        }

        val matrix = Matrix()
        matrix.postTranslate(-(crop.left + crop.right) / 2f, -(crop.top + crop.bottom) / 2f)
        if (rotationDegrees != 0) matrix.postRotate(rotationDegrees.toFloat())
        if (mirror) matrix.postScale(-1f, 1f)
        matrix.postTranslate(outW / 2f, outH / 2f)

        val canvas = android.graphics.Canvas(target)
        canvas.drawColor(android.graphics.Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        canvas.drawBitmap(source, matrix, null)
        return target
    }

    private fun yuvToArgb(imageProxy: ImageProxy, out: Bitmap) {
        val yPlane = imageProxy.planes[0]
        val uPlane = imageProxy.planes[1]
        val vPlane = imageProxy.planes[2]

        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride

        val yRowStride = yPlane.rowStride
        val uvRowStride = uPlane.rowStride
        val uvPixelStride = uPlane.pixelStride

        val width = imageProxy.width
        val height = imageProxy.height
        val argb = IntArray(width * height)

        var outIndex = 0
        for (y in 0 until height) {
            val yRow = yRowStride * y
            val uvRow = uvRowStride * (y / 2)
            for (x in 0 until width) {
                val yVal = (yBuffer.getSafe(yRow + x).toInt() and 0xFF)
                val uIndex = uvRow + (x / 2) * uvPixelStride
                val vIndex = vRowStride * (y / 2) + (x / 2) * vPixelStride
                val uVal = (uBuffer.getSafe(uIndex).toInt() and 0xFF) - 128
                val vVal = (vBuffer.getSafe(vIndex).toInt() and 0xFF) - 128

                var r = yVal + (1.370705f * vVal).toInt()
                var g = yVal - (0.698001f * vVal).toInt() - (0.337633f * uVal).toInt()
                var b = yVal + (1.732446f * uVal).toInt()
                r = r.coerceIn(0, 255)
                g = g.coerceIn(0, 255)
                b = b.coerceIn(0, 255)
                argb[outIndex++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        out.setPixels(argb, 0, width, 0, 0, width, height)
    }

    private fun ByteBuffer.getSafe(index: Int): Byte {
        return if (index >= 0 && index < limit()) get(index) else 0
    }

    fun close() {
        bitmapBuffer?.recycle(); bitmapBuffer = null
        rotatedBitmap?.recycle(); rotatedBitmap = null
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
        private const val TAG = "CameraFrameAnalyzer"
    }
}
