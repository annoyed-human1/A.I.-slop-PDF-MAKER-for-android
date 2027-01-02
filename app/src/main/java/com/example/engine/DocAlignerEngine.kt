package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * On-device DocAligner LCNet-100 neural document corner detector (Apache-2.0, DocsaidLab).
 *
 * Uses Google AI Edge LiteRT 2.3.2 CompiledModel API on CPU with pre-allocated reusable
 * input/output buffers:
 *  - Input : [1, 256, 256, 3] FLOAT32, BGR, normalized 0..1, whole frame stretched
 *  - Output: [1, 128, 128, 4] FLOAT32 heatmaps (TL, TR, BR, BL)
 */
class DocAlignerEngine private constructor(
    private val model: CompiledModel,
    private val inputBuffers: List<TensorBuffer>,
    private val outputBuffers: List<TensorBuffer>,
) {
    private val lock = Any()
    private val inputFloatBuffer = FloatArray(INPUT_SIZE * INPUT_SIZE * 3)
    private val argbPixels = IntArray(INPUT_SIZE * INPUT_SIZE)

    /**
     * Detects 4 document corners from an upright ARGB [Bitmap] representing the full
     * visible viewport frame (stretched to 256x256, BGR 0..1).
     */
    fun detect(uprightBitmap: Bitmap): QuadMath.DetectionResult? {
        synchronized(lock) {
            return runCatching {
                val scaled = if (uprightBitmap.width != INPUT_SIZE || uprightBitmap.height != INPUT_SIZE) {
                    Bitmap.createScaledBitmap(uprightBitmap, INPUT_SIZE, INPUT_SIZE, true)
                } else {
                    uprightBitmap
                }
                try {
                    scaled.getPixels(argbPixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
                } finally {
                    if (scaled !== uprightBitmap) scaled.recycle()
                }

                var outIdx = 0
                for (i in argbPixels.indices) {
                    val p = argbPixels[i]
                    // DocAligner LCNet-100 expects BGR channel order in [0, 1]
                    inputFloatBuffer[outIdx++] = (p and 0xFF) * INV_255
                    inputFloatBuffer[outIdx++] = ((p shr 8) and 0xFF) * INV_255
                    inputFloatBuffer[outIdx++] = ((p shr 16) and 0xFF) * INV_255
                }

                inputBuffers[0].writeFloat(inputFloatBuffer)
                model.run(inputBuffers, outputBuffers)
                val heatmaps = outputBuffers[0].readFloat()
                QuadMath.decodeHeatmaps(heatmaps)
            }.onFailure { err ->
                Log.w(TAG, "DocAligner inference error: ${err.message}")
            }.getOrNull()
        }
    }

    /**
     * Detects corners directly from an RGBA_8888 [ByteBuffer] (from CameraX ImageAnalysis),
     * applying [cropRect] (from shared ViewPort) and [rotationDegrees] before stretching
     * to 256x256 BGR.
     */
    fun detectFromRgbaBuffer(
        rgbaBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        cropLeft: Int,
        cropTop: Int,
        cropRight: Int,
        cropBottom: Int,
        rotationDegrees: Int,
    ): QuadMath.DetectionResult? {
        synchronized(lock) {
            return runCatching {
                val safeL = cropLeft.coerceIn(0, width - 1)
                val safeT = cropTop.coerceIn(0, height - 1)
                val safeR = cropRight.coerceIn(safeL + 1, width)
                val safeB = cropBottom.coerceIn(safeT + 1, height)
                val cropW = (safeR - safeL).coerceAtLeast(1)
                val cropH = (safeB - safeT).coerceAtLeast(1)

                rgbaBuffer.rewind()
                val limit = rgbaBuffer.remaining()
                val rot = ((rotationDegrees % 360) + 360) % 360

                var outIdx = 0
                val halfStep = 0.25f / INPUT_SIZE
                val maxSrcX = safeR - 1
                val maxSrcY = safeB - 1
                for (dy in 0 until INPUT_SIZE) {
                    val v = (dy + 0.5f) / INPUT_SIZE
                    for (dx in 0 until INPUT_SIZE) {
                        val u = (dx + 0.5f) / INPUT_SIZE
                        var rSum = 0
                        var gSum = 0
                        var bSum = 0
                        var count = 0
                        for (syOff in -1..1 step 2) {
                            val vs = (v + syOff * halfStep).coerceIn(0f, 0.9999f)
                            for (sxOff in -1..1 step 2) {
                                val us = (u + sxOff * halfStep).coerceIn(0f, 0.9999f)
                                // Map upright normalized (us, vs) back into unrotated crop coordinates
                                val (cu, cv) = when (rot) {
                                    90 -> vs to (1f - us)
                                    180 -> (1f - us) to (1f - vs)
                                    270 -> (1f - vs) to us
                                    else -> us to vs
                                }
                                val sx = (safeL + (cu * cropW).toInt()).coerceIn(safeL, maxSrcX)
                                val sy = (safeT + (cv * cropH).toInt()).coerceIn(safeT, maxSrcY)
                                val offset = sy * rowStride + sx * pixelStride
                                if (offset + 2 < limit) {
                                    rSum += rgbaBuffer.get(offset).toInt() and 0xFF
                                    gSum += rgbaBuffer.get(offset + 1).toInt() and 0xFF
                                    bSum += rgbaBuffer.get(offset + 2).toInt() and 0xFF
                                    count++
                                }
                            }
                        }
                        if (count > 0) {
                            val inv = INV_255 / count
                            // BGR order, 0..1 normalized
                            inputFloatBuffer[outIdx++] = bSum * inv
                            inputFloatBuffer[outIdx++] = gSum * inv
                            inputFloatBuffer[outIdx++] = rSum * inv
                        } else {
                            inputFloatBuffer[outIdx++] = 0f
                            inputFloatBuffer[outIdx++] = 0f
                            inputFloatBuffer[outIdx++] = 0f
                        }
                    }
                }

                inputBuffers[0].writeFloat(inputFloatBuffer)
                model.run(inputBuffers, outputBuffers)
                val heatmaps = outputBuffers[0].readFloat()
                QuadMath.decodeHeatmaps(heatmaps)
            }.onFailure { err ->
                Log.w(TAG, "DocAligner RGBA frame error: ${err.message}")
            }.getOrNull()
        }
    }

    fun close() {
        synchronized(lock) {
            runCatching { inputBuffers.forEach { it.close() } }
            runCatching { outputBuffers.forEach { it.close() } }
            runCatching { model.close() }
        }
    }

    companion object {
        private const val TAG = "DocAlignerEngine"
        const val MODEL_ASSET_PATH = "models/docaligner_lcnet100.tflite"
        const val INPUT_SIZE = 256
        private const val INV_255 = 1f / 255f

        fun create(context: Context): DocAlignerEngine? {
            return runCatching {
                val options = CompiledModel.Options(Accelerator.CPU)
                val compiled = CompiledModel.create(
                    context.applicationContext.assets,
                    MODEL_ASSET_PATH,
                    options,
                )
                val inputs = compiled.createInputBuffers()
                val outputs = compiled.createOutputBuffers()
                if (inputs.isEmpty() || outputs.isEmpty()) {
                    inputs.forEach { it.close() }
                    outputs.forEach { it.close() }
                    compiled.close()
                    Log.e(TAG, "DocAligner model returned empty buffers")
                    null
                } else {
                    Log.i(TAG, "DocAligner LCNet-100 loaded via LiteRT CompiledModel (CPU)")
                    DocAlignerEngine(compiled, inputs, outputs)
                }
            }.onFailure { err ->
                Log.e(TAG, "Failed to load DocAligner model: ${err.message}")
            }.getOrNull()
        }

        @Suppress("unused")
        fun rotateBitmapIfNeeded(src: Bitmap, degrees: Int): Bitmap {
            val norm = ((degrees % 360) + 360) % 360
            if (norm == 0) return src
            val m = Matrix().apply { postRotate(norm.toFloat()) }
            return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        }
    }
}
