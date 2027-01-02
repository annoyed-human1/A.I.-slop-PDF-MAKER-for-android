package com.example.engine

import com.example.data.CropQuad
import com.example.data.NormalizedPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Heatmap decoding, quadrilateral geometry validation, and temporal corner smoothing
 * for DocAligner LCNet-100 (128x128x4 heatmaps: TL, TR, BR, BL).
 */
object QuadMath {

    const val HEATMAP_SIZE = 128
    const val HEATMAP_CHANNELS = 4
    const val BLOB_THRESHOLD = 0.24f
    private const val PEAK_FALLBACK_THRESHOLD = 0.14f
    private const val MIN_MEAN_PEAK = 0.24f

    enum class DetectionSource(val label: String) {
        DOC_ALIGNER("DocAligner AI"),
        OPENCV_FALLBACK("OpenCV"),
        NONE(""),
    }

    data class DetectionResult(
        val quad: CropQuad,
        val confidence: Float,
        val source: DetectionSource = DetectionSource.DOC_ALIGNER,
    )

    data class TrackedState(
        val quad: CropQuad?,
        val confidence: Float,
        val source: DetectionSource,
        val stabilityProgress: Float,
        val readyToAutoCapture: Boolean,
    )

    /**
     * Decodes a flat NHWC [1, 128, 128, 4] float array from DocAligner LCNet-100.
     * For each corner heatmap channel (TL, TR, BR, BL), finds the largest 4-connected
     * blob above [threshold] and computes its probability-weighted centroid.
     */
    fun decodeHeatmaps(
        heatmaps: FloatArray,
        width: Int = HEATMAP_SIZE,
        height: Int = HEATMAP_SIZE,
        threshold: Float = BLOB_THRESHOLD,
    ): DetectionResult? {
        val totalPixels = width * height
        if (heatmaps.size < totalPixels * HEATMAP_CHANNELS) return null

        val visited = BooleanArray(totalPixels)
        val queue = IntArray(totalPixels)
        val corners = ArrayList<NormalizedPoint>(4)
        var peakSum = 0f

        for (ch in 0 until HEATMAP_CHANNELS) {
            visited.fill(false)
            var bestArea = 0
            var bestWeightSum = 0.0
            var bestWeightedX = 0.0
            var bestWeightedY = 0.0
            var bestPeak = 0f

            for (idx in 0 until totalPixels) {
                if (visited[idx]) continue
                val prob = heatmaps[idx * HEATMAP_CHANNELS + ch]
                if (prob <= threshold) continue

                var head = 0
                var tail = 0
                queue[tail++] = idx
                visited[idx] = true

                var area = 0
                var wSum = 0.0
                var wx = 0.0
                var wy = 0.0
                var peak = prob

                while (head < tail) {
                    val cur = queue[head++]
                    val cx = cur % width
                    val cy = cur / width
                    val p = heatmaps[cur * HEATMAP_CHANNELS + ch].toDouble()
                    area++
                    wSum += p
                    wx += cx * p
                    wy += cy * p
                    if (p.toFloat() > peak) peak = p.toFloat()

                    if (cx > 0) {
                        val n = cur - 1
                        if (!visited[n] && heatmaps[n * HEATMAP_CHANNELS + ch] > threshold) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cx < width - 1) {
                        val n = cur + 1
                        if (!visited[n] && heatmaps[n * HEATMAP_CHANNELS + ch] > threshold) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy > 0) {
                        val n = cur - width
                        if (!visited[n] && heatmaps[n * HEATMAP_CHANNELS + ch] > threshold) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy < height - 1) {
                        val n = cur + width
                        if (!visited[n] && heatmaps[n * HEATMAP_CHANNELS + ch] > threshold) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                }

                // Prefer the largest connected blob above threshold (with probability mass tiebreak)
                if (area > bestArea || (area == bestArea && wSum > bestWeightSum)) {
                    bestArea = area
                    bestWeightSum = wSum
                    bestWeightedX = wx
                    bestWeightedY = wy
                    bestPeak = peak
                }
            }

            if (bestArea == 0 || bestWeightSum <= 0.0) {
                // Soft fallback: if one corner slightly dipped below threshold (dim/tilted page),
                // use the weighted 3x3 neighborhood around the global peak if it's still meaningful.
                var peakIdx = -1
                var peakVal = 0f
                for (idx in 0 until totalPixels) {
                    val p = heatmaps[idx * HEATMAP_CHANNELS + ch]
                    if (p > peakVal) {
                        peakVal = p
                        peakIdx = idx
                    }
                }
                if (peakIdx < 0 || peakVal < PEAK_FALLBACK_THRESHOLD) return null
                val pcx = peakIdx % width
                val pcy = peakIdx / width
                var wSum = 0.0
                var wx = 0.0
                var wy = 0.0
                for (dy in -2..2) {
                    val yy = (pcy + dy).coerceIn(0, height - 1)
                    for (dx in -2..2) {
                        val xx = (pcx + dx).coerceIn(0, width - 1)
                        val p = heatmaps[(yy * width + xx) * HEATMAP_CHANNELS + ch].toDouble()
                        if (p > 0.04) {
                            wSum += p
                            wx += xx * p
                            wy += yy * p
                        }
                    }
                }
                if (wSum <= 0.0) return null
                val nx = ((wx / wSum) / (width - 1).coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
                val ny = ((wy / wSum) / (height - 1).coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
                corners.add(NormalizedPoint(nx, ny))
                peakSum += peakVal
            } else {
                val nx = ((bestWeightedX / bestWeightSum) / (width - 1).coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
                val ny = ((bestWeightedY / bestWeightSum) / (height - 1).coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
                corners.add(NormalizedPoint(nx, ny))
                peakSum += bestPeak
            }
        }

        val meanPeak = (peakSum / 4f).coerceIn(0f, 1f)
        if (meanPeak < MIN_MEAN_PEAK) return null

        val ordered = orderCornersClockwise(corners) ?: return null
        if (!isValidConvexDocumentQuad(ordered)) return null

        val area = polygonArea(ordered)
        val areaBonus = when {
            area in 0.14f..0.88f -> 0.10f
            area >= 0.06f -> 0.04f
            else -> 0f
        }
        val confidence = (meanPeak * 0.90f + areaBonus).coerceIn(0f, 1f)
        return DetectionResult(
            quad = CropQuad(
                topLeft = ordered[0],
                topRight = ordered[1],
                bottomRight = ordered[2],
                bottomLeft = ordered[3],
            ),
            confidence = confidence,
            source = DetectionSource.DOC_ALIGNER,
        )
    }

    /**
     * Canonical clockwise ordering starting from top-left (min x + y).
     */
    fun orderCornersClockwise(pts: List<NormalizedPoint>): List<NormalizedPoint>? {
        if (pts.size != 4) return null
        val cx = pts.sumOf { it.x.toDouble() }.toFloat() * 0.25f
        val cy = pts.sumOf { it.y.toDouble() }.toFloat() * 0.25f
        val sorted = pts.sortedBy { atan2((it.y - cy).toDouble(), (it.x - cx).toDouble()) }
        val tlIdx = sorted.indices.minByOrNull { sorted[it].x + sorted[it].y } ?: 0
        return listOf(
            sorted[tlIdx],
            sorted[(tlIdx + 1) % 4],
            sorted[(tlIdx + 2) % 4],
            sorted[(tlIdx + 3) % 4],
        )
    }

    /**
     * Rejects non-convex, tiny, self-intersecting, or degenerate shapes while permitting
     * real perspective tilts and slightly bent/curled textbook corners.
     */
    fun isValidConvexDocumentQuad(pts: List<NormalizedPoint>): Boolean {
        if (pts.size != 4) return false
        val area = polygonArea(pts)
        if (area < 0.04f || area > 0.99f) return false

        var expectedSign = 0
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
            if (len1 < 0.09f || len2 < 0.09f) return false

            val cross = v1x * v2y - v1y * v2x
            if (abs(cross) < 1e-4f) return false
            val sign = if (cross > 0f) 1 else -1
            if (expectedSign == 0) expectedSign = sign
            else if (sign != expectedSign) return false

            val cosAngle = ((v1x * v2x + v1y * v2y) / (len1 * len2)).coerceIn(-1f, 1f)
            val deg = (acos(cosAngle) * 180.0 / PI).toFloat()
            if (deg < 28f || deg > 152f) return false
        }
        return true
    }

    fun polygonArea(pts: List<NormalizedPoint>): Float {
        if (pts.size < 3) return 0f
        var sum = 0f
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            sum += (a.x * b.y - b.x * a.y)
        }
        return abs(sum) * 0.5f
    }

    fun smoothQuad(previous: CropQuad?, next: CropQuad, alpha: Float = 0.35f): CropQuad {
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

    fun maxCornerDistance(a: CropQuad, b: CropQuad): Float {
        fun d(p: NormalizedPoint, q: NormalizedPoint) =
            sqrt((p.x - q.x) * (p.x - q.x) + (p.y - q.y) * (p.y - q.y))
        return max(
            max(d(a.topLeft, b.topLeft), d(a.topRight, b.topRight)),
            max(d(a.bottomRight, b.bottomRight), d(a.bottomLeft, b.bottomLeft)),
        )
    }

    /**
     * Stateful outline smoother that holds through brief missed frames, suppresses jitter,
     * and computes auto-capture stability progress (0..1).
     */
    class CornerTracker(
        private val maxMissedFrames: Int = 6,
        private val steadyThresholdNorm: Float = 0.028f,
        private val steadyFramesNeeded: Int = 5, // ~1.1s at 4-5 fps rate-limited inference
    ) {
        private var smoothedQuad: CropQuad? = null
        private var lastConfidence: Float = 0f
        private var lastSource: DetectionSource = DetectionSource.NONE
        private var missedFrames: Int = 0
        private var steadyFrames: Int = 0
        private var autoCaptureCooldownMs: Long = 0L

        fun reset() {
            smoothedQuad = null
            lastConfidence = 0f
            lastSource = DetectionSource.NONE
            missedFrames = 0
            steadyFrames = 0
        }

        fun markCaptured(cooldownMs: Long = 2000L) {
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
                    lastSource = DetectionSource.NONE
                }
                val decay = (1f - missedFrames.toFloat() / (maxMissedFrames + 1f)).coerceIn(0f, 1f)
                return TrackedState(
                    quad = smoothedQuad,
                    confidence = lastConfidence * decay,
                    source = lastSource,
                    stabilityProgress = (steadyFrames.toFloat() / steadyFramesNeeded).coerceIn(0f, 1f),
                    readyToAutoCapture = false,
                )
            }

            missedFrames = 0
            lastSource = raw.source
            val prev = smoothedQuad
            if (prev == null) {
                smoothedQuad = raw.quad
                lastConfidence = raw.confidence
                steadyFrames = 1
            } else {
                val motion = maxCornerDistance(prev, raw.quad)
                val alpha = when {
                    motion > 0.16f -> 0.80f
                    motion > 0.06f -> 0.50f
                    else -> 0.30f
                }
                smoothedQuad = smoothQuad(prev, raw.quad, alpha)
                lastConfidence = lastConfidence * 0.5f + raw.confidence * 0.5f

                if (motion <= steadyThresholdNorm && raw.confidence >= 0.40f) {
                    steadyFrames = min(steadyFramesNeeded, steadyFrames + 1)
                } else if (motion > steadyThresholdNorm * 2.5f) {
                    steadyFrames = 0
                } else {
                    steadyFrames = max(0, steadyFrames - 1)
                }
            }

            val progress = (steadyFrames.toFloat() / steadyFramesNeeded).coerceIn(0f, 1f)
            val ready = steadyFrames >= steadyFramesNeeded && now >= autoCaptureCooldownMs && lastConfidence >= 0.42f
            return TrackedState(
                quad = smoothedQuad,
                confidence = lastConfidence,
                source = lastSource,
                stabilityProgress = progress,
                readyToAutoCapture = ready,
            )
        }
    }
}
