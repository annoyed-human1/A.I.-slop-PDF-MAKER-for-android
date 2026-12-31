package com.example.engine

import android.graphics.Bitmap
import android.graphics.Color
import androidx.camera.core.ImageProxy
import com.example.data.CropQuad
import com.example.data.NormalizedPoint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fast, zero-dependency, offline document corner detector.
 *
 * Uses downscaled luminance smoothing + Otsu thresholding + largest bright-region
 * connected component + Andrew's monotone chain convex hull + iterative 4-corner
 * quadrilateral fitting. Works reliably for light paper sheets photographed on
 * darker/contrasting desks, and gracefully handles slight perspective tilt.
 */
object DocumentCornerDetector {

    private const val ANALYSIS_MAX_DIM = 140

    /**
     * Analyzes a CameraX YUV_420_888 [ImageProxy] on a background thread.
     * Returns a normalized [CropQuad] in upright portrait/display coordinates,
     * or null if no confident document quadrilateral is found.
     */
    fun detectFromImageProxy(imageProxy: ImageProxy): CropQuad? {
        val yPlane = imageProxy.planes.firstOrNull() ?: return null
        val srcW = imageProxy.width
        val srcH = imageProxy.height
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride
        val buffer = yPlane.buffer
        buffer.rewind()

        val scale = ANALYSIS_MAX_DIM.toFloat() / max(srcW, srcH).coerceAtLeast(1)
        val rawW = (srcW * scale).roundToInt().coerceIn(32, ANALYSIS_MAX_DIM)
        val rawH = (srcH * scale).roundToInt().coerceIn(32, ANALYSIS_MAX_DIM)

        val rawLuma = IntArray(rawW * rawH)
        val maxBufLen = buffer.remaining()
        for (y in 0 until rawH) {
            val sy = ((y.toFloat() / rawH) * srcH).toInt().coerceIn(0, srcH - 1)
            val rowBase = sy * rowStride
            for (x in 0 until rawW) {
                val sx = ((x.toFloat() / rawW) * srcW).toInt().coerceIn(0, srcW - 1)
                val idx = rowBase + sx * pixelStride
                if (idx in 0 until maxBufLen) {
                    rawLuma[y * rawW + x] = buffer.get(idx).toInt() and 0xFF
                }
            }
        }

        val rot = ((imageProxy.imageInfo.rotationDegrees % 360) + 360) % 360
        val (luma, w, h) = rotateLuma(rawLuma, rawW, rawH, rot)
        return detectFromGrayscale(luma, w, h)
    }

    /**
     * Analyzes an upright [Bitmap] (used by the manual Resize/Crop tool's "Auto Detect" button).
     */
    fun detectFromBitmap(bitmap: Bitmap): CropQuad? {
        val scale = ANALYSIS_MAX_DIM.toFloat() / max(bitmap.width, bitmap.height).coerceAtLeast(1)
        val w = (bitmap.width * scale).roundToInt().coerceIn(32, ANALYSIS_MAX_DIM)
        val h = (bitmap.height * scale).roundToInt().coerceIn(32, ANALYSIS_MAX_DIM)
        val scaled = if (bitmap.width != w || bitmap.height != h) {
            Bitmap.createScaledBitmap(bitmap, w, h, true)
        } else {
            bitmap
        }

        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== bitmap) scaled.recycle()

