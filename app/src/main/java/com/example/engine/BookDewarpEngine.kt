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
 * Curved & folded book-page dewarping engine inspired by Rebook (MIT License, phulin/rebook).
 *
 * Detects arched text-line baselines using OpenCV morphological horizontal dilation +
 * strip-sampled median centroids, fits smooth quadratic polynomials to each line, and
 * vertically straightens the page via cubic [Imgproc.remap].
 *
 * Runs 100% locally on-device with safe pass-through if a page is already flat or lacks
 * sufficient printed text lines.
 */
object BookDewarpEngine {

    private const val TAG = "BookDewarpEngine"
    private const val WORK_MAX_DIM = 820

    private data class FittedLine(
        val yMid: Double,
        val a: Double, // curvature coefficient (x^2)
        val b: Double, // slope coefficient (x)
        val c: Double, // intercept
        val bowPx: Double,
    )

    fun dewarpBookPage(source: Bitmap): Bitmap {
        if (!OpenCvFallbackDetector.ensureInitialized()) return source
        if (source.width < 180 || source.height < 180) return source

        val srcRgba = Mat()
        val work = Mat()
        val gray = Mat()
        val binary = Mat()
        val dilated = Mat()
        val mapX = Mat()
        val mapY = Mat()
        val dstRgba = Mat()
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()

        return try {
            Utils.bitmapToMat(source, srcRgba)
            val fullW = srcRgba.cols()
            val fullH = srcRgba.rows()
            val scale = min(1.0, WORK_MAX_DIM.toDouble() / max(fullW, fullH).toDouble())
            val w = (fullW * scale).roundToInt().coerceAtLeast(64)
            val h = (fullH * scale).roundToInt().coerceAtLeast(64)

            if (scale < 0.99) {
                Imgproc.resize(srcRgba, work, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            } else {
                srcRgba.copyTo(work)
            }

            Imgproc.cvtColor(work, gray, Imgproc.COLOR_RGBA2GRAY)
            // Inverse adaptive threshold highlights dark ink strokes cleanly despite spine shadows
            Imgproc.adaptiveThreshold(
                gray,
                binary,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY_INV,
                25,
                12.0,
            )

            // Fuse nearby characters horizontally into continuous curved text-line bands
            val kernW = (w * 0.032).roundToInt().coerceIn(13, 33)
            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(kernW.toDouble(), 3.0))
            try {
                Imgproc.dilate(binary, dilated, kernel)
            } finally {
                kernel.release()
            }

            Imgproc.findContours(dilated, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

            val fittedLines = ArrayList<FittedLine>()
            val minLineWidth = w * 0.30
            val maxLineHeight = h * 0.085
            val minLineHeight = 5.0
            val bins = 16

            for (contour in contours) {
                val rect = Imgproc.boundingRect(contour)
                if (rect.width < minLineWidth) continue
                if (rect.height < minLineHeight || rect.height > maxLineHeight) continue
                if (rect.x < 4 || rect.y < 4 || rect.x + rect.width > w - 4 || rect.y + rect.height > h - 4) continue

                // Sample vertical center of dark ink pixels across horizontal strips inside the bounding box
                val xs = ArrayList<Double>(bins)
                val ys = ArrayList<Double>(bins)
                val stripW = (rect.width.toDouble() / bins).coerceAtLeast(4.0)

                for (bIdx in 0 until bins) {
                    val sx0 = (rect.x + bIdx * stripW).roundToInt().coerceIn(rect.x, rect.x + rect.width - 1)
                    val sx1 = (rect.x + (bIdx + 1) * stripW).roundToInt().coerceIn(sx0 + 1, rect.x + rect.width)
                    var sumY = 0.0
                    var count = 0
                    for (py in rect.y until (rect.y + rect.height)) {
                        for (px in sx0 until sx1) {
                            if ((binary.get(py, px)?.get(0) ?: 0.0) > 127.0) {
                                sumY += py
                                count++
                            }
                        }
                    }
                    if (count >= 4) {
                        xs.add(((sx0 + sx1) * 0.5) / w.toDouble() - 0.5) // normalized [-0.5, 0.5]
                        ys.add(sumY / count)
                    }
                }

                if (xs.size < 6) continue
                val coeffs = fitQuadratic(xs, ys) ?: continue
                val (a, b, c) = coeffs
                // Evaluate bow magnitude over the text line width (skip wildly bent artifacts / diagrams)
                val bowPx = abs(a * 0.25) // max deviation of a*x^2 over [-0.5, 0.5]
                if (bowPx > h * 0.075) continue
                fittedLines.add(
                    FittedLine(
                        yMid = c,
                        a = a,
                        b = b,
                        c = c,
                        bowPx = bowPx,
                    )
                )
            }

            if (fittedLines.size < 3) return source

            // Sort & compute robust median curvature + slope field to ignore outlier graphics
            val medA = median(fittedLines.map { it.a })
            val medB = median(fittedLines.map { it.b })
            val maxResidualBow = abs(medA * 0.25) + abs(medB * 0.5)
            // Already flat page — skip unnecessary resampling so crispness stays untouched!
            if (maxResidualBow < h * 0.0045) return source

            val inliers = fittedLines.filter {
                abs(it.a - medA) < h * 0.14 && abs(it.b - medB) < h * 0.14
            }
            if (inliers.size < 3) return source

            // Linear regression of curvature (a) & slope (b) as a function of vertical position y
            // handles pages where spine curl is stronger near top or bottom!
            val (aSlope, aBase) = fitLinear(inliers.map { it.yMid / h }, inliers.map { it.a }, fallback = medA)
            val (bSlope, bBase) = fitLinear(inliers.map { it.yMid / h }, inliers.map { it.b }, fallback = medB)

            // Build full-resolution remap grids directly using normalized curvature equations
            mapX.create(fullH, fullW, CvType.CV_32FC1)
            mapY.create(fullH, fullW, CvType.CV_32FC1)

            val scaleY = fullH.toFloat() / h.toFloat()
            val rowX = FloatArray(fullW)
            val rowY = FloatArray(fullW)
            for (x in 0 until fullW) rowX[x] = x.toFloat()

            // Precompute normalized horizontal x in [-0.5, 0.5]
            val normX = DoubleArray(fullW) { x -> x.toDouble() / fullW.toDouble() - 0.5 }
            val normX2 = DoubleArray(fullW) { x -> normX[x] * normX[x] }

            for (y in 0 until fullH) {
                val yn = y.toDouble() / fullH.toDouble()
                val aAtY = (aBase + aSlope * yn)
                val bAtY = (bBase + bSlope * yn)
                val meanShift = aAtY * (1.0 / 12.0) // E[x^2] over [-0.5, 0.5] keeps text centered
                for (x in 0 until fullW) {
                    val deltaWorkPx = (aAtY * normX2[x] + bAtY * normX[x] - meanShift)
                    val srcY = (y + deltaWorkPx * scaleY).toFloat().coerceIn(0f, (fullH - 1).toFloat())
                    rowY[x] = srcY
                }
                mapX.put(y, 0, rowX)
                mapY.put(y, 0, rowY)
            }

            Imgproc.remap(
                srcRgba,
                dstRgba,
                mapX,
                mapY,
                Imgproc.INTER_CUBIC,
                Core.BORDER_REPLICATE,
                Scalar(255.0, 255.0, 255.0, 255.0),
            )

            Bitmap.createBitmap(fullW, fullH, Bitmap.Config.ARGB_8888).also { out ->
                Utils.matToBitmap(dstRgba, out)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Book dewarping skipped: ${t.message}")
            source
        } finally {
            contours.forEach { it.release() }
            hierarchy.release()
            dstRgba.release()
            mapY.release()
            mapX.release()
            dilated.release()
            binary.release()
            gray.release()
            work.release()
            srcRgba.release()
        }
    }

    /**
     * Fits y = a*x^2 + b*x + c using OpenCV least-squares solver (DECOMP_SVD).
     */
    private fun fitQuadratic(xs: List<Double>, ys: List<Double>): Triple<Double, Double, Double>? {
        val n = xs.size
        if (n < 3) return null
        val matA = Mat(n, 3, CvType.CV_64FC1)
        val matB = Mat(n, 1, CvType.CV_64FC1)
        val sol = Mat()
        return try {
            for (i in 0 until n) {
                val x = xs[i]
                matA.put(i, 0, x * x, x, 1.0)
                matB.put(i, 0, ys[i])
            }
            val ok = Core.solve(matA, matB, sol, Core.DECOMP_SVD)
            if (!ok || sol.rows() < 3) return null
            val a = sol.get(0, 0)?.get(0) ?: return null
            val b = sol.get(1, 0)?.get(0) ?: return null
            val c = sol.get(2, 0)?.get(0) ?: return null
            if (!a.isFinite() || !b.isFinite() || !c.isFinite()) null else Triple(a, b, c)
        } finally {
            sol.release()
            matB.release()
            matA.release()
        }
    }

    private fun fitLinear(xs: List<Double>, ys: List<Double>, fallback: Double): Pair<Double, Double> {
        val n = xs.size
        if (n < 4) return 0.0 to fallback
        val meanX = xs.average()
        val meanY = ys.average()
        var num = 0.0
        var den = 0.0
        for (i in 0 until n) {
            val dx = xs[i] - meanX
            num += dx * (ys[i] - meanY)
            den += dx * dx
        }
        if (den < 1e-4) return 0.0 to meanY
        val slope = (num / den).coerceIn(-fallback.let { abs(it) * 2.5 + 15.0 }, fallback.let { abs(it) * 2.5 + 15.0 })
        val intercept = meanY - slope * meanX
        return slope to intercept
    }

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) * 0.5 else sorted[mid]
    }
}
