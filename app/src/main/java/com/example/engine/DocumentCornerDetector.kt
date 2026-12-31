package com.example.engine

import android.graphics.Bitmap
import android.util.Log
import androidx.camera.core.ImageProxy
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
import org.opencv.core.Scalar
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
 * Real OpenCV 4.12.0 native computer-vision document detection engine.
 *
 * Runs 100% locally inside FolioPDF with zero external apps or Play Services delegates.
 * Pipeline (running at ~480px working resolution via libopencv_java4.so):
 *  1. Direct YUV_420_888 → BGR Mat conversion (handles arbitrary row/pixel strides)
 *  2. Morphological text-suppression + CLAHE shadow leveling + bilateral/Gaussian smoothing
 *  3. Multi-channel auto-threshold Canny across Luma, HSV Saturation, and Lab A/B planes
 *  4. Contour + ConvexHull + multi-epsilon approxPolyDP quadrilateral extraction
 *  5. Otsu / neutral-paper segmentation branch for blurry or low-edge-gradient frames
 *  6. HoughLinesP dominant-edge intersection fallback for occluded/shadowed corners
 *  7. Multi-cue scoring combining Canny edge support, inside-vs-outside color contrast,
 *     perspective angle geometry, and viewport border rejection
 *  8. Temporal [CornerTracker] with adaptive EMA smoothing and hysteresis for steady auto-capture
 */
object DocumentCornerDetector {

