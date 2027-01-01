package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.ImageProxy
import com.example.data.CropQuad
import java.nio.ByteBuffer

/**
 * Modular hybrid document detection coordinator:
 *  1. Primary Engine : DocAligner LCNet-100 (Apache-2.0, LiteRT 2.3.2 CompiledModel CPU)
 *     — excels on bent/folded/curled textbook pages, white-on-white paper, shadows, & fingers.
 *  2. Fallback Engine: OpenCV 4.12.0 multi-channel Canny + CLAHE + Otsu/Adaptive + HoughLinesP
 *     — kicks in automatically if DocAligner returns null or low confidence (< 0.35f).
 *
 * Zero cloud dependency, zero external Play Services delegate UI.
 */
object DocumentCornerDetector {

    private const val TAG = "DocumentCornerDetector"
    private const val PRIMARY_MIN_CONFIDENCE = 0.35f

    typealias DetectionResult = QuadMath.DetectionResult
    typealias TrackedState = QuadMath.TrackedState
    typealias CornerTracker = QuadMath.CornerTracker

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var docAligner: DocAlignerEngine? = null

    @Volatile
    private var modelInitAttempted: Boolean = false

    fun ensureInitialized(context: Context? = null): Boolean {
        if (context != null) {
            appContext = context.applicationContext
        }
        val cvReady = OpenCvFallbackDetector.ensureInitialized()
        val ctx = appContext
        if (ctx != null && !modelInitAttempted) {
            synchronized(this) {
                if (!modelInitAttempted) {
                    modelInitAttempted = true
                    docAligner = DocAlignerEngine.create(ctx)
                    Log.i(TAG, "Hybrid detector ready — DocAligner=${docAligner != null}, OpenCV=$cvReady")
                }
            }
        }
        return docAligner != null || cvReady
    }

    fun isNeuralEngineReady(): Boolean = docAligner != null

    fun isEngineReady(): Boolean = docAligner != null || OpenCvFallbackDetector.isReady()

    /**
     * Analyzes a live CameraX RGBA_8888 [ImageProxy] respecting the shared [ViewPort] cropRect
     * and rotationDegrees. Uses DocAligner first, then OpenCV fallback only when needed.
     */
    fun detectFromRgbaImageProxy(imageProxy: ImageProxy): DetectionResult? {
        ensureInitialized()
        val plane = imageProxy.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val crop = imageProxy.cropRect
        val rot = ((imageProxy.imageInfo.rotationDegrees % 360) + 360) % 360

        val primary = docAligner?.detectFromRgbaBuffer(
            rgbaBuffer = buffer,
            width = imageProxy.width,
            height = imageProxy.height,
            rowStride = plane.rowStride,
            pixelStride = plane.pixelStride,
            cropLeft = crop.left,
            cropTop = crop.top,
            cropRight = crop.right,
            cropBottom = crop.bottom,
            rotationDegrees = rot,
        )
        if (primary != null && primary.confidence >= PRIMARY_MIN_CONFIDENCE) {
            return primary
        }

        // Convert only the visible cropRect to a compact upright Bitmap for OpenCV fallback
        val fallbackBmp = rgbaBufferToCompactUprightBitmap(
            buffer = buffer,
            width = imageProxy.width,
            height = imageProxy.height,
            rowStride = plane.rowStride,
            pixelStride = plane.pixelStride,
            cropLeft = crop.left,
            cropTop = crop.top,
            cropRight = crop.right,
            cropBottom = crop.bottom,
            rotationDegrees = rot,
            maxDim = 420,
        ) ?: return primary

        return try {
            val cvResult = OpenCvFallbackDetector.detectFromBitmap(fallbackBmp)
            when {
                cvResult != null && (primary == null || cvResult.confidence > primary.confidence) -> cvResult
                else -> primary
            }
        } finally {
            fallbackBmp.recycle()
        }
    }

    /**
     * Re-detects corners on an upright high-resolution [Bitmap] (used right after photo capture
     * and by the Resize/Crop screen's Auto button).
     */
    fun detectFromBitmapWithConfidence(bitmap: Bitmap): DetectionResult? {
        ensureInitialized()
        val primary = docAligner?.detect(bitmap)
        if (primary != null && primary.confidence >= PRIMARY_MIN_CONFIDENCE) {
            return primary
        }
        val cvResult = OpenCvFallbackDetector.detectFromBitmap(bitmap)
        return when {
            cvResult != null && (primary == null || cvResult.confidence > primary.confidence) -> cvResult
            else -> primary
        }
    }

    fun detectFromBitmap(bitmap: Bitmap): CropQuad? =
        detectFromBitmapWithConfidence(bitmap)?.quad

    private fun rgbaBufferToCompactUprightBitmap(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        cropLeft: Int,
        cropTop: Int,
        cropRight: Int,
        cropBottom: Int,
        rotationDegrees: Int,
        maxDim: Int,
    ): Bitmap? {
        return runCatching {
            val safeL = cropLeft.coerceIn(0, width - 1)
            val safeT = cropTop.coerceIn(0, height - 1)
            val safeR = cropRight.coerceIn(safeL + 1, width)
            val safeB = cropBottom.coerceIn(safeT + 1, height)
            val cropW = (safeR - safeL).coerceAtLeast(1)
            val cropH = (safeB - safeT).coerceAtLeast(1)

            val scale = (maxDim.toFloat() / maxOf(cropW, cropH)).coerceAtMost(1f)
            val dstW = (cropW * scale).toInt().coerceAtLeast(48)
            val dstH = (cropH * scale).toInt().coerceAtLeast(48)

            buffer.rewind()
            val limit = buffer.remaining()
            val pixels = IntArray(dstW * dstH)

            var outIdx = 0
            for (dy in 0 until dstH) {
                val sy = (safeT + (dy * cropH) / dstH).coerceIn(safeT, safeB - 1)
                val rowOff = sy * rowStride
                for (dx in 0 until dstW) {
                    val sx = (safeL + (dx * cropW) / dstW).coerceIn(safeL, safeR - 1)
                    val off = rowOff + sx * pixelStride
                    if (off + 2 < limit) {
                        val r = buffer.get(off).toInt() and 0xFF
                        val g = buffer.get(off + 1).toInt() and 0xFF
                        val b = buffer.get(off + 2).toInt() and 0xFF
                        pixels[outIdx++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    } else {
                        pixels[outIdx++] = -0x1000000
                    }
                }
            }

            val raw = Bitmap.createBitmap(pixels, dstW, dstH, Bitmap.Config.ARGB_8888)
            if (rotationDegrees == 0) {
                raw
            } else {
                val m = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also {
                    if (it !== raw) raw.recycle()
                }
            }
        }.getOrNull()
    }
}