        val luma = IntArray(w * h) { i ->
            val p = pixels[i]
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            (r * 299 + g * 587 + b * 114) / 1000
        }
        return detectFromGrayscale(luma, w, h)
    }

    private fun rotateLuma(src: IntArray, sw: Int, sh: Int, degrees: Int): Triple<IntArray, Int, Int> {
        return when (degrees) {
            90 -> {
                val dst = IntArray(sw * sh)
                for (y in 0 until sh) {
                    for (x in 0 until sw) {
                        val nx = sh - 1 - y
                        val ny = x
                        dst[ny * sh + nx] = src[y * sw + x]
                    }
                }
                Triple(dst, sh, sw)
            }
            180 -> {
                val dst = IntArray(sw * sh)
                for (y in 0 until sh) {
                    for (x in 0 until sw) {
                        dst[(sh - 1 - y) * sw + (sw - 1 - x)] = src[y * sw + x]
                    }
                }
                Triple(dst, sw, sh)
            }
            270 -> {
                val dst = IntArray(sw * sh)
                for (y in 0 until sh) {
                    for (x in 0 until sw) {
                        val nx = y
                        val ny = sw - 1 - x
                        dst[ny * sh + nx] = src[y * sw + x]
                    }
                }
                Triple(dst, sh, sw)
            }
            else -> Triple(src, sw, sh)
        }
    }

    private fun detectFromGrayscale(raw: IntArray, w: Int, h: Int): CropQuad? {
        if (w < 16 || h < 16) return null

        // 1. 3x3 box blur to suppress text strokes and sensor noise
        val blurred = IntArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                var sum = 0
                for (dy in -1..1) {
                    val row = (y + dy) * w
                    sum += raw[row + x - 1] + raw[row + x] + raw[row + x + 1]
                }
                blurred[y * w + x] = sum / 9
            }
        }
        // Copy borders
        for (x in 0 until w) {
            blurred[x] = raw[x]
            blurred[(h - 1) * w + x] = raw[(h - 1) * w + x]
        }
        for (y in 0 until h) {
            blurred[y * w] = raw[y * w]
            blurred[y * w + w - 1] = raw[y * w + w - 1]
        }

        // 2. Otsu threshold separating bright document paper from darker background
        val histogram = IntArray(256)
        for (v in blurred) histogram[v.coerceIn(0, 255)]++
        val total = w * h
        var sumAll = 0L
        for (t in 0..255) sumAll += t.toLong() * histogram[t]

        var sumBg = 0L
        var weightBg = 0
        var maxBetweenVar = 0.0
        var threshold = 135
        for (t in 0..255) {
            weightBg += histogram[t]
            if (weightBg == 0) continue
            val weightFg = total - weightBg
            if (weightFg == 0) break
            sumBg += t.toLong() * histogram[t]
            val meanBg = sumBg.toDouble() / weightBg
            val meanFg = (sumAll - sumBg).toDouble() / weightFg
            val diff = meanBg - meanFg
            val betweenVar = weightBg.toDouble() * weightFg.toDouble() * diff * diff
            if (betweenVar > maxBetweenVar) {
                maxBetweenVar = betweenVar
                threshold = t
            }
        }

        // Require meaningful brightness contrast (avoid locking onto flat blank walls)
        if (maxBetweenVar < total.toDouble() * total.toDouble() * 42.0) {
            return detectEdgeFallback(blurred, w, h)
        }

        // Slightly bias threshold toward bright paper so dark edges aren't absorbed
        val effectiveThresh = (threshold * 1.03f).roundToInt().coerceIn(75, 225)
        val mask = BooleanArray(total) { blurred[it] >= effectiveThresh }

        // 3. Find largest bright connected component (excluding extreme 1-pixel frame margin if mostly empty)
        val visited = BooleanArray(total)
        val queue = IntArray(total)
        var bestCount = 0
        var bestPixels: IntArray? = null

        val minArea = (total * 0.10f).toInt()
        val maxArea = (total * 0.94f).toInt()

        for (i in 0 until total) {
            if (!mask[i] || visited[i]) continue
            var head = 0
            var tail = 0
            queue[tail++] = i
            visited[i] = true
            var borderHits = 0

            while (head < tail) {
                val cur = queue[head++]
                val cx = cur % w
                val cy = cur / w
                if (cx == 0 || cy == 0 || cx == w - 1 || cy == h - 1) borderHits++

                if (cx > 0) {
                    val n = cur - 1
                    if (mask[n] && !visited[n]) {
                        visited[n] = true; queue[tail++] = n
                    }
                }
                if (cx < w - 1) {
                    val n = cur + 1
                    if (mask[n] && !visited[n]) {
                        visited[n] = true; queue[tail++] = n
                    }
                }
                if (cy > 0) {
                    val n = cur - w
                    if (mask[n] && !visited[n]) {
                        visited[n] = true; queue[tail++] = n
                    }
                }
                if (cy < h - 1) {
                    val n = cur + w
                    if (mask[n] && !visited[n]) {
                        visited[n] = true; queue[tail++] = n
                    }
                }
            }

            if (tail in minArea..maxArea && tail > bestCount) {
                // Reject bright sky/wall touching almost the entire frame border
                val borderRatio = borderHits.toFloat() / (2 * (w + h))
                if (borderRatio < 0.72f) {
                    bestCount = tail
                    bestPixels = queue.copyOf(tail)
                }
            }
        }

        val comp = bestPixels ?: return detectEdgeFallback(blurred, w, h)

        // 4. Collect boundary pixels of the winning component for fast convex hull
        val boundary = ArrayList<Pt>(comp.size / 4)
        for (idx in comp) {
            val x = idx % w
            val y = idx / w
            val isEdge = x == 0 || y == 0 || x == w - 1 || y == h - 1 ||
                !mask[idx - 1] || !mask[idx + 1] || !mask[idx - w] || !mask[idx + w]
            if (isEdge) boundary.add(Pt(x.toFloat(), y.toFloat()))
        }
        if (boundary.size < 12) return null

        val hull = convexHull(boundary)
        if (hull.size < 4) return null

        val quadPts = fitQuadrilateral(hull) ?: return null
        val ordered = orderCorners(quadPts) ?: return null

        // Sanity check: quad area and aspect plausibility
        val area = polygonArea(ordered)
        if (area < total * 0.10f || area > total * 0.96f) return null

        // Convert to normalized [0..1] CropQuad
        return CropQuad(
            topLeft = NormalizedPoint((ordered[0].x / (w - 1)).coerceIn(0f, 1f), (ordered[0].y / (h - 1)).coerceIn(0f, 1f)),
            topRight = NormalizedPoint((ordered[1].x / (w - 1)).coerceIn(0f, 1f), (ordered[1].y / (h - 1)).coerceIn(0f, 1f)),
            bottomRight = NormalizedPoint((ordered[2].x / (w - 1)).coerceIn(0f, 1f), (ordered[2].y / (h - 1)).coerceIn(0f, 1f)),
            bottomLeft = NormalizedPoint((ordered[3].x / (w - 1)).coerceIn(0f, 1f), (ordered[3].y / (h - 1)).coerceIn(0f, 1f)),
        )
    }

    /**
     * Secondary fallback for darker/tinted paper sheets or soft shadows using strong Sobel edges.
     */
    private fun detectEdgeFallback(blurred: IntArray, w: Int, h: Int): CropQuad? {
        val edgePoints = ArrayList<Pt>()
        val mags = IntArray(w * h)
        var sumMag = 0L
        var count = 0
        for (y in 2 until h - 2) {
            for (x in 2 until w - 2) {
                val gx = -blurred[(y - 1) * w + x - 1] + blurred[(y - 1) * w + x + 1] -
                    2 * blurred[y * w + x - 1] + 2 * blurred[y * w + x + 1] -
                    blurred[(y + 1) * w + x - 1] + blurred[(y + 1) * w + x + 1]
                val gy = -blurred[(y - 1) * w + x - 1] - 2 * blurred[(y - 1) * w + x] -
                    blurred[(y - 1) * w + x + 1] + blurred[(y + 1) * w + x - 1] +
                    2 * blurred[(y + 1) * w + x] + blurred[(y + 1) * w + x + 1]
                val mag = abs(gx) + abs(gy)
                mags[y * w + x] = mag
                sumMag += mag
                count++
            }
        }
        val meanMag = if (count > 0) sumMag / count else return null
        val edgeThresh = (meanMag * 2.6f).coerceAtLeast(85f)
        for (y in 2 until h - 2) {
            for (x in 2 until w - 2) {
                if (mags[y * w + x] >= edgeThresh) {
                    edgePoints.add(Pt(x.toFloat(), y.toFloat()))
                }
            }
        }
        if (edgePoints.size < 40) return null

        val hull = convexHull(edgePoints)
        if (hull.size < 4) return null
        val quadPts = fitQuadrilateral(hull) ?: return null
        val ordered = orderCorners(quadPts) ?: return null
        val area = polygonArea(ordered)
        val total = (w * h).toFloat()
        if (area < total * 0.14f || area > total * 0.94f) return null

        return CropQuad(
            topLeft = NormalizedPoint((ordered[0].x / (w - 1)).coerceIn(0f, 1f), (ordered[0].y / (h - 1)).coerceIn(0f, 1f)),
            topRight = NormalizedPoint((ordered[1].x / (w - 1)).coerceIn(0f, 1f), (ordered[1].y / (h - 1)).coerceIn(0f, 1f)),
            bottomRight = NormalizedPoint((ordered[2].x / (w - 1)).coerceIn(0f, 1f), (ordered[2].y / (h - 1)).coerceIn(0f, 1f)),
            bottomLeft = NormalizedPoint((ordered[3].x / (w - 1)).coerceIn(0f, 1f), (ordered[3].y / (h - 1)).coerceIn(0f, 1f)),
        )
    }

    /**
     * Smooths jitter between consecutive camera frames using EMA interpolation.
     */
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

    private data class Pt(val x: Float, val y: Float)

    private fun cross(o: Pt, a: Pt, b: Pt): Float =
        (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    private fun convexHull(points: List<Pt>): List<Pt> {
        if (points.size <= 3) return points
        val sorted = points.sortedWith(compareBy({ it.x }, { it.y }))
        val lower = ArrayList<Pt>()
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0f) {
                lower.removeAt(lower.lastIndex)
            }
            lower.add(p)
        }
        val upper = ArrayList<Pt>()
        for (i in sorted.lastIndex downTo 0) {
            val p = sorted[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0f) {
                upper.removeAt(upper.lastIndex)
            }
            upper.add(p)
        }
        lower.removeAt(lower.lastIndex)
        upper.removeAt(upper.lastIndex)
        lower.addAll(upper)
        return lower
    }

    /**
     * Picks the 4 hull vertices forming the largest-area inscribed quadrilateral
     * (fast greedy + refinement over convex hull vertices), which resists rounded
     * corners and slight perspective skew far better than simple min/max x±y.
     */
    private fun fitQuadrilateral(hull: List<Pt>): List<Pt>? {
        val n = hull.size
        if (n < 4) return null
        if (n == 4) return hull

        // Downsample hull if unusually dense
        val reduced = if (n > 28) {
            val step = n.toFloat() / 28f
            List(28) { i -> hull[(i * step).toInt().coerceIn(0, n - 1)] }
        } else hull

        val m = reduced.size
        // Seed using extreme diagonal sums/diffs
        val tlIdx = reduced.indices.minByOrNull { reduced[it].x + reduced[it].y } ?: 0
        val brIdx = reduced.indices.maxByOrNull { reduced[it].x + reduced[it].y } ?: m / 2
        val trIdx = reduced.indices.maxByOrNull { reduced[it].x - reduced[it].y } ?: m / 4
        val blIdx = reduced.indices.minByOrNull { reduced[it].x - reduced[it].y } ?: (3 * m) / 4

        val idx = intArrayOf(tlIdx, trIdx, brIdx, blIdx)
        // Iterative coordinate ascent: move each vertex along the hull to maximize quad area
        repeat(3) {
            for (k in 0..3) {
                var bestI = idx[k]
                var bestArea = polygonArea(idx.map { reduced[it] })
                for (cand in 0 until m) {
                    if (cand == idx[(k + 1) % 4] || cand == idx[(k + 2) % 4] || cand == idx[(k + 3) % 4]) continue
                    val prev = idx[k]
                    idx[k] = cand
                    val area = polygonArea(idx.map { reduced[it] })
                    if (area > bestArea) {
                        bestArea = area
                        bestI = cand
                    }
                    idx[k] = prev
                }
                idx[k] = bestI
            }
        }
        return idx.map { reduced[it] }
    }

    private fun orderCorners(pts: List<Pt>): List<Pt>? {
        if (pts.size != 4) return null
        val cx = pts.sumOf { it.x.toDouble() }.toFloat() / 4f
        val cy = pts.sumOf { it.y.toDouble() }.toFloat() / 4f
        // Sort clockwise around centroid
        val sorted = pts.sortedBy { kotlin.math.atan2((it.y - cy).toDouble(), (it.x - cx).toDouble()) }
        // Rotate list so index 0 is top-left (smallest x + y)
        val tlPos = sorted.indices.minByOrNull { sorted[it].x + sorted[it].y } ?: 0
        val tl = sorted[tlPos]
        val tr = sorted[(tlPos + 1) % 4]
        val br = sorted[(tlPos + 2) % 4]
        val bl = sorted[(tlPos + 3) % 4]
        return listOf(tl, tr, br, bl)
    }

    private fun polygonArea(pts: List<Pt>): Float {
        if (pts.size < 3) return 0f
        var sum = 0f
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            sum += (a.x * b.y - b.x * a.y)
        }
        return abs(sum) * 0.5f
    }
}
