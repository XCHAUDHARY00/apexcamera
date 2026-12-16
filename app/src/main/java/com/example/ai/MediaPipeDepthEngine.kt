package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import com.example.model.HistogramData
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.exp

data class DepthMaskFrame(
    val buffer: ByteBuffer,
    val width: Int,
    val height: Int
)

class MediaPipeDepthEngine(private val context: Context) {

    companion object {
        private const val TAG = "MediaPipeDepthEngine"
        private const val MODEL_ASSET = "selfie_segmenter.tflite"
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val isBusy = AtomicBoolean(false)
    private val initStarted = AtomicBoolean(false)
    private var segmenter: ImageSegmenter? = null

    @Volatile
    var isGpuDelegateActive: Boolean = false
        private set

    fun ensureInitialized() {
        if (initStarted.compareAndSet(false, true)) {
            executor.execute { initializeSegmenter() }
        }
    }

    private fun isEmulatorEnvironment(): Boolean {
        val fp = Build.FINGERPRINT.lowercase()
        val model = Build.MODEL.lowercase()
        val hw = Build.HARDWARE.lowercase()
        val prod = Build.PRODUCT.lowercase()
        return fp.contains("generic") ||
            fp.contains("emulator") ||
            model.contains("emulator") ||
            model.contains("sdk") ||
            hw.contains("ranchu") ||
            hw.contains("goldfish") ||
            prod.contains("sdk") ||
            prod.contains("emulator")
    }

    private fun initializeSegmenter() {
        // On emulator/EGL_emulation, avoid creating a secondary TFLite GPU EGL context that triggers
        // EGL_BAD_ATTRIBUTE (0x32c0) and use CPU delegate directly; use GPU Delegate on physical devices.
        if (!isEmulatorEnvironment()) {
            try {
                val baseOptions = BaseOptions.builder()
                    .setModelAssetPath(MODEL_ASSET)
                    .setDelegate(Delegate.GPU)
                    .build()
                val options = ImageSegmenter.ImageSegmenterOptions.builder()
                    .setBaseOptions(baseOptions)
                    .setRunningMode(RunningMode.IMAGE)
                    .setOutputConfidenceMasks(true)
                    .build()
                segmenter = ImageSegmenter.createFromOptions(context, options)
                isGpuDelegateActive = true
                Log.i(TAG, "MediaPipe ImageSegmenter initialized with GPU Delegate")
                return
            } catch (t: Throwable) {
                Log.w(TAG, "MediaPipe GPU delegate unavailable, falling back to CPU: ${t.message}")
            }
        }

        // Fallback: CPU Delegate
        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(MODEL_ASSET)
                .setDelegate(Delegate.CPU)
                .build()
            val options = ImageSegmenter.ImageSegmenterOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setOutputConfidenceMasks(true)
                .build()
            segmenter = ImageSegmenter.createFromOptions(context, options)
            isGpuDelegateActive = false
            Log.i(TAG, "MediaPipe ImageSegmenter initialized with CPU Delegate")
        } catch (t: Throwable) {
            Log.w(TAG, "MediaPipe ImageSegmenter disabled, using analytical saliency mask: ${t.message}")
            segmenter = null
        }
    }

    fun processFrameAsync(
        bitmap: Bitmap,
        computeDepthMask: Boolean,
        computeHistogram: Boolean,
        focusX: Float,
        focusY: Float,
        onDepthMask: (DepthMaskFrame) -> Unit,
        onHistogram: (HistogramData) -> Unit
    ) {
        if (computeDepthMask) {
            ensureInitialized()
        }
        if (!isBusy.compareAndSet(false, true)) {
            bitmap.recycle()
            return
        }
        executor.execute {
            try {
                if (computeHistogram) {
                    onHistogram(computeRgbHistogram(bitmap))
                }
                if (computeDepthMask) {
                    val maskFrame = runSegmentation(bitmap, focusX, focusY)
                    onDepthMask(maskFrame)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Depth/histogram frame error: ${t.message}")
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
                isBusy.set(false)
            }
        }
    }

    private fun runSegmentation(bitmap: Bitmap, focusX: Float, focusY: Float): DepthMaskFrame {
        val activeSegmenter = segmenter
        if (activeSegmenter != null) {
            val argb = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
            val mpImage = BitmapImageBuilder(argb).build()
            val result = activeSegmenter.segment(mpImage)
            val masksOpt = result.confidenceMasks()
            if (masksOpt.isPresent && masksOpt.get().isNotEmpty()) {
                val masks = masksOpt.get()
                val maskImage = if (masks.size > 1) masks[1] else masks[0]
                val w = maskImage.width
                val h = maskImage.height
                val floatBuf = ByteBufferExtractor.extract(maskImage).asFloatBuffer()
                val byteBuf = ByteBuffer.allocateDirect(w * h).order(ByteOrder.nativeOrder())
                for (i in 0 until w * h) {
                    val v = (floatBuf.get(i).coerceIn(0f, 1f) * 255f).toInt().toByte()
                    byteBuf.put(i, v)
                }
                byteBuf.position(0)
                if (argb !== bitmap) argb.recycle()
                return DepthMaskFrame(byteBuf, w, h)
            }
            if (argb !== bitmap) argb.recycle()
        }

        // Analytical fallback depth mask centered around tap-to-track focus point
        val w = bitmap.width
        val h = bitmap.height
        val byteBuf = ByteBuffer.allocateDirect(w * h).order(ByteOrder.nativeOrder())
        for (y in 0 until h) {
            val ny = y.toFloat() / h
            for (x in 0 until w) {
                val nx = x.toFloat() / w
                val dx = nx - focusX
                val dy = (ny - focusY) * 1.25f
                val distSq = dx * dx + dy * dy
                val conf = exp(-distSq / 0.08f).coerceIn(0f, 1f)
                byteBuf.put((conf * 255f).toInt().toByte())
            }
        }
        byteBuf.position(0)
        return DepthMaskFrame(byteBuf, w, h)
    }

    private fun computeRgbHistogram(bitmap: Bitmap): HistogramData {
        val bins = 32
        val rCounts = IntArray(bins)
        val gCounts = IntArray(bins)
        val bCounts = IntArray(bins)
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        for (px in pixels) {
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            rCounts[(r * bins / 256).coerceIn(0, bins - 1)]++
            gCounts[(g * bins / 256).coerceIn(0, bins - 1)]++
            bCounts[(b * bins / 256).coerceIn(0, bins - 1)]++
        }

        val maxCount = maxOf(
            rCounts.maxOrNull() ?: 1,
            gCounts.maxOrNull() ?: 1,
            bCounts.maxOrNull() ?: 1
        ).coerceAtLeast(1).toFloat()

        return HistogramData(
            redBins = rCounts.map { (it / maxCount).coerceIn(0f, 1f) },
            greenBins = gCounts.map { (it / maxCount).coerceIn(0f, 1f) },
            blueBins = bCounts.map { (it / maxCount).coerceIn(0f, 1f) }
        )
    }

    fun close() {
        executor.execute {
            runCatching { segmenter?.close() }
            segmenter = null
        }
        executor.shutdown()
    }
}