    private const val TAG = "OpenCvDocDetector"
    private const val ANALYSIS_MAX_DIM = 480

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
                Log.e(TAG, "OpenCV initialization error: ${err.message}")
            }.getOrDefault(false)
            return openCvReady
        }
    }

    fun isEngineReady(): Boolean = openCvReady

    data class DetectionResult(
        val quad: CropQuad,
        val confidence: Float,
    )

    data class TrackedState(
        val quad: CropQuad?,
        val confidence: Float,
        val stabilityProgress: Float,
        val readyToAutoCapture: Boolean,
    )

    /**
     * Stateful frame-to-frame corner stabilizer preventing jitter and driving auto-capture.
     */
    class CornerTracker(
        private val maxMissedFrames: Int = 6,
        private val steadyThresholdNorm: Float = 0.025f,
        private val steadyFramesNeeded: Int = 8,
    ) {
        private var smoothedQuad: CropQuad? = null
        private var lastConfidence: Float = 0f
        private var missedFrames: Int = 0
        private var steadyFrames: Int = 0
        private var autoCaptureCooldownMs: Long = 0L

        fun reset() {
            smoothedQuad = null
            lastConfidence = 0f
            missedFrames = 0
            steadyFrames = 0
        }

        fun markCaptured(cooldownMs: Long = 1900L) {
            steadyFrames = 0
            autoCaptureCooldownMs = System.currentTimeMillis() + cooldownMs
        }

        fun update(raw: DetectionResult?): TrackedState {
            val now = System.currentTimeMillis()
            if (raw == null) {
                missedFrames++
                steadyFrames = max(0, steadyFrames - 2)
                if (missedFrames > maxMissedFrames) {
                    smoothedQuad = null
                    lastConfidence = 0f
                }
                return TrackedState(
                    quad = smoothedQuad,
                    confidence = lastConfidence * (1f - (missedFrames.toFloat() / (maxMissedFrames + 1f)).coerceIn(0f, 1f)),
                    stabilityProgress = (steadyFrames.toFloat() / steadyFramesNeeded).coerceIn(0f, 1f),
                    readyToAutoCapture = false,
                )
            }

            missedFrames = 0
            val prev = smoothedQuad
            if (prev == null) {
                smoothedQuad = raw.quad
                lastConfidence = raw.confidence
                steadyFrames = 1
            } else {
                val motion = maxCornerDistance(prev, raw.quad)
                val alpha = when {
                    motion > 0.16f -> 0.78f
                    motion > 0.06f -> 0.48f
                    else -> 0.28f
                }
                smoothedQuad = smoothQuad(prev, raw.quad, alpha)
                lastConfidence = lastConfidence * 0.55f + raw.confidence * 0.45f

                if (motion <= steadyThresholdNorm && raw.confidence >= 0.42f) {
                    steadyFrames = min(steadyFramesNeeded, steadyFrames + 1)
                } else if (motion > steadyThresholdNorm * 2.4f) {
                    steadyFrames = 0
                } else {
                    steadyFrames = max(0, steadyFrames - 1)
                }
            }

            val progress = (steadyFrames.toFloat() / steadyFramesNeeded).coerceIn(0f, 1f)
            val ready = steadyFrames >= steadyFramesNeeded && now >= autoCaptureCooldownMs && lastConfidence >= 0.46f
            return TrackedState(
                quad = smoothedQuad,
                confidence = lastConfidence,
                stabilityProgress = progress,
                readyToAutoCapture = ready,
            )
        }
    }

    /**
     * Runs real OpenCV multi-channel detection on a live CameraX YUV_420_888 [ImageProxy].
     */
    fun detectFromImageProxy(imageProxy: ImageProxy): DetectionResult? {
        if (!ensureInitialized()) return null
        var rawBgr: Mat? = null
        var rotated: Mat? = null
        return try {
            rawBgr = yuvImageProxyToBgrMat(imageProxy, ANALYSIS_MAX_DIM) ?: return null
            val rot = ((imageProxy.imageInfo.rotationDegrees % 360) + 360) % 360
            val upright = when (rot) {
                90 -> Mat().also { Core.rotate(rawBgr, it, Core.ROTATE_90_CLOCKWISE); rotated = it }
                180 -> Mat().also { Core.rotate(rawBgr, it, Core.ROTATE_180); rotated = it }
                270 -> Mat().also { Core.rotate(rawBgr, it, Core.ROTATE_90_COUNTERCLOCKWISE); rotated = it }
                else -> rawBgr
            }
            detectFromBgrMat(upright)
        } catch (t: Throwable) {
            Log.w(TAG, "Frame analysis skipped: ${t.message}")
            null
        } finally {
            rotated?.release()
            rawBgr?.release()
        }
    }

    /**
     * Runs real OpenCV multi-channel detection on an upright [Bitmap] (used by Resize/Crop screen).
     */
    fun detectFromBitmap(bitmap: Bitmap): CropQuad? {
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
            detectFromBgrMat(targetMat)?.quad
        } catch (t: Throwable) {
            Log.w(TAG, "Bitmap detection error: ${t.message}")
            null
        } finally {
            scaled.release()
            bgr.release()
            rgba.release()
        }
    }

    /**
     * Converts a YUV_420_888 [ImageProxy] straight to a compact BGR [Mat] at [maxDim]
     * using BT.601 fixed-point conversion while respecting arbitrary row/pixel strides.
     */
    private fun yuvImageProxyToBgrMat(imageProxy: ImageProxy, maxDim: Int): Mat? {
        val planes = imageProxy.planes
        val yPlane = planes.getOrNull(0) ?: return null
        val uPlane = planes.getOrNull(1)
        val vPlane = planes.getOrNull(2)

        val srcW = imageProxy.width
        val srcH = imageProxy.height
        if (srcW < 32 || srcH < 32) return null

        val scale = maxDim.toFloat() / max(srcW, srcH).coerceAtLeast(1)
        val dstW = (srcW * scale).roundToInt().coerceIn(64, maxDim)
        val dstH = (srcH * scale).roundToInt().coerceIn(64, maxDim)

        val yBuf = yPlane.buffer.also { it.rewind() }
        val yRowStride = yPlane.rowStride
        val yPixStride = yPlane.pixelStride
        val yLimit = yBuf.remaining()

        val uBuf = uPlane?.buffer?.also { it.rewind() }
        val vBuf = vPlane?.buffer?.also { it.rewind() }
        val uRowStride = uPlane?.rowStride ?: 0
        val uPixStride = uPlane?.pixelStride ?: 0
        val vRowStride = vPlane?.rowStride ?: 0
        val vPixStride = vPlane?.pixelStride ?: 0
        val uLimit = uBuf?.remaining() ?: 0
        val vLimit = vBuf?.remaining() ?: 0

        val bgrBytes = ByteArray(dstW * dstH * 3)
        var outIdx = 0

        for (y in 0 until dstH) {
            val sy = (y * srcH) / dstH
            val yRow = sy * yRowStride
            val uvY = sy shr 1
            val uRow = uvY * uRowStride
            val vRow = uvY * vRowStride

            for (x in 0 until dstW) {
                val sx = (x * srcW) / dstW
                val yi = yRow + sx * yPixStride
                val yVal = if (yi in 0 until yLimit) yBuf.get(yi).toInt() and 0xFF else 0

                val uvX = sx shr 1
                val ui = uRow + uvX * uPixStride
                val vi = vRow + uvX * vPixStride
                val uVal = if (uBuf != null && ui in 0 until uLimit) (uBuf.get(ui).toInt() and 0xFF) - 128 else 0
                val vVal = if (vBuf != null && vi in 0 until vLimit) (vBuf.get(vi).toInt() and 0xFF) - 128 else 0

                val c = yVal - 16
                val yScaled = if (c > 0) 298 * c else 0
                val r = ((yScaled + 409 * vVal + 128) shr 8).coerceIn(0, 255)
                val g = ((yScaled - 100 * uVal - 208 * vVal + 128) shr 8).coerceIn(0, 255)
                val b = ((yScaled + 516 * uVal + 128) shr 8).coerceIn(0, 255)

                bgrBytes[outIdx++] = b.toByte()
                bgrBytes[outIdx++] = g.toByte()
                bgrBytes[outIdx++] = r.toByte()
            }
        }

        return Mat(dstH, dstW, CvType.CV_8UC3).also { it.put(0, 0, bgrBytes) }
    }

    private fun detectFromBgrMat(bgr: Mat): DetectionResult? {
        val w = bgr.cols()
        val h = bgr.rows()
        if (w < 48 || h < 48) return null
        val frameArea = (w * h).toDouble()

        val matsToRelease = ArrayList<Mat>(24)
        fun track(m: Mat): Mat = m.also { matsToRelease.add(it) }

        return try {
            // 1. Convert to Gray, HSV, and Lab color spaces
            val gray = track(Mat())
            val hsv = track(Mat())
            val lab = track(Mat())
            Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
            Imgproc.cvtColor(bgr, hsv, Imgproc.COLOR_BGR2HSV)
            Imgproc.cvtColor(bgr, lab, Imgproc.COLOR_BGR2Lab)

            val hsvChannels = ArrayList<Mat>(3)
            val labChannels = ArrayList<Mat>(3)
            Core.split(hsv, hsvChannels)
            Core.split(lab, labChannels)
            hsvChannels.forEach(::track)
            labChannels.forEach(::track)

            val sat = hsvChannels[1]
            val labA = labChannels[1]
            val labB = labChannels[2]

            // 2. Shadow-leveling CLAHE on Luma + morphological closing to wipe inner document text
            val claheMat = track(Mat())
            val clahe = Imgproc.createCLAHE(2.0, Size(8.0, 8.0))
            clahe.apply(gray, claheMat)

            val textEraseKernel = track(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(7.0, 7.0)))
            val cleanLuma = track(Mat())
            Imgproc.morphologyEx(claheMat, cleanLuma, Imgproc.MORPH_CLOSE, textEraseKernel)

            val smoothLuma = track(Mat())
            Imgproc.GaussianBlur(cleanLuma, smoothLuma, Size(5.0, 5.0), 0.0)

            // 3. Build multi-channel combined Canny edge map
            val edgeCloseKernel = track(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(5.0, 5.0)))
            val dilateKernel = track(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0)))

            val combinedEdges = track(Mat.zeros(h, w, CvType.CV_8UC1))
            val channelsForCanny = listOf(smoothLuma, gray, sat, labA, labB)
            val perChannelEdgeMaps = ArrayList<Mat>(channelsForCanny.size)

            channelsForCanny.forEachIndexed { idx, ch ->
                val blurred = track(Mat())
                Imgproc.GaussianBlur(ch, blurred, Size(5.0, 5.0), 0.0)
                val edge = track(Mat())
                val (lowT, highT) = autoCannyThresholds(blurred, strict = idx == 0 || idx == 1)
                Imgproc.Canny(blurred, edge, lowT, highT)
                val closedEdge = track(Mat())
                Imgproc.dilate(edge, closedEdge, dilateKernel)
                Imgproc.morphologyEx(closedEdge, closedEdge, Imgproc.MORPH_CLOSE, edgeCloseKernel)
                perChannelEdgeMaps.add(closedEdge)
                Core.bitwise_or(combinedEdges, closedEdge, combinedEdges)
            }

            // Collect candidate quads across all OpenCV branches
            val candidates = ArrayList<Array<Point>>(24)

            // Branch A: Contours on each individual channel edge map + combined edge map
            for (edgeMap in perChannelEdgeMaps) {
                extractQuadCandidatesFromBinary(edgeMap, frameArea, candidates)
            }
            extractQuadCandidatesFromBinary(combinedEdges, frameArea, candidates)

            // Branch B: Otsu & neutral-paper segmentation (great for bright paper on dark/wood desks)
            val neutralScore = track(Mat())
            Core.addWeighted(smoothLuma, 1.0, sat, -0.75, 0.0, neutralScore)
            val otsuPaper = track(Mat())
            Imgproc.threshold(neutralScore, otsuPaper, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
            val segKernel = track(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0)))
            Imgproc.morphologyEx(otsuPaper, otsuPaper, Imgproc.MORPH_CLOSE, segKernel)
            Imgproc.morphologyEx(otsuPaper, otsuPaper, Imgproc.MORPH_OPEN, edgeCloseKernel)
            extractQuadCandidatesFromBinary(otsuPaper, frameArea, candidates)

            val otsuGray = track(Mat())
            Imgproc.threshold(smoothLuma, otsuGray, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
            Imgproc.morphologyEx(otsuGray, otsuGray, Imgproc.MORPH_CLOSE, segKernel)
            Imgproc.morphologyEx(otsuGray, otsuGray, Imgproc.MORPH_OPEN, edgeCloseKernel)
            extractQuadCandidatesFromBinary(otsuGray, frameArea, candidates)

            // Branch C: Adaptive threshold segmentation (handles dramatic diagonal shadows across a sheet)
            val adaptive = track(Mat())
            Imgproc.adaptiveThreshold(
                smoothLuma,
                adaptive,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY,
                21,
                5.0,
            )
            Imgproc.morphologyEx(adaptive, adaptive, Imgproc.MORPH_CLOSE, edgeCloseKernel)
            extractQuadCandidatesFromBinary(adaptive, frameArea, candidates)

            // Branch D: HoughLinesP intersecting-line fallback (when a finger/shadow breaks a contour)
            extractQuadFromHoughLines(combinedEdges, w, h, frameArea)?.let { candidates.add(it) }

            // Score every candidate against real Canny edge alignment + Lab inside/outside contrast + geometry
            var bestQuad: Array<Point>? = null
            var bestScore = 0f

            for (rawQuad in candidates) {
                val ordered = orderCorners(rawQuad) ?: continue
                val score = scoreQuad(ordered, combinedEdges, lab, w, h, frameArea) ?: continue
                if (score > bestScore) {
                    bestScore = score
                    bestQuad = ordered
                }
            }

            if (bestQuad != null && bestScore >= 0.42f) {
                DetectionResult(
                    quad = toCropQuad(bestQuad, w, h),
                    confidence = bestScore.coerceIn(0f, 1f),
                )
            } else {
                null
            }
        } finally {
            matsToRelease.forEach { runCatching { it.release() } }
        }
    }

    private fun autoCannyThresholds(channel: Mat, strict: Boolean): Pair<Double, Double> {
        val otsuProbe = Mat()
        return try {
            val otsu = Imgproc.threshold(channel, otsuProbe, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
            val base = otsu.coerceIn(45.0, 200.0)
            if (strict) {
                (base * 0.40).coerceIn(22.0, 95.0) to (base * 1.05).coerceIn(65.0, 210.0)
            } else {
                (base * 0.48).coerceIn(28.0, 110.0) to (base * 1.15).coerceIn(75.0, 225.0)
            }
        } finally {
            otsuProbe.release()
        }
    }

    private fun extractQuadCandidatesFromBinary(
        binary: Mat,
        frameArea: Double,
        out: MutableList<Array<Point>>,
    ) {
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        try {
            Imgproc.findContours(binary, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            // Examine largest 6 contours per binary map
            val topContours = contours
                .map { it to Imgproc.contourArea(it) }
                .filter { (_, area) -> area in (frameArea * 0.07)..(frameArea * 0.96) }
                .sortedByDescending { it.second }
                .take(6)

            val epsFactors = doubleArrayOf(0.018, 0.028, 0.042, 0.060)
            for ((contour, _) in topContours) {
                val hullIndices = MatOfInt()
                val contour2f = MatOfPoint2f()
                val hull2f = MatOfPoint2f()
                val approx = MatOfPoint2f()
                val approxInt = MatOfPoint()
                try {
                    Imgproc.convexHull(contour, hullIndices)
                    val srcPts = contour.toArray()
                    val indices = hullIndices.toArray()
                    if (indices.size < 4) continue
                    val hullPts = Array(indices.size) { i -> srcPts[indices[i]] }
                    hull2f.fromArray(*hullPts)
                    val peri = Imgproc.arcLength(hull2f, true)
                    if (peri < 80.0) continue

                    var foundExactQuad = false
                    for (eps in epsFactors) {
                        Imgproc.approxPolyDP(hull2f, approx, eps * peri, true)
                        val pts = approx.toArray()
                        if (pts.size == 4) {
                            approxInt.fromArray(*pts)
                            if (Imgproc.isContourConvex(approxInt)) {
                                out.add(pts)
                                foundExactQuad = true
                                break
                            }
                        }
                    }

                    // If hull still has >4 vertices (rounded page corners), fit minAreaRect fallback
                    if (!foundExactQuad) {
                        val minRect = Imgproc.minAreaRect(hull2f)
                        val boxPts = arrayOf(Point(), Point(), Point(), Point())
                        minRect.points(boxPts)
                        val rectArea = polygonArea(boxPts)
                        val hullArea = Imgproc.contourArea(hull2f)
                        if (rectArea > frameArea * 0.08 && hullArea / rectArea.coerceAtLeast(1.0) >= 0.72) {
                            out.add(boxPts)
                        }
                    }
                } finally {
                    hullIndices.release()
                    contour2f.release()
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

    /**
     * Reconstructs a document quadrilateral from dominant HoughLinesP horizontal & vertical segments.
     */
    private fun extractQuadFromHoughLines(edges: Mat, w: Int, h: Int, frameArea: Double): Array<Point>? {
        val lines = Mat()
        return try {
            val minLineLen = min(w, h) * 0.24
            Imgproc.HoughLinesP(edges, lines, 1.0, PI / 180.0, 55, minLineLen, 22.0)
            if (lines.rows() < 4) return null

            data class Seg(val x1: Double, val y1: Double, val x2: Double, val y2: Double, val len: Double, val midX: Double, val midY: Double)

            val horiz = ArrayList<Seg>()
            val vert = ArrayList<Seg>()

            for (i in 0 until lines.rows()) {
                val d = lines.get(i, 0) ?: continue
                val dx = d[2] - d[0]
                val dy = d[3] - d[1]
                val len = hypot(dx, dy)
                if (len < minLineLen) continue
                val angleDeg = abs(atan2(dy, dx) * 180.0 / PI)
                val seg = Seg(d[0], d[1], d[2], d[3], len, (d[0] + d[2]) * 0.5, (d[1] + d[3]) * 0.5)
                if (angleDeg <= 32.0 || angleDeg >= 148.0) {
                    horiz.add(seg)
                } else if (angleDeg in 58.0..122.0) {
                    vert.add(seg)
                }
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

    /**
     * Evaluates a candidate quad using:
     *  - Convexity & interior corner angles (38°..142°)
     *  - Side-length minimums & opposite-side parallelism consistency
     *  - Canny edge support along all 4 sides
     *  - Lab color/luminance step contrast across all 4 borders
     *  - Border-hugging rejection (prevents snapping to the whole camera viewport)
     */
    private fun scoreQuad(
        pts: Array<Point>,
        edges: Mat,
        lab: Mat,
        w: Int,
        h: Int,
        frameArea: Double,
    ): Float? {
        val area = polygonArea(pts)
        val areaRatio = (area / frameArea).toFloat()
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

            val cross = v1x * v2y - v1y * v2x
            if (cross >= -1e-2) return null

            val cosAngle = ((v1x * v2x + v1y * v2y) / (len1 * len2)).coerceIn(-1.0, 1.0)
            val deg = acos(cosAngle) * 180.0 / PI
            if (deg < 38.0 || deg > 142.0) return null
            anglePenalty += abs(deg - 90.0)
        }

        // Opposite side ratio sanity (rejects extreme bowties/slivers)
        val horizRatio = min(sideLens[0], sideLens[2]) / max(sideLens[0], sideLens[2]).coerceAtLeast(1.0)
        val vertRatio = min(sideLens[1], sideLens[3]) / max(sideLens[1], sideLens[3]).coerceAtLeast(1.0)
        if (horizRatio < 0.40 || vertRatio < 0.40) return null

        // Penalize snapping to the exact screen border
        var borderHugSides = 0
        val pad = 4.0
        for (i in 0..3) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val onBorder =
                (a.x <= pad && b.x <= pad) ||
                (a.y <= pad && b.y <= pad) ||
                (a.x >= w - 1 - pad && b.x >= w - 1 - pad) ||
                (a.y >= h - 1 - pad && b.y >= h - 1 - pad)
            if (onBorder) borderHugSides++
        }
        if (borderHugSides >= 3) return null

        val edgeSupport = measureEdgeSupport(pts, edges, w, h)
        if (edgeSupport < 0.34f) return null

        val borderContrast = measureBorderContrast(pts, lab, w, h)
        val angleScore = (1.0 - anglePenalty / 190.0).coerceIn(0.15, 1.0).toFloat()
        val parallelScore = ((horizRatio + vertRatio) * 0.5).toFloat().coerceIn(0f, 1f)
        val areaScore = when {
            areaRatio in 0.18f..0.82f -> 1f
            areaRatio < 0.18f -> (areaRatio / 0.18f).coerceIn(0.4f, 1f)
            else -> ((0.95f - areaRatio) / 0.13f).coerceIn(0.35f, 1f)
        }
        val hugPenalty = borderHugSides * 0.08f

        return (
            edgeSupport * 0.38f +
                borderContrast * 0.24f +
                angleScore * 0.20f +
                parallelScore * 0.08f +
                areaScore * 0.10f -
                hugPenalty
            ).coerceIn(0f, 1f)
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
                    val v = edges.get(sy, sx)?.get(0) ?: 0.0
                    if (v > 100.0) {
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
        val samples = 12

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
        if (count == 0) return 0f
        val meanDelta = sumDelta / count
        return (meanDelta / 58.0).coerceIn(0.0, 1.0).toFloat()
    }

    private fun orderCorners(pts: Array<Point>): Array<Point>? {
        if (pts.size != 4) return null
        val cx = pts.sumOf { it.x } * 0.25
        val cy = pts.sumOf { it.y } * 0.25
        val sorted = pts.sortedBy { atan2(it.y - cy, it.x - cx) }
        val tlIdx = sorted.indices.minByOrNull { sorted[it].x + sorted[it].y } ?: 0
        return arrayOf(
            sorted[tlIdx],
            sorted[(tlIdx + 1) % 4],
            sorted[(tlIdx + 2) % 4],
            sorted[(tlIdx + 3) % 4],
        )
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

    fun smoothQuad(previous: CropQuad?, next: CropQuad, alpha: Float = 0.34f): CropQuad {
        if (previous == null) return next
        fun lerp(a: NormalizedPoint, b: NormalizedPoint) = NormalizedPoint(
            x = a.x + (b.x - a.x) * alpha,
            y = a.y + (b.y - a.y) * alpha,
        )
        return CropQuad(
            topLeft = lerp(previous.topLeft, next.topLeft),
            topRight = lerp(previous.topRight, next.topRight),
            bottomRight = lerp(previous.bottomRight, next.bottomRight),
            bottomLeft = lerp(previous.bottomLeft, next.bottomLeft),
        )
    }

    private fun maxCornerDistance(a: CropQuad, b: CropQuad): Float {
        fun d(p: NormalizedPoint, q: NormalizedPoint) = sqrt((p.x - q.x) * (p.x - q.x) + (p.y - q.y) * (p.y - q.y))
        return max(
            max(d(a.topLeft, b.topLeft), d(a.topRight, b.topRight)),
            max(d(a.bottomRight, b.bottomRight), d(a.bottomLeft, b.bottomLeft)),
        )
    }
}
