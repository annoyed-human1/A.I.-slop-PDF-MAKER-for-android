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
    ): Bitmap? = withContext(Dispatchers.IO) {
        val raw = decodeOrientedBitmap(page.originalImagePath, maxDimension) ?: return@withContext null
        val quad = OverlaySerializer.decodeCropQuad(page.cropQuadJson)
        val cropped = applyPerspectiveWarp(raw, quad)
        if (cropped !== raw) raw.recycle()

        val rotated = applyRotation(cropped, page.rotationDegrees)
        if (rotated !== cropped) cropped.recycle()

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
}
