package com.example.engine

import android.graphics.Bitmap
import android.util.Log
import com.example.data.CropQuad
import com.example.data.NormalizedPoint
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * OpenCV 4.12.0 hybrid fallback document detector (Apache-2.0).
 *
 * Activates automatically when DocAligner LCNet-100 returns null or low confidence (< 0.35f).
 * Pipeline:
 *  1. Downscale to 420px max side with INTER_AREA
 *  2. Multi-channel feature extraction: Luma + CLAHE, morphological text erasure, HSV Saturation,
 *     and CIE Lab A/B chrominance
 *  3. Auto-threshold Canny fused across all channels
 *  4. Candidate generation from (a) Canny contours + convexHull + approxPolyDP epsilon sweep
 *     + minAreaRect, (b) Otsu neutral-paper segmentation, (c) adaptive threshold contours,
 *     and (d) HoughLinesP edge-line intersection reconstruction (handles curled/finger-occluded corners)
 *  5. Multi-cue scorer combining Canny edge support, Lab border contrast, angle/area geometry,
 *     and border-hugging rejection.
 */
object OpenCvFallbackDetector {

    private const val TAG = "OpenCvFallbackDetector"
    private const val ANALYSIS_MAX_DIM = 420
    private const val MIN_ACCEPT_SCORE = 0.42f

    @Volatile
    private var openCvReady: Boolean = false

    @Volatile
    private var initAttempted: Boolean = false

    fun ensureInitialized(): Boolean {
        if (openCvReady) return true
        if (initAttempted) return false
        synchronized(this) {
            if (initAttempted) return openCvReady
            initAttempted = true
            openCvReady = runCatching {
                OpenCVLoader.initLocal()
            }.onFailure { err ->
                Log.w(TAG, "OpenCVLoader.initLocal() failed: ${err.message}")
            }.getOrDefault(false)
            Log.i(TAG, "OpenCV 4.12.0 initLocal=$openCvReady")
        }
        return openCvReady
    }

    fun isReady(): Boolean = openCvReady

