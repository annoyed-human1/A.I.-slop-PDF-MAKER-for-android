package com.example.engine

import android.graphics.Bitmap
import android.util.Log
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * OpenCV 4.12.0 curved & folded textbook-page dewarping engine inspired by Rebook (MIT, phulin/rebook).
 *
 * Pipeline:
 *  1. Adaptive thresholding isolates dark ink strokes even under spine shadows
 *  2. Horizontal morphological dilation fuses characters into continuous curved text-line bands
 *  3. Contour filtering + 16-bin centroid sampling traces line baselines
 *  4. Core.solve(..., DECOMP_SVD) fits quadratic curves y = ax^2 + bx + c
 *  5. Robust median curvature + vertical linear trend builds a full-res remap table
 *     and applies Imgproc.remap(..., INTER_CUBIC, BORDER_REPLICATE).
 *
 * Passes flat pages or low-text pages through untouched to preserve sharpness.
 */
object BookDewarpEngine {

    private const val TAG = "BookDewarpEngine"
    private const val WORK_MAX_DIM = 820

    private data class FittedLine(
        val yMid: Double,
        val a: Double,
        val b: Double,
    )

    fun dewarpBookPage(source: Bitmap): Bitmap {
        if (source.width < 180 || source.height < 180) return source
        if (!OpenCvFallbackDetector.ensureInitialized()) return source

        val srcRgba = Mat()
        val dstRgba = Mat()
        val work = Mat()
        val gray = Mat()
        val inkMask = Mat()
        val dilated = Mat()
        val hierarchy = Mat()
        val mapX = Mat()
        val mapY = Mat()
        val contours = ArrayList<MatOfPoint>()
        var kernel: Mat? = null

        try {
            Utils.bitmapToMat(source, srcRgba)
            val fullW = srcRgba.cols()
            val fullH = srcRgba.rows()

            val scale = min(1.0, WORK_MAX_DIM.toDouble() / max(fullW, fullH).toDouble())
            val w = (fullW * scale).roundToInt().coerceAtLeast(96)
            val h = (fullH * scale).roundToInt().coerceAtLeast(96)
            if (scale < 0.999) {
                Imgproc.resize(srcRgba, work, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            } else {
                srcRgba.copyTo(work)
            }

            Imgproc.cvtColor(work, gray, Imgproc.COLOR_RGBA2GRAY)

            // 1. Adaptive threshold isolates ink regardless of spine shadow gradient
            Imgproc.adaptiveThreshold(
                gray,
                inkMask,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY_INV,
                25,
                12.0,
            )

            // 2. Horizontal dilation fuses words/characters into curved text-line bands
            val kernW = (w * 0.032).roundToInt().coerceIn(13, 33)
            kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(kernW.toDouble(), 3.0))
            Imgproc.dilate(inkMask, dilated, kernel)

            // 3. Extract line contours and fit 16-bin centroid baselines
            Imgproc.findContours(dilated, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

            val inkBytes = ByteArray(w * h)
            inkMask.get(0, 0, inkBytes)

            val minLineW = (w * 0.28).roundToInt()
            val maxLineH = (h * 0.095).roundToInt()
            val bins = 16
            val fittedLines = ArrayList<FittedLine>()

            for (contour in contours) {
                val rect = Imgproc.boundingRect(contour)
                if (rect.width < minLineW || rect.height < 5 || rect.height > maxLineH) continue
                if (rect.x < 4 || rect.y < 4 || rect.x + rect.width > w - 4 || rect.y + rect.height > h - 4) continue

                val xs = ArrayList<Double>(bins)
                val ys = ArrayList<Double>(bins)
                val stripW = (rect.width.toDouble() / bins).coerceAtLeast(4.0)
                val yEnd = (rect.y + rect.height).coerceAtMost(h)

                for (bIdx in 0 until bins) {
                    val sx0 = (rect.x + bIdx * stripW).roundToInt().coerceIn(rect.x, rect.x + rect.width - 1)
                    val sx1 = (rect.x + (bIdx + 1) * stripW).roundToInt().coerceIn(sx0 + 1, min(w, rect.x + rect.width))
                    var sumY = 0.0
                    var count = 0
                    for (py in rect.y until yEnd) {
                        val row = py * w
                        for (px in sx0 until sx1) {
                            if (inkBytes[row + px].toInt() != 0) {
                                sumY += py
                                count++
                            }
                        }
                    }
                    if (count >= 4) {
                        xs.add(((sx0 + sx1) * 0.5) / w.toDouble() - 0.5)
                        ys.add(sumY / count)
                    }
                }

                if (xs.size < 6) continue
                val coeffs = fitQuadraticSvd(xs, ys) ?: continue
                val (a, b, c) = coeffs
                // Reject extreme outliers from tables/diagrams
                if (abs(a * 0.25) > h * 0.08) continue
                fittedLines.add(FittedLine(yMid = c, a = a, b = b))
            }

            if (fittedLines.size < 3) return source

            val medA = median(fittedLines.map { it.a })
            val medB = median(fittedLines.map { it.b })
            // Flat page pass-through: keep original crisp scan untouched
            if (abs(medA * 0.25) + abs(medB * 0.5) < h * 0.005) return source

            val inliers = fittedLines.filter {
                abs(it.a - medA) < h * 0.14 && abs(it.b - medB) < h * 0.14
            }
            if (inliers.size < 3) return source

            val (aSlope, aBase) = fitLinear(inliers.map { it.yMid / h }, inliers.map { it.a }, medA)
            val (bSlope, bBase) = fitLinear(inliers.map { it.yMid / h }, inliers.map { it.b }, medB)

            // 4. Build full-resolution cubic remap grid straightening curved lines
            mapX.create(fullH, fullW, CvType.CV_32FC1)
            mapY.create(fullH, fullW, CvType.CV_32FC1)
            val mapXData = FloatArray(fullW * fullH)
            val mapYData = FloatArray(fullW * fullH)

            val scaleY = fullH.toDouble() / h.toDouble()
            val maxYIdx = (fullH - 1).toFloat()
            val normX = DoubleArray(fullW) { x -> x.toDouble() / fullW.toDouble() - 0.5 }
            val normX2 = DoubleArray(fullW) { x -> normX[x] * normX[x] }

            for (y in 0 until fullH) {
                val yn = y.toDouble() / fullH.toDouble()
                val aAtY = aBase + aSlope * yn
                val bAtY = bBase + bSlope * yn
                val meanShift = aAtY * (1.0 / 12.0)
                val rowOff = y * fullW
                for (x in 0 until fullW) {
                    val deltaWork = aAtY * normX2[x] + bAtY * normX[x] - meanShift
                    mapXData[rowOff + x] = x.toFloat()
                    mapYData[rowOff + x] = (y + deltaWork * scaleY).toFloat().coerceIn(0f, maxYIdx)
                }
            }

            mapX.put(0, 0, mapXData)
            mapY.put(0, 0, mapYData)

            Imgproc.remap(
                srcRgba,
                dstRgba,
                mapX,
                mapY,
                Imgproc.INTER_CUBIC,
                Core.BORDER_REPLICATE,
                Scalar.all(255.0),
            )

            val output = Bitmap.createBitmap(fullW, fullH, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(dstRgba, output)
            return output
        } catch (t: Throwable) {
            Log.w(TAG, "OpenCV book dewarp skipped: ${t.message}")
            return source
        } finally {
            contours.forEach { it.release() }
            kernel?.release()
            srcRgba.release()
            dstRgba.release()
            work.release()
            gray.release()
            inkMask.release()
            dilated.release()
            hierarchy.release()
            mapX.release()
            mapY.release()
        }
    }

    /**
     * Fits y = a*x^2 + b*x + c using OpenCV SVD decomposition (numerically stable for bent baselines).
     */
    private fun fitQuadraticSvd(xs: List<Double>, ys: List<Double>): Triple<Double, Double, Double>? {
        val n = xs.size
        if (n < 4) return null
        val matA = Mat(n, 3, CvType.CV_64FC1)
        val matB = Mat(n, 1, CvType.CV_64FC1)
        val sol = Mat()
        try {
            val aData = DoubleArray(n * 3)
            val bData = DoubleArray(n)
            for (i in 0 until n) {
                val x = xs[i]
                aData[i * 3] = x * x
                aData[i * 3 + 1] = x
                aData[i * 3 + 2] = 1.0
                bData[i] = ys[i]
            }
            matA.put(0, 0, *aData)
            matB.put(0, 0, *bData)
            if (!Core.solve(matA, matB, sol, Core.DECOMP_SVD)) return null
            val a = sol.get(0, 0)?.firstOrNull() ?: return null
            val b = sol.get(1, 0)?.firstOrNull() ?: return null
            val c = sol.get(2, 0)?.firstOrNull() ?: return null
            return if (a.isFinite() && b.isFinite() && c.isFinite()) Triple(a, b, c) else null
        } finally {
            matA.release()
            matB.release()
            sol.release()
        }
    }

    private fun fitLinear(xs: List<Double>, ys: List<Double>, fallback: Double): Pair<Double, Double> {
        if (xs.size < 4) return 0.0 to fallback
        val mx = xs.average()
        val my = ys.average()
        var num = 0.0
        var den = 0.0
        for (i in xs.indices) {
            val dx = xs[i] - mx
            num += dx * (ys[i] - my)
            den += dx * dx
        }
        if (den < 1e-4) return 0.0 to my
        val limit = abs(fallback) * 2.5 + 15.0
        val slope = (num / den).coerceIn(-limit, limit)
        return slope to (my - slope * mx)
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) * 0.5 else sorted[mid]
    }
}
