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
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Supporting OpenCV 4.12.0 computer-vision engine used for:
 *  - Secondary/fallback corner detection when DocAligner confidence is low
 *  - Shadow leveling (CLAHE), multi-channel Canny edges (Luma, HSV-S, Lab-A/B),
 *    Otsu/Adaptive contours, and HoughLinesP corner reconstruction
 */
object OpenCvFallbackDetector {

    private const val TAG = "OpenCvFallbackDetector"
    private const val ANALYSIS_MAX_DIM = 420

    @Volatile
    private var openCvReady: Boolean = false

    @Volatile
    private var initAttempted: Boolean = false

    fun ensureInitialized(): Boolean {
        if (openCvReady) return true
        synchronized(this) {
            if (openCvReady) return true
            if (initAttempted) return openCvReady
            initAttempted = true
            openCvReady = runCatching {
                OpenCVLoader.initLocal().also { ok ->
                    Log.i(TAG, "OpenCVLoader.initLocal() = $ok")
                }
            }.onFailure { err ->
                Log.e(TAG, "OpenCV init error: ${err.message}")
            }.getOrDefault(false)
            return openCvReady
        }
    }

    fun isReady(): Boolean = openCvReady

    fun detectFromBitmap(bitmap: Bitmap): QuadMath.DetectionResult? {
        if (!ensureInitialized()) return null
        val rgba = Mat()
        val bgr = Mat()
        val scaled = Mat()
        return try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            val maxSide = max(bgr.cols(), bgr.rows()).coerceAtLeast(1)
            val targetMat = if (maxSide > ANALYSIS_MAX_DIM) {
                val scale = ANALYSIS_MAX_DIM.toDouble() / maxSide.toDouble()
                val newW = (bgr.cols() * scale).roundToInt().coerceAtLeast(48)
                val newH = (bgr.rows() * scale).roundToInt().coerceAtLeast(48)
                Imgproc.resize(bgr, scaled, Size(newW.toDouble(), newH.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
                scaled
            } else {
                bgr
            }
            detectFromBgrMat(targetMat)
        } catch (t: Throwable) {
            Log.w(TAG, "OpenCV fallback detection error: ${t.message}")
            null
        } finally {
            scaled.release()
            bgr.release()
            rgba.release()
        }
    }

    private fun detectFromBgrMat(bgr: Mat): QuadMath.DetectionResult? {
        val w = bgr.cols()
        val h = bgr.rows()
        if (w < 48 || h < 48) return null
        val frameArea = (w * h).toDouble()

        val mats = ArrayList<Mat>(24)
        fun track(m: Mat): Mat = m.also { mats.add(it) }

        return try {
            val gray = track(Mat())
            val hsv = track(Mat())
            val lab = track(Mat())
            Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
            Imgproc.cvtColor(bgr, hsv, Imgproc.COLOR_BGR2HSV)
            Imgproc.cvtColor(bgr, lab, Imgproc.COLOR_BGR2Lab)

            val hsvCh = ArrayList<Mat>(3)
            val labCh = ArrayList<Mat>(3)
            Core.split(hsv, hsvCh)
            Core.split(lab, labCh)
            hsvCh.forEach(::track)
            labCh.forEach(::track)

            val sat = hsvCh[1]
            val labA = labCh[1]
            val labB = labCh[2]

            val claheMat = track(Mat())
            Imgproc.createCLAHE(2.0, Size(8.0, 8.0)).apply(gray, claheMat)

            val textErase = track(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(7.0, 7.0)))
            val cleanLuma = track(Mat())
            Imgproc.morphologyEx(claheMat, cleanLuma, Imgproc.MORPH_CLOSE, textErase)

            val smoothLuma = track(Mat())
            Imgproc.GaussianBlur(cleanLuma, smoothLuma, Size(5.0, 5.0), 0.0)

            val edgeClose = track(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(5.0, 5.0)))
            val dilateK = track(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0)))

            val combinedEdges = track(Mat.zeros(h, w, CvType.CV_8UC1))
            val channels = listOf(smoothLuma, gray, sat, labA, labB)
            val edgeMaps = ArrayList<Mat>(channels.size)

            channels.forEachIndexed { idx, ch ->
                val blur = track(Mat())
                Imgproc.GaussianBlur(ch, blur, Size(5.0, 5.0), 0.0)
                val edge = track(Mat())
                val (lowT, highT) = autoCannyThresholds(blur, strict = idx <= 1)
                Imgproc.Canny(blur, edge, lowT, highT)
                val closed = track(Mat())
                Imgproc.dilate(edge, closed, dilateK)
                Imgproc.morphologyEx(closed, closed, Imgproc.MORPH_CLOSE, edgeClose)
                edgeMaps.add(closed)
                Core.bitwise_or(combinedEdges, closed, combinedEdges)
            }

            val candidates = ArrayList<Array<Point>>(24)
            edgeMaps.forEach { extractQuadsFromBinary(it, frameArea, candidates) }
            extractQuadsFromBinary(combinedEdges, frameArea, candidates)

            val neutralScore = track(Mat())
            Core.addWeighted(smoothLuma, 1.0, sat, -0.75, 0.0, neutralScore)
            val otsuPaper = track(Mat())
            Imgproc.threshold(neutralScore, otsuPaper, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
            val segK = track(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0)))
            Imgproc.morphologyEx(otsuPaper, otsuPaper, Imgproc.MORPH_CLOSE, segK)
            Imgproc.morphologyEx(otsuPaper, otsuPaper, Imgproc.MORPH_OPEN, edgeClose)
            extractQuadsFromBinary(otsuPaper, frameArea, candidates)

            val adaptive = track(Mat())
            Imgproc.adaptiveThreshold(smoothLuma, adaptive, 255.0, Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C, Imgproc.THRESH_BINARY, 21, 5.0)
            Imgproc.morphologyEx(adaptive, adaptive, Imgproc.MORPH_CLOSE, edgeClose)
            extractQuadsFromBinary(adaptive, frameArea, candidates)

            extractQuadFromHoughLines(combinedEdges, w, h, frameArea)?.let { candidates.add(it) }

            var bestQuad: Array<Point>? = null
            var bestScore = 0f
            for (raw in candidates) {
                val ordered = orderCorners(raw) ?: continue
                val score = scoreQuad(ordered, combinedEdges, lab, w, h, frameArea) ?: continue
                if (score > bestScore) {
                    bestScore = score
                    bestQuad = ordered
                }
            }

            if (bestQuad != null && bestScore >= 0.44f) {
                QuadMath.DetectionResult(
                    quad = toCropQuad(bestQuad, w, h),
                    confidence = bestScore.coerceIn(0f, 0.90f),
                    source = QuadMath.DetectionSource.OPENCV_FALLBACK,
                )
            } else {
                null
            }
        } finally {
            mats.forEach { runCatching { it.release() } }
        }
    }

    private fun autoCannyThresholds(channel: Mat, strict: Boolean): Pair<Double, Double> {
        val probe = Mat()
        return try {
            val otsu = Imgproc.threshold(channel, probe, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
            val base = otsu.coerceIn(45.0, 200.0)
            if (strict) {
                (base * 0.40).coerceIn(22.0, 95.0) to (base * 1.05).coerceIn(65.0, 210.0)
            } else {
                (base * 0.48).coerceIn(28.0, 110.0) to (base * 1.15).coerceIn(75.0, 225.0)
            }
        } finally {
            probe.release()
        }
    }

    private fun extractQuadsFromBinary(binary: Mat, frameArea: Double, out: MutableList<Array<Point>>) {
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        try {
            Imgproc.findContours(binary, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            val top = contours
                .map { it to Imgproc.contourArea(it) }
                .filter { (_, area) -> area in (frameArea * 0.07)..(frameArea * 0.96) }
                .sortedByDescending { it.second }
                .take(5)

            val epsFactors = doubleArrayOf(0.018, 0.028, 0.042, 0.060)
            for ((contour, _) in top) {
                val hullIdx = MatOfInt()
                val hull2f = MatOfPoint2f()
                val approx = MatOfPoint2f()
                val approxInt = MatOfPoint()
                try {
                    Imgproc.convexHull(contour, hullIdx)
                    val srcPts = contour.toArray()
                    val indices = hullIdx.toArray()
                    if (indices.size < 4) continue
                    hull2f.fromArray(*Array(indices.size) { i -> srcPts[indices[i]] })
                    val peri = Imgproc.arcLength(hull2f, true)
                    if (peri < 80.0) continue

                    var foundQuad = false
                    for (eps in epsFactors) {
                        Imgproc.approxPolyDP(hull2f, approx, eps * peri, true)
                        val pts = approx.toArray()
                        if (pts.size == 4) {
                            approxInt.fromArray(*pts)
                            if (Imgproc.isContourConvex(approxInt)) {
                                out.add(pts)
                                foundQuad = true
                                break
                            }
                        }
                    }
                    if (!foundQuad) {
                        val minRect = Imgproc.minAreaRect(hull2f)
                        val boxPts = arrayOf(Point(), Point(), Point(), Point())
                        minRect.points(boxPts)
                        val rectArea = polygonArea(boxPts)
                        val hullArea = Imgproc.contourArea(hull2f)
                        if (rectArea > frameArea * 0.08 && hullArea / rectArea.coerceAtLeast(1.0) >= 0.74) {
                            out.add(boxPts)
                        }
                    }
                } finally {
                    hullIdx.release()
                    hull2f.release()
                    approx.release()
                    approxInt.release()
                }
            }
        } finally {
            contours.forEach { it.release() }
            hierarchy.release()
        }
    }

    private fun extractQuadFromHoughLines(edges: Mat, w: Int, h: Int, frameArea: Double): Array<Point>? {
        val lines = Mat()
        return try {
            val minLen = min(w, h) * 0.24
            Imgproc.HoughLinesP(edges, lines, 1.0, PI / 180.0, 55, minLen, 22.0)
            if (lines.rows() < 4) return null

            data class Seg(val x1: Double, val y1: Double, val x2: Double, val y2: Double, val len: Double, val midX: Double, val midY: Double)
            val horiz = ArrayList<Seg>()
            val vert = ArrayList<Seg>()

            for (i in 0 until lines.rows()) {
                val d = lines.get(i, 0) ?: continue
                val dx = d[2] - d[0]
                val dy = d[3] - d[1]
                val len = hypot(dx, dy)
                if (len < minLen) continue
                val deg = abs(atan2(dy, dx) * 180.0 / PI)
                val seg = Seg(d[0], d[1], d[2], d[3], len, (d[0] + d[2]) * 0.5, (d[1] + d[3]) * 0.5)
                if (deg <= 32.0 || deg >= 148.0) horiz.add(seg)
                else if (deg in 58.0..122.0) vert.add(seg)
            }
            if (horiz.size < 2 || vert.size < 2) return null

            val topSeg = horiz.filter { it.midY < h * 0.52 }.maxByOrNull { it.len * (1.0 - it.midY / h) } ?: return null
            val botSeg = horiz.filter { it.midY > h * 0.48 }.maxByOrNull { it.len * (it.midY / h) } ?: return null
            val leftSeg = vert.filter { it.midX < w * 0.52 }.maxByOrNull { it.len * (1.0 - it.midX / w) } ?: return null
            val rightSeg = vert.filter { it.midX > w * 0.48 }.maxByOrNull { it.len * (it.midX / w) } ?: return null

            fun intersect(a: Seg, b: Seg): Point? {
                val a1 = a.y2 - a.y1
                val b1 = a.x1 - a.x2
                val c1 = a1 * a.x1 + b1 * a.y1
                val a2 = b.y2 - b.y1
                val b2 = b.x1 - b.x2
                val c2 = a2 * b.x1 + b2 * b.y1
                val det = a1 * b2 - a2 * b1
                if (abs(det) < 1e-3) return null
                val x = (b2 * c1 - b1 * c2) / det
                val y = (a1 * c2 - a2 * c1) / det
                if (x < -w * 0.08 || x > w * 1.08 || y < -h * 0.08 || y > h * 1.08) return null
                return Point(x.coerceIn(0.0, (w - 1).toDouble()), y.coerceIn(0.0, (h - 1).toDouble()))
            }

            val tl = intersect(topSeg, leftSeg) ?: return null
            val tr = intersect(topSeg, rightSeg) ?: return null
            val br = intersect(botSeg, rightSeg) ?: return null
            val bl = intersect(botSeg, leftSeg) ?: return null
            val quad = arrayOf(tl, tr, br, bl)
            val area = polygonArea(quad)
            if (area < frameArea * 0.12 || area > frameArea * 0.94) null else quad
        } finally {
            lines.release()
        }
    }

    private fun scoreQuad(pts: Array<Point>, edges: Mat, lab: Mat, w: Int, h: Int, frameArea: Double): Float? {
        val areaRatio = (polygonArea(pts) / frameArea).toFloat()
        if (areaRatio < 0.08f || areaRatio > 0.93f) return null

        val minDim = min(w, h).toDouble()
        var anglePenalty = 0.0
        val sideLens = DoubleArray(4)

        for (i in 0..3) {
            val prev = pts[(i + 3) % 4]
            val curr = pts[i]
            val next = pts[(i + 1) % 4]
            val v1x = prev.x - curr.x
            val v1y = prev.y - curr.y
            val v2x = next.x - curr.x
            val v2y = next.y - curr.y
            val len1 = hypot(v1x, v1y)
            val len2 = hypot(v2x, v2y)
            sideLens[i] = len2
            if (len1 < minDim * 0.15 || len2 < minDim * 0.15) return null
            if (v1x * v2y - v1y * v2x >= -1e-2) return null
            val cosA = ((v1x * v2x + v1y * v2y) / (len1 * len2)).coerceIn(-1.0, 1.0)
            val deg = acos(cosA) * 180.0 / PI
            if (deg < 36.0 || deg > 144.0) return null
            anglePenalty += abs(deg - 90.0)
        }

        val horizRatio = min(sideLens[0], sideLens[2]) / max(sideLens[0], sideLens[2]).coerceAtLeast(1.0)
        val vertRatio = min(sideLens[1], sideLens[3]) / max(sideLens[1], sideLens[3]).coerceAtLeast(1.0)
        if (horizRatio < 0.38 || vertRatio < 0.38) return null

        var borderHug = 0
        val pad = 4.0
        for (i in 0..3) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            if ((a.x <= pad && b.x <= pad) || (a.y <= pad && b.y <= pad) ||
                (a.x >= w - 1 - pad && b.x >= w - 1 - pad) || (a.y >= h - 1 - pad && b.y >= h - 1 - pad)
            ) borderHug++
        }
        if (borderHug >= 3) return null

        val edgeSupport = measureEdgeSupport(pts, edges, w, h)
        if (edgeSupport < 0.36f) return null
        val contrast = measureBorderContrast(pts, lab, w, h)
        val angleScore = (1.0 - anglePenalty / 190.0).coerceIn(0.15, 1.0).toFloat()
        val parallelScore = ((horizRatio + vertRatio) * 0.5).toFloat().coerceIn(0f, 1f)
        val areaScore = when {
            areaRatio in 0.18f..0.82f -> 1f
            areaRatio < 0.18f -> (areaRatio / 0.18f).coerceIn(0.4f, 1f)
            else -> ((0.95f - areaRatio) / 0.13f).coerceIn(0.35f, 1f)
        }
        return (edgeSupport * 0.38f + contrast * 0.24f + angleScore * 0.20f +
            parallelScore * 0.08f + areaScore * 0.10f - borderHug * 0.08f).coerceIn(0f, 1f)
    }

    private fun measureEdgeSupport(pts: Array<Point>, edges: Mat, w: Int, h: Int): Float {
        var hits = 0
        var total = 0
        val samples = 24
        for (side in 0..3) {
            val a = pts[side]
            val b = pts[(side + 1) % 4]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val len = hypot(dx, dy).coerceAtLeast(1.0)
            val nx = -dy / len
            val ny = dx / len
            for (s in 1 until samples) {
                val t = s.toDouble() / samples
                val px = a.x + dx * t
                val py = a.y + dy * t
                var found = false
                for (d in -4..4) {
                    val sx = (px + nx * d).roundToInt().coerceIn(0, w - 1)
                    val sy = (py + ny * d).roundToInt().coerceIn(0, h - 1)
                    if ((edges.get(sy, sx)?.get(0) ?: 0.0) > 100.0) {
                        found = true
                        break
                    }
                }
                total++
                if (found) hits++
            }
        }
        return if (total > 0) hits.toFloat() / total else 0f
    }

    private fun measureBorderContrast(pts: Array<Point>, lab: Mat, w: Int, h: Int): Float {
        val cx = pts.sumOf { it.x } * 0.25
        val cy = pts.sumOf { it.y } * 0.25
        var sumDelta = 0.0
        var count = 0
        val samples = 10
        for (side in 0..3) {
            val a = pts[side]
            val b = pts[(side + 1) % 4]
            for (s in 1 until samples) {
                val t = s.toDouble() / samples
                val mx = a.x + (b.x - a.x) * t
                val my = a.y + (b.y - a.y) * t
                val dx = cx - mx
                val dy = cy - my
                val len = hypot(dx, dy).coerceAtLeast(1.0)
                val ix = (mx + (dx / len) * 9.0).roundToInt().coerceIn(0, w - 1)
                val iy = (my + (dy / len) * 9.0).roundToInt().coerceIn(0, h - 1)
                val ox = (mx - (dx / len) * 9.0).roundToInt().coerceIn(0, w - 1)
                val oy = (my - (dy / len) * 9.0).roundToInt().coerceIn(0, h - 1)
                val inside = lab.get(iy, ix) ?: continue
                val outside = lab.get(oy, ox) ?: continue
                val dL = inside[0] - outside[0]
                val dA = inside[1] - outside[1]
                val dB = inside[2] - outside[2]
                sumDelta += sqrt(dL * dL + dA * dA + dB * dB)
                count++
            }
        }
        return if (count > 0) ((sumDelta / count) / 58.0).coerceIn(0.0, 1.0).toFloat() else 0f
    }

    private fun orderCorners(pts: Array<Point>): Array<Point>? {
        if (pts.size != 4) return null
        val cx = pts.sumOf { it.x } * 0.25
        val cy = pts.sumOf { it.y } * 0.25
        val sorted = pts.sortedBy { atan2(it.y - cy, it.x - cx) }
        val tlIdx = sorted.indices.minByOrNull { sorted[it].x + sorted[it].y } ?: 0
        return arrayOf(sorted[tlIdx], sorted[(tlIdx + 1) % 4], sorted[(tlIdx + 2) % 4], sorted[(tlIdx + 3) % 4])
    }

    private fun polygonArea(pts: Array<Point>): Double {
        var sum = 0.0
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            sum += (a.x * b.y - b.x * a.y)
        }
        return abs(sum) * 0.5
    }

    private fun toCropQuad(ordered: Array<Point>, w: Int, h: Int): CropQuad {
        val maxX = (w - 1).coerceAtLeast(1).toFloat()
        val maxY = (h - 1).coerceAtLeast(1).toFloat()
        return CropQuad(
            topLeft = NormalizedPoint((ordered[0].x.toFloat() / maxX).coerceIn(0f, 1f), (ordered[0].y.toFloat() / maxY).coerceIn(0f, 1f)),
            topRight = NormalizedPoint((ordered[1].x.toFloat() / maxX).coerceIn(0f, 1f), (ordered[1].y.toFloat() / maxY).coerceIn(0f, 1f)),
            bottomRight = NormalizedPoint((ordered[2].x.toFloat() / maxX).coerceIn(0f, 1f), (ordered[2].y.toFloat() / maxY).coerceIn(0f, 1f)),
            bottomLeft = NormalizedPoint((ordered[3].x.toFloat() / maxX).coerceIn(0f, 1f), (ordered[3].y.toFloat() / maxY).coerceIn(0f, 1f)),
        )
    }
}