    fun detectFromBitmap(bitmap: Bitmap): QuadMath.DetectionResult? {
        if (!ensureInitialized()) return null
        if (bitmap.width < 48 || bitmap.height < 48) return null

        val rgba = Mat()
        val bgr = Mat()
        val scaled = Mat()
        val gray = Mat()
        val claheGray = Mat()
        val smoothLuma = Mat()
        val hsv = Mat()
        val lab = Mat()
        val sat = Mat()
        val labL = Mat()
        val labA = Mat()
        val labB = Mat()
        val edgesCombined = Mat()
        val closeKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0))
        val dilateKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        val hsvChannels = ArrayList<Mat>(3)
        val labChannels = ArrayList<Mat>(3)
        val tempMats = ArrayList<Mat>()

        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)

            val scale = min(1.0, ANALYSIS_MAX_DIM.toDouble() / max(bgr.cols(), bgr.rows()).toDouble())
            val workW = (bgr.cols() * scale).roundToInt().coerceAtLeast(64)
            val workH = (bgr.rows() * scale).roundToInt().coerceAtLeast(64)
            if (scale < 0.999) {
                Imgproc.resize(bgr, scaled, Size(workW.toDouble(), workH.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            } else {
                bgr.copyTo(scaled)
            }

            Imgproc.cvtColor(scaled, gray, Imgproc.COLOR_BGR2GRAY)
            val clahe = Imgproc.createCLAHE(2.0, Size(8.0, 8.0))
            clahe.apply(gray, claheGray)

            // Suppress printed text strokes while preserving outer page edges
            Imgproc.morphologyEx(claheGray, smoothLuma, Imgproc.MORPH_CLOSE, closeKernel)
            Imgproc.GaussianBlur(smoothLuma, smoothLuma, Size(5.0, 5.0), 0.0)

            Imgproc.cvtColor(scaled, hsv, Imgproc.COLOR_BGR2HSV)
            Core.split(hsv, hsvChannels)
            hsvChannels[1].copyTo(sat)
            Imgproc.GaussianBlur(sat, sat, Size(5.0, 5.0), 0.0)

            Imgproc.cvtColor(scaled, lab, Imgproc.COLOR_BGR2Lab)
            Core.split(lab, labChannels)
            labChannels[0].copyTo(labL)
            labChannels[1].copyTo(labA)
            labChannels[2].copyTo(labB)
            Imgproc.GaussianBlur(labA, labA, Size(5.0, 5.0), 0.0)
            Imgproc.GaussianBlur(labB, labB, Size(5.0, 5.0), 0.0)

            // Multi-channel auto-threshold Canny fusion
            val eSmooth = autoCanny(smoothLuma).also { tempMats.add(it) }
            val eGray = autoCanny(claheGray).also { tempMats.add(it) }
            val eSat = autoCanny(sat).also { tempMats.add(it) }
            val eA = autoCanny(labA).also { tempMats.add(it) }
            val eB = autoCanny(labB).also { tempMats.add(it) }

            eSmooth.copyTo(edgesCombined)
            Core.bitwise_or(edgesCombined, eGray, edgesCombined)
            Core.bitwise_or(edgesCombined, eSat, edgesCombined)
            Core.bitwise_or(edgesCombined, eA, edgesCombined)
            Core.bitwise_or(edgesCombined, eB, edgesCombined)
            Imgproc.dilate(edgesCombined, edgesCombined, dilateKernel)

            val candidates = ArrayList<List<NormalizedPoint>>(24)

            // (a) Canny edge contours
            collectContourQuads(edgesCombined, workW, workH, candidates)

            // (b) Otsu neutral-paper mask (white/light paper with low saturation)
            val paperScore = Mat().also { tempMats.add(it) }
            val satWeighted = Mat().also { tempMats.add(it) }
            val otsuMask = Mat().also { tempMats.add(it) }
            Core.convertScaleAbs(sat, satWeighted, 0.72, 0.0)
            Core.subtract(labL, satWeighted, paperScore)
            Imgproc.GaussianBlur(paperScore, paperScore, Size(5.0, 5.0), 0.0)
            Imgproc.threshold(paperScore, otsuMask, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
            val openK = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0)).also { tempMats.add(it) }
            Imgproc.morphologyEx(otsuMask, otsuMask, Imgproc.MORPH_CLOSE, closeKernel)
            Imgproc.morphologyEx(otsuMask, otsuMask, Imgproc.MORPH_OPEN, openK)
            collectContourQuads(otsuMask, workW, workH, candidates)

            // (c) Adaptive threshold contours (handles heavy shadows across desk/page)
            val adaptMask = Mat().also { tempMats.add(it) }
            Imgproc.adaptiveThreshold(
                smoothLuma,
                adaptMask,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY,
                31,
                5.0,
            )
            Imgproc.morphologyEx(adaptMask, adaptMask, Imgproc.MORPH_CLOSE, openK)
            collectContourQuads(adaptMask, workW, workH, candidates)

            // (d) HoughLinesP reconstruction when contours are broken by fingers or curled corners
            collectHoughQuad(edgesCombined, workW, workH)?.let { candidates.add(it) }

            if (candidates.isEmpty()) return null

            val edgeBytes = ByteArray(workW * workH)
            edgesCombined.get(0, 0, edgeBytes)
            val labBytes = ByteArray(workW * workH * 3)
            lab.get(0, 0, labBytes)

            var bestQuad: List<NormalizedPoint>? = null
            var bestScore = 0f

            for (raw in candidates) {
                val ordered = QuadMath.orderCornersClockwise(raw) ?: continue
                if (!QuadMath.isValidConvexDocumentQuad(ordered)) continue
                val score = scoreCandidate(ordered, edgeBytes, labBytes, workW, workH)
                if (score > bestScore) {
                    bestScore = score
                    bestQuad = ordered
                }
            }

            val winner = bestQuad ?: return null
            if (bestScore < MIN_ACCEPT_SCORE) return null

            return QuadMath.DetectionResult(
                quad = CropQuad(winner[0], winner[1], winner[2], winner[3]),
                confidence = bestScore.coerceIn(0f, 0.90f),
                source = QuadMath.DetectionSource.OPENCV_FALLBACK,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "OpenCV fallback detection error: ${t.message}")
            return null
        } finally {
            rgba.release()
            bgr.release()
            scaled.release()
            gray.release()
            claheGray.release()
            smoothLuma.release()
            hsv.release()
            lab.release()
            sat.release()
            labL.release()
            labA.release()
            labB.release()
            edgesCombined.release()
            closeKernel.release()
            dilateKernel.release()
            hsvChannels.forEach { it.release() }
            labChannels.forEach { it.release() }
            tempMats.forEach { it.release() }
        }
    }

    private fun autoCanny(src: Mat, sigma: Double = 0.33): Mat {
        val out = Mat()
        val data = ByteArray(src.rows() * src.cols())
        src.get(0, 0, data)
        val hist = IntArray(256)
        for (b in data) hist[b.toInt() and 0xFF]++
        val half = data.size / 2
        var cum = 0
        var median = 128
        for (i in 0..255) {
            cum += hist[i]
            if (cum >= half) {
                median = i
                break
            }
        }
        val lower = max(18.0, (1.0 - sigma) * median)
        val upper = min(240.0, max(lower + 32.0, (1.0 + sigma) * median))
        Imgproc.Canny(src, out, lower, upper)
        return out
    }

    private fun collectContourQuads(
        binary: Mat,
        width: Int,
        height: Int,
        out: MutableList<List<NormalizedPoint>>,
    ) {
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        val totalArea = (width * height).toDouble()
        val invW = 1f / (width - 1).coerceAtLeast(1).toFloat()
        val invH = 1f / (height - 1).coerceAtLeast(1).toFloat()
        try {
            Imgproc.findContours(binary, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            val sorted = contours
                .map { it to Imgproc.contourArea(it) }
                .filter { (_, area) -> area in (totalArea * 0.06)..(totalArea * 0.96) }
                .sortedByDescending { it.second }
                .take(6)

            for ((contour, contourArea) in sorted) {
                val hullIdx = org.opencv.core.MatOfInt()
                val hull2f = MatOfPoint2f()
                val approx = MatOfPoint2f()
                try {
                    Imgproc.convexHull(contour, hullIdx)
                    val cPts = contour.toArray()
                    val hPts = hullIdx.toArray().map { cPts[it] }.toTypedArray()
                    if (hPts.size < 4) continue
                    hull2f.fromArray(*hPts)
                    val peri = Imgproc.arcLength(hull2f, true)

                    var found = false
                    for (epsFactor in doubleArrayOf(0.02, 0.03, 0.04, 0.055, 0.07)) {
                        Imgproc.approxPolyDP(hull2f, approx, epsFactor * peri, true)
                        val poly = approx.toArray()
                        if (poly.size == 4) {
                            val norm = poly.map {
                                NormalizedPoint(
                                    (it.x.toFloat() * invW).coerceIn(0f, 1f),
                                    (it.y.toFloat() * invH).coerceIn(0f, 1f),
                                )
                            }
                            out.add(norm)
                            found = true
                            break
                        }
                    }
                    if (!found && contourArea >= totalArea * 0.10) {
                        val rect = Imgproc.minAreaRect(hull2f)
                        val boxPts = arrayOf(Point(), Point(), Point(), Point())
                        rect.points(boxPts)
                        out.add(
                            boxPts.map {
                                NormalizedPoint(
                                    (it.x.toFloat() * invW).coerceIn(0f, 1f),
                                    (it.y.toFloat() * invH).coerceIn(0f, 1f),
                                )
                            },
                        )
                    }
                } finally {
                    hullIdx.release()
                    hull2f.release()
                    approx.release()
                }
            }
        } finally {
            contours.forEach { it.release() }
            hierarchy.release()
        }
    }

    private data class Seg(
        val x1: Double,
        val y1: Double,
        val x2: Double,
        val y2: Double,
        val len: Double,
        val horizontal: Boolean,
        val mid: Double,
    )

    private fun collectHoughQuad(edges: Mat, width: Int, height: Int): List<NormalizedPoint>? {
        val lines = Mat()
        try {
            val minLen = max(width, height) * 0.18
            Imgproc.HoughLinesP(edges, lines, 1.0, PI / 180.0, 55, minLen, 18.0)
            if (lines.rows() < 4) return null

            val horiz = ArrayList<Seg>()
            val vert = ArrayList<Seg>()
            for (i in 0 until lines.rows()) {
                val v = lines.get(i, 0) ?: continue
                if (v.size < 4) continue
                val x1 = v[0]; val y1 = v[1]; val x2 = v[2]; val y2 = v[3]
                val dx = x2 - x1
                val dy = y2 - y1
                val len = hypot(dx, dy)
                if (len < minLen) continue
                val absDx = abs(dx)
                val absDy = abs(dy)
                if (absDx > absDy * 2.2) {
                    horiz.add(Seg(x1, y1, x2, y2, len, horizontal = true, mid = (y1 + y2) * 0.5))
                } else if (absDy > absDx * 2.2) {
                    vert.add(Seg(x1, y1, x2, y2, len, horizontal = false, mid = (x1 + x2) * 0.5))
                }
            }
            if (horiz.size < 2 || vert.size < 2) return null

            val topBand = horiz.filter { it.mid < height * 0.48 }.maxByOrNull { it.len } ?: return null
            val botBand = horiz.filter { it.mid > height * 0.52 }.maxByOrNull { it.len } ?: return null
            val leftBand = vert.filter { it.mid < width * 0.48 }.maxByOrNull { it.len } ?: return null
            val rightBand = vert.filter { it.mid > width * 0.52 }.maxByOrNull { it.len } ?: return null

            val tl = intersect(topBand, leftBand, width, height) ?: return null
            val tr = intersect(topBand, rightBand, width, height) ?: return null
            val br = intersect(botBand, rightBand, width, height) ?: return null
            val bl = intersect(botBand, leftBand, width, height) ?: return null
            return listOf(tl, tr, br, bl)
        } finally {
            lines.release()
        }
    }

    private fun intersect(a: Seg, b: Seg, width: Int, height: Int): NormalizedPoint? {
        val a1 = a.y2 - a.y1
        val b1 = a.x1 - a.x2
        val c1 = a1 * a.x1 + b1 * a.y1

        val a2 = b.y2 - b.y1
        val b2 = b.x1 - b.x2
        val c2 = a2 * b.x1 + b2 * b.y1

        val det = a1 * b2 - a2 * b1
        if (abs(det) < 1e-3) return null
        val ix = (b2 * c1 - b1 * c2) / det
        val iy = (a1 * c2 - a2 * c1) / det
        val marginX = width * 0.08
        val marginY = height * 0.08
        if (ix < -marginX || ix > width + marginX || iy < -marginY || iy > height + marginY) return null
        return NormalizedPoint(
            (ix / (width - 1).coerceAtLeast(1)).toFloat().coerceIn(0f, 1f),
            (iy / (height - 1).coerceAtLeast(1)).toFloat().coerceIn(0f, 1f),
        )
    }

    private fun scoreCandidate(
        pts: List<NormalizedPoint>,
        edgeBytes: ByteArray,
        labBytes: ByteArray,
        w: Int,
        h: Int,
    ): Float {
        val area = QuadMath.polygonArea(pts)
        if (area < 0.07f || area > 0.96f) return 0f

        // Reject degenerate quads hugging all 4 frame borders
        val borderMargin = 0.015f
        val borderCount = pts.count {
            it.x < borderMargin || it.x > 1f - borderMargin || it.y < borderMargin || it.y > 1f - borderMargin
        }
        val borderPenalty = when {
            borderCount >= 4 && area > 0.88f -> 0.45f
            borderCount >= 3 && area > 0.84f -> 0.20f
            else -> 0f
        }

        // 1. Canny edge support along each of the 4 sides
        val samples = 24
        var edgeHits = 0
        var edgeSamples = 0
        var contrastSum = 0.0
        var contrastSamples = 0

        val cx = pts.sumOf { it.x.toDouble() }.toFloat() * 0.25f
        val cy = pts.sumOf { it.y.toDouble() }.toFloat() * 0.25f

        for (side in 0..3) {
            val a = pts[side]
            val b = pts[(side + 1) % 4]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val len = hypot(dx, dy)
            if (len < 0.09f) return 0f
            // Outward normal pointing away from centroid
            var nx = -dy / len
            var ny = dx / len
            val midX = (a.x + b.x) * 0.5f
            val midY = (a.y + b.y) * 0.5f
            if (nx * (midX - cx) + ny * (midY - cy) < 0f) {
                nx = -nx; ny = -ny
            }

            val stepPx = 7f
            for (s in 2 until samples - 1) {
                val t = s.toFloat() / samples
                val px = (a.x + dx * t) * (w - 1)
                val py = (a.y + dy * t) * (h - 1)
                val ix = px.roundToInt().coerceIn(0, w - 1)
                val iy = py.roundToInt().coerceIn(0, h - 1)
                edgeSamples++
                if (hasEdgeNearby(edgeBytes, w, h, ix, iy, radius = 3)) {
                    edgeHits++
                }

                // Lab color contrast across edge boundary
                val inX = (px - nx * stepPx).roundToInt()
                val inY = (py - ny * stepPx).roundToInt()
                val outX = (px + nx * stepPx).roundToInt()
                val outY = (py + ny * stepPx).roundToInt()
                if (inX in 0 until w && inY in 0 until h && outX in 0 until w && outY in 0 until h) {
                    val iIdx = (inY * w + inX) * 3
                    val oIdx = (outY * w + outX) * 3
                    val dL = (labBytes[iIdx].toInt() and 0xFF) - (labBytes[oIdx].toInt() and 0xFF)
                    val dA = (labBytes[iIdx + 1].toInt() and 0xFF) - (labBytes[oIdx + 1].toInt() and 0xFF)
                    val dB = (labBytes[iIdx + 2].toInt() and 0xFF) - (labBytes[oIdx + 2].toInt() and 0xFF)
                    contrastSum += sqrt((dL * dL + dA * dA + dB * dB).toDouble())
                    contrastSamples++
                }
            }
        }

        val edgeScore = if (edgeSamples > 0) edgeHits.toFloat() / edgeSamples else 0f
        val contrastScore = if (contrastSamples > 0) {
            ((contrastSum / contrastSamples) / 48.0).toFloat().coerceIn(0f, 1f)
        } else 0f

        // 2. Corner orthogonality + opposite-side parallelism
        var angleErr = 0f
        for (i in 0..3) {
            val prev = pts[(i + 3) % 4]
            val curr = pts[i]
            val next = pts[(i + 1) % 4]
            val v1x = prev.x - curr.x; val v1y = prev.y - curr.y
            val v2x = next.x - curr.x; val v2y = next.y - curr.y
            val l1 = hypot(v1x, v1y); val l2 = hypot(v2x, v2y)
            if (l1 < 1e-4f || l2 < 1e-4f) return 0f
            val cosA = ((v1x * v2x + v1y * v2y) / (l1 * l2)).coerceIn(-1f, 1f)
            val deg = (acos(cosA) * 180.0 / PI).toFloat()
            angleErr += abs(deg - 90f)
        }
        val angleScore = (1f - angleErr / 180f).coerceIn(0f, 1f)

        val areaScore = when {
            area in 0.16f..0.82f -> 1.0f
            area in 0.10f..0.90f -> 0.72f
            else -> 0.42f
        }

        val raw = edgeScore * 0.40f + contrastScore * 0.25f + angleScore * 0.20f + areaScore * 0.15f - borderPenalty
        return raw.coerceIn(0f, 0.90f)
    }

    private fun hasEdgeNearby(bytes: ByteArray, w: Int, h: Int, x: Int, y: Int, radius: Int): Boolean {
        val y0 = (y - radius).coerceAtLeast(0)
        val y1 = (y + radius).coerceAtMost(h - 1)
        val x0 = (x - radius).coerceAtLeast(0)
        val x1 = (x + radius).coerceAtMost(w - 1)
        for (yy in y0..y1) {
            val row = yy * w
            for (xx in x0..x1) {
                if (bytes[row + xx].toInt() != 0) return true
            }
        }
        return false
    }
}
