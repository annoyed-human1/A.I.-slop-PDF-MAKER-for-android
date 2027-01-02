package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.media.ExifInterface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.withRotation
import androidx.core.graphics.withTranslation
import com.example.R
import com.example.data.CropQuad
import com.example.data.FilterPreset
import com.example.data.MarkupItem
import com.example.data.MarkupTool
import com.example.data.NormalizedPoint
import com.example.data.OverlaySerializer
import com.example.data.PageEntity
import com.example.data.PageNumberConfig
import com.example.data.PageNumberPosition
import com.example.data.PageNumberStyle
import com.example.data.TextAlignMode
import com.example.data.TextBgStyle
import com.example.data.TextFontStyle
import com.example.data.TextOverlayItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object ImagePipeline {

    fun filterColorMatrix(preset: FilterPreset): ColorMatrix? = when (preset) {
        FilterPreset.ORIGINAL -> null
        FilterPreset.AUTO_COLOR -> ColorMatrix(
            floatArrayOf(
                1.14f, 0f, 0f, 0f, -10f,
                0f, 1.14f, 0f, 0f, -10f,
                0f, 0f, 1.14f, 0f, -8f,
                0f, 0f, 0f, 1f, 0f,
            )
        ).apply {
            val sat = ColorMatrix().apply { setSaturation(1.18f) }
            postConcat(sat)
        }

        FilterPreset.MAGIC_COLOR -> ColorMatrix(
            floatArrayOf(
                1.38f, 0f, 0f, 0f, -24f,
                0f, 1.38f, 0f, 0f, -24f,
                0f, 0f, 1.38f, 0f, -20f,
                0f, 0f, 0f, 1f, 0f,
            )
        ).apply {
            val sat = ColorMatrix().apply { setSaturation(1.38f) }
            postConcat(sat)
        }

        FilterPreset.GRAYSCALE -> ColorMatrix().apply {
            setSaturation(0f)
            val contrast = ColorMatrix(
                floatArrayOf(
                    1.22f, 0f, 0f, 0f, -14f,
                    0f, 1.22f, 0f, 0f, -14f,
                    0f, 0f, 1.22f, 0f, -14f,
                    0f, 0f, 0f, 1f, 0f,
                )
            )
            postConcat(contrast)
        }

        FilterPreset.CRISP_BW -> ColorMatrix().apply {
            setSaturation(0f)
            val bw = ColorMatrix(
                floatArrayOf(
                    2.6f, 0f, 0f, 0f, -195f,
                    0f, 2.6f, 0f, 0f, -195f,
                    0f, 0f, 2.6f, 0f, -195f,
                    0f, 0f, 0f, 1f, 0f,
                )
            )
            postConcat(bw)
        }

        FilterPreset.WHITEBOARD -> ColorMatrix(
            floatArrayOf(
                1.55f, 0f, 0f, 0f, -15f,
                0f, 1.55f, 0f, 0f, -15f,
                0f, 0f, 1.55f, 0f, -12f,
                0f, 0f, 0f, 1f, 0f,
            )
        ).apply {
            val sat = ColorMatrix().apply { setSaturation(1.25f) }
            postConcat(sat)
        }
    }

    fun decodeOrientedBitmap(path: String, maxDimension: Int = 1800): Bitmap? {
        val file = File(path)
        if (!file.exists()) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        val largest = max(bounds.outWidth, bounds.outHeight)
        while (largest / sample > maxDimension) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(path, decodeOpts) ?: return null

        val exifRotation = runCatching {
            when (ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }.getOrDefault(0f)

        val oriented = if (exifRotation != 0f) {
            val matrix = Matrix().apply { postRotate(exifRotation) }
            val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
            if (rotated !== raw) raw.recycle()
            rotated
        } else {
            raw
        }

        val scaleDown = min(1f, maxDimension.toFloat() / max(oriented.width, oriented.height))
        return if (scaleDown < 0.99f) {
            val targetW = (oriented.width * scaleDown).roundToInt().coerceAtLeast(1)
            val targetH = (oriented.height * scaleDown).roundToInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(oriented, targetW, targetH, true)
            if (scaled !== oriented) oriented.recycle()
            scaled
        } else {
            oriented
        }
    }

    /**
     * Center-crops a saved JPEG file to match [targetWidthOverHeight] (e.g., 3/4 for portrait 4:3,
     * 9/16 for portrait 16:9, 1.0 for square). Skips re-encoding if already within 2.5% so native
     * 4:3 captures keep 100% original sensor quality.
     */
    fun cropFileToAspectRatio(path: String, targetWidthOverHeight: Float): Boolean {
        if (targetWidthOverHeight <= 0.1f) return false
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false

            val rot = when (ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
            val uprightW = if (rot == 90 || rot == 270) bounds.outHeight else bounds.outWidth
            val uprightH = if (rot == 90 || rot == 270) bounds.outWidth else bounds.outHeight
            val currentRatio = uprightW.toFloat() / uprightH.toFloat()
            val diff = kotlin.math.abs(currentRatio - targetWidthOverHeight) / targetWidthOverHeight
            if (diff <= 0.025f) return false

            val oriented = decodeOrientedBitmap(path, maxDimension = 3200) ?: return false
            val cropped = try {
                val bmpW = oriented.width
                val bmpH = oriented.height
                val bmpRatio = bmpW.toFloat() / bmpH.toFloat()
                val cropW: Int
                val cropH: Int
                if (bmpRatio > targetWidthOverHeight) {
                    cropH = bmpH
                    cropW = (bmpH * targetWidthOverHeight).roundToInt().coerceIn(1, bmpW)
                } else {
                    cropW = bmpW
                    cropH = (bmpW / targetWidthOverHeight).roundToInt().coerceIn(1, bmpH)
                }
                val startX = ((bmpW - cropW) / 2).coerceAtLeast(0)
                val startY = ((bmpH - cropH) / 2).coerceAtLeast(0)
                Bitmap.createBitmap(oriented, startX, startY, cropW, cropH)
            } finally {
                // Only recycle oriented later if cropped is a distinct instance
            }
            try {
                File(path).outputStream().use { out ->
                    cropped.compress(Bitmap.CompressFormat.JPEG, 95, out)
                }
                true
            } finally {
                if (cropped !== oriented) cropped.recycle()
                oriented.recycle()
            }
        }.getOrDefault(false)
    }

    fun applyPerspectiveWarp(source: Bitmap, quad: CropQuad): Bitmap {
        if (quad.isFullFrame()) return source
        val w = source.width.toFloat()
        val h = source.height.toFloat()

        val tl = floatArrayOf(quad.topLeft.x.coerceIn(0f, 1f) * w, quad.topLeft.y.coerceIn(0f, 1f) * h)
        val tr = floatArrayOf(quad.topRight.x.coerceIn(0f, 1f) * w, quad.topRight.y.coerceIn(0f, 1f) * h)
        val br = floatArrayOf(quad.bottomRight.x.coerceIn(0f, 1f) * w, quad.bottomRight.y.coerceIn(0f, 1f) * h)
        val bl = floatArrayOf(quad.bottomLeft.x.coerceIn(0f, 1f) * w, quad.bottomLeft.y.coerceIn(0f, 1f) * h)

        val topWidth = hypot(tr[0] - tl[0], tr[1] - tl[1])
        val bottomWidth = hypot(br[0] - bl[0], br[1] - bl[1])
        val leftHeight = hypot(bl[0] - tl[0], bl[1] - tl[1])
        val rightHeight = hypot(br[0] - tr[0], br[1] - tr[1])

        val dstW = max(topWidth, bottomWidth).roundToInt().coerceIn(64, source.width.coerceAtLeast(64))
        val dstH = max(leftHeight, rightHeight).roundToInt().coerceIn(64, source.height.coerceAtLeast(64))

        // Prefer real OpenCV cubic perspective warp when native engine is active
        if (OpenCvFallbackDetector.ensureInitialized()) {
            val warped = runCatching {
                val srcMat = org.opencv.core.Mat()
                val dstMat = org.opencv.core.Mat()
                val srcCorners = org.opencv.core.MatOfPoint2f(
                    org.opencv.core.Point(tl[0].toDouble(), tl[1].toDouble()),
                    org.opencv.core.Point(tr[0].toDouble(), tr[1].toDouble()),
                    org.opencv.core.Point(br[0].toDouble(), br[1].toDouble()),
                    org.opencv.core.Point(bl[0].toDouble(), bl[1].toDouble()),
                )
                val dstCorners = org.opencv.core.MatOfPoint2f(
                    org.opencv.core.Point(0.0, 0.0),
                    org.opencv.core.Point((dstW - 1).toDouble(), 0.0),
                    org.opencv.core.Point((dstW - 1).toDouble(), (dstH - 1).toDouble()),
                    org.opencv.core.Point(0.0, (dstH - 1).toDouble()),
                )
                val transform = org.opencv.imgproc.Imgproc.getPerspectiveTransform(srcCorners, dstCorners)
                try {
                    org.opencv.android.Utils.bitmapToMat(source, srcMat)
                    org.opencv.imgproc.Imgproc.warpPerspective(
                        srcMat,
                        dstMat,
                        transform,
                        org.opencv.core.Size(dstW.toDouble(), dstH.toDouble()),
                        org.opencv.imgproc.Imgproc.INTER_CUBIC,
                        org.opencv.core.Core.BORDER_CONSTANT,
                        org.opencv.core.Scalar(255.0, 255.0, 255.0, 255.0),
                    )
                    Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888).also { out ->
                        org.opencv.android.Utils.matToBitmap(dstMat, out)
                    }
                } finally {
                    transform.release()
                    dstCorners.release()
                    srcCorners.release()
                    dstMat.release()
                    srcMat.release()
                }
            }.getOrNull()
            if (warped != null) return warped
        }

        val srcPts = floatArrayOf(tl[0], tl[1], tr[0], tr[1], br[0], br[1], bl[0], bl[1])
        val dstPts = floatArrayOf(0f, 0f, dstW.toFloat(), 0f, dstW.toFloat(), dstH.toFloat(), 0f, dstH.toFloat())

        val matrix = Matrix()
        val ok = matrix.setPolyToPoly(srcPts, 0, dstPts, 0, 4)
        if (!ok) return source

        val output = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawColor(android.graphics.Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, matrix, paint)
        return output
    }

    fun applyRotation(source: Bitmap, degrees: Int): Bitmap {
        val norm = ((degrees % 360) + 360) % 360
        if (norm == 0) return source
        val matrix = Matrix().apply { postRotate(norm.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    fun applyFilter(source: Bitmap, preset: FilterPreset): Bitmap {
        val cm = filterColorMatrix(preset) ?: return source
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return output
    }

    suspend fun renderPageBitmap(
        context: Context,
        page: PageEntity,
        maxDimension: Int = 1400,
        includeOverlays: Boolean = true,
        overrideFilter: FilterPreset? = null,
        pageNumberText: String? = null,
        pageNumberConfig: PageNumberConfig? = null,
    ): Bitmap? = withContext(Dispatchers.IO) {
        val raw = decodeOrientedBitmap(page.originalImagePath, maxDimension) ?: return@withContext null
        val quad = OverlaySerializer.decodeCropQuad(page.cropQuadJson)
        val cropped = applyPerspectiveWarp(raw, quad)
        if (cropped !== raw) raw.recycle()

        val dewarped = if (quad.dewarpEnabled) {
            BookDewarpEngine.dewarpBookPage(cropped).also {
                if (it !== cropped) cropped.recycle()
            }
        } else {
            cropped
        }

        val rotated = applyRotation(dewarped, page.rotationDegrees)
        if (rotated !== dewarped) dewarped.recycle()

        val preset = overrideFilter ?: FilterPreset.fromName(page.filterPreset)
        val filtered = applyFilter(rotated, preset)
        if (filtered !== rotated) rotated.recycle()

        if (!includeOverlays) return@withContext filtered

        val mutable = if (filtered.isMutable) filtered else filtered.copy(Bitmap.Config.ARGB_8888, true).also {
            if (it !== filtered) filtered.recycle()
        }
        val canvas = Canvas(mutable)
        val markupItems = OverlaySerializer.decodeMarkupItems(page.markupItemsJson)
        markupItems.forEach { item ->
            drawMarkupOnCanvas(canvas, item, mutable.width.toFloat(), mutable.height.toFloat())
        }
        val textOverlays = OverlaySerializer.decodeTextOverlays(page.textOverlaysJson)
        textOverlays.forEach { item ->
            drawTextOverlayOnCanvas(context, canvas, item, mutable.width.toFloat(), mutable.height.toFloat())
        }
        if (!pageNumberText.isNullOrBlank() && pageNumberConfig != null && pageNumberConfig.enabled) {
            drawPageNumberOnCanvas(
                context = context,
                canvas = canvas,
                label = pageNumberText,
                config = pageNumberConfig,
                width = mutable.width.toFloat(),
                height = mutable.height.toFloat(),
            )
        }
        mutable
    }

    suspend fun renderRawUncroppedBitmap(
        path: String,
        maxDimension: Int = 1400,
    ): Bitmap? = withContext(Dispatchers.IO) {
        decodeOrientedBitmap(path, maxDimension)
    }

    fun drawMarkupOnCanvas(
        canvas: Canvas,
        item: MarkupItem,
        width: Float,
        height: Float,
    ) {
        if (item.points.isEmpty()) return
        val baseDim = min(width, height)
        val strokePx = (item.strokeWidthNorm * baseDim).coerceAtLeast(2f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = item.colorArgb.toInt()
            style = Paint.Style.STROKE
            strokeWidth = strokePx
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            if (item.tool == MarkupTool.HIGHLIGHTER) {
                alpha = 95
                strokeWidth = strokePx * 2.4f
                strokeCap = Paint.Cap.SQUARE
            }
        }

        fun toPx(pt: NormalizedPoint) = pt.x * width to pt.y * height

        when (item.tool) {
            MarkupTool.PEN, MarkupTool.HIGHLIGHTER, MarkupTool.ERASER -> {
                if (item.tool == MarkupTool.ERASER) return
                val path = Path()
                val (sx, sy) = toPx(item.points.first())
                path.moveTo(sx, sy)
                if (item.points.size == 1) {
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(sx, sy, paint.strokeWidth / 2f, paint)
                } else {
                    for (i in 1 until item.points.size) {
                        val (px, py) = toPx(item.points[i])
                        path.lineTo(px, py)
                    }
                    canvas.drawPath(path, paint)
                }
            }

            MarkupTool.LINE -> {
                val (x1, y1) = toPx(item.points.first())
                val (x2, y2) = toPx(item.points.last())
                canvas.drawLine(x1, y1, x2, y2, paint)
            }

            MarkupTool.ARROW -> {
                val (x1, y1) = toPx(item.points.first())
                val (x2, y2) = toPx(item.points.last())
                canvas.drawLine(x1, y1, x2, y2, paint)
                val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
                val headLen = (strokePx * 4.2f).coerceAtLeast(18f)
                val a1 = angle + Math.toRadians(150.0)
                val a2 = angle - Math.toRadians(150.0)
                canvas.drawLine(
                    x2, y2,
                    (x2 + headLen * cos(a1)).toFloat(),
                    (y2 + headLen * sin(a1)).toFloat(),
                    paint,
                )
                canvas.drawLine(
                    x2, y2,
                    (x2 + headLen * cos(a2)).toFloat(),
                    (y2 + headLen * sin(a2)).toFloat(),
                    paint,
                )
            }

            MarkupTool.RECT -> {
                val (x1, y1) = toPx(item.points.first())
                val (x2, y2) = toPx(item.points.last())
                val rect = RectF(min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2))
                canvas.drawRoundRect(rect, strokePx * 0.8f, strokePx * 0.8f, paint)
            }

            MarkupTool.CIRCLE -> {
                val (x1, y1) = toPx(item.points.first())
                val (x2, y2) = toPx(item.points.last())
                val rect = RectF(min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2))
                canvas.drawOval(rect, paint)
            }
        }
    }

    private fun resolveTypeface(context: Context, style: TextFontStyle): Typeface = when (style) {
        TextFontStyle.SANS -> ResourcesCompat.getFont(context, R.font.plus_jakarta_sans) ?: Typeface.SANS_SERIF
        TextFontStyle.SERIF -> ResourcesCompat.getFont(context, R.font.playfair_display) ?: Typeface.SERIF
        TextFontStyle.MONO -> ResourcesCompat.getFont(context, R.font.jetbrains_mono) ?: Typeface.MONOSPACE
        TextFontStyle.DISPLAY -> Typeface.create(
            ResourcesCompat.getFont(context, R.font.plus_jakarta_sans) ?: Typeface.SANS_SERIF,
            Typeface.BOLD,
        )
    }

    fun drawTextOverlayOnCanvas(
        context: Context,
        canvas: Canvas,
        item: TextOverlayItem,
        width: Float,
        height: Float,
    ) {
        if (item.text.isBlank()) return
        val baseSize = (min(width, height) * 0.055f) * item.scale.coerceIn(0.4f, 4.0f)
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = item.colorArgb.toInt()
            textSize = baseSize
            typeface = resolveTypeface(context, item.fontStyle)
            isFakeBoldText = item.fontStyle == TextFontStyle.DISPLAY
        }
        val maxTextWidth = (width * 0.82f).roundToInt().coerceAtLeast(100)
        val alignment = when (item.alignMode) {
            TextAlignMode.LEFT -> Layout.Alignment.ALIGN_NORMAL
            TextAlignMode.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlignMode.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
        }

        val lines = item.text.split("\n")
        val contentWidth = lines.maxOf { textPaint.measureText(it) }
            .roundToInt()
            .coerceIn(40, maxTextWidth)

        val layout = StaticLayout.Builder.obtain(item.text, 0, item.text.length, textPaint, contentWidth)
            .setAlignment(alignment)
            .setIncludePad(true)
            .build()

        val padH = baseSize * 0.55f
        val padV = baseSize * 0.30f
        val boxW = layout.width + padH * 2f
        val boxH = layout.height + padV * 2f
        val rect = RectF(-boxW / 2f, -boxH / 2f, boxW / 2f, boxH / 2f)
        val radius = baseSize * 0.35f

        val cx = item.x * width
        val cy = item.y * height

        canvas.withTranslation(cx, cy) {
            withRotation(item.rotation) {
                when (item.bgStyle) {
                    TextBgStyle.NONE -> Unit
                    TextBgStyle.SOLID -> {
                        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = item.bgColorArgb.toInt()
                            style = Paint.Style.FILL
                        }
                        drawRoundRect(rect, radius, radius, bgPaint)
                    }
                    TextBgStyle.TRANSLUCENT -> {
                        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = item.bgColorArgb.toInt()
                            alpha = 145
                            style = Paint.Style.FILL
                        }
                        drawRoundRect(rect, radius, radius, bgPaint)
                    }
                    TextBgStyle.OUTLINE -> {
                        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = item.bgColorArgb.toInt()
                            style = Paint.Style.STROKE
                            strokeWidth = (baseSize * 0.1f).coerceAtLeast(2f)
                        }
                        drawRoundRect(rect, radius, radius, bgPaint)
                    }
                }
                withTranslation(-layout.width / 2f, -layout.height / 2f) {
                    layout.draw(this)
                }
            }
        }
    }

    fun drawPageNumberOnCanvas(
        context: Context,
        canvas: Canvas,
        label: String,
        config: PageNumberConfig,
        width: Float,
        height: Float,
    ) {
        if (label.isBlank()) return
        val baseDim = min(width, height)
        val textSizePx = (baseDim * 0.032f * config.sizeScale.coerceIn(0.65f, 1.8f)).coerceAtLeast(14f)
        val marginX = baseDim * 0.042f
        val marginY = baseDim * 0.042f
        val padH = textSizePx * 0.62f
        val padV = textSizePx * 0.34f

        val isLightTint = run {
            val c = config.colorArgb.toInt()
            val lum = (android.graphics.Color.red(c) * 299 +
                android.graphics.Color.green(c) * 587 +
                android.graphics.Color.blue(c) * 114) / 1000
            lum > 180
        }

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            typeface = Typeface.create(
                ResourcesCompat.getFont(context, R.font.plus_jakarta_sans) ?: Typeface.SANS_SERIF,
                Typeface.BOLD,
            )
            color = when (config.style) {
                PageNumberStyle.PILL -> if (isLightTint) android.graphics.Color.rgb(24, 27, 32) else android.graphics.Color.WHITE
                PageNumberStyle.OUTLINE, PageNumberStyle.MINIMAL -> config.colorArgb.toInt()
            }
            textAlign = Paint.Align.CENTER
        }

        val textWidth = textPaint.measureText(label)
        val fm = textPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val boxW = textWidth + padH * 2f
        val boxH = textHeight + padV * 2f

        val cx = when (config.position) {
            PageNumberPosition.TOP_LEFT, PageNumberPosition.BOTTOM_LEFT -> marginX + boxW / 2f
            PageNumberPosition.TOP_CENTER, PageNumberPosition.BOTTOM_CENTER -> width / 2f
            PageNumberPosition.TOP_RIGHT, PageNumberPosition.BOTTOM_RIGHT -> width - marginX - boxW / 2f
        }
        val cy = when (config.position) {
            PageNumberPosition.TOP_LEFT, PageNumberPosition.TOP_CENTER, PageNumberPosition.TOP_RIGHT -> marginY + boxH / 2f
            PageNumberPosition.BOTTOM_LEFT, PageNumberPosition.BOTTOM_CENTER, PageNumberPosition.BOTTOM_RIGHT -> height - marginY - boxH / 2f
        }

        val rect = RectF(cx - boxW / 2f, cy - boxH / 2f, cx + boxW / 2f, cy + boxH / 2f)
        val radius = boxH / 2f

        when (config.style) {
            PageNumberStyle.PILL -> {
                val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = config.colorArgb.toInt()
                    alpha = 228
                    style = Paint.Style.FILL
                }
                canvas.drawRoundRect(rect, radius, radius, bgPaint)
            }
            PageNumberStyle.OUTLINE -> {
                val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (isLightTint) android.graphics.Color.argb(140, 20, 22, 26) else android.graphics.Color.argb(215, 255, 255, 255)
                    style = Paint.Style.FILL
                }
                val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = config.colorArgb.toInt()
                    style = Paint.Style.STROKE
                    strokeWidth = (textSizePx * 0.11f).coerceAtLeast(2f)
                }
                canvas.drawRoundRect(rect, radius, radius, fillPaint)
                canvas.drawRoundRect(rect, radius, radius, strokePaint)
            }
            PageNumberStyle.MINIMAL -> {
                // Subtle shadow ensures legibility even over busy backgrounds
                textPaint.setShadowLayer(textSizePx * 0.22f, 0f, textSizePx * 0.06f, if (isLightTint) android.graphics.Color.argb(160, 0, 0, 0) else android.graphics.Color.argb(160, 255, 255, 255))
            }
        }

        val baseline = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, cx, baseline, textPaint)
    }
}
