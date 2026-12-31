package com.example.engine

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import com.example.data.ExportQuality
import com.example.data.PageEntity
import com.example.data.PageNumberConfig
import com.example.data.PageSizeOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

object PdfExportEngine {

    private const val A4_WIDTH_PT = 595
    private const val A4_HEIGHT_PT = 842
    private const val LETTER_WIDTH_PT = 612
    private const val LETTER_HEIGHT_PT = 792

    suspend fun exportToFile(
        context: Context,
        pages: List<PageEntity>,
        outputFile: File,
        pageSize: PageSizeOption,
        quality: ExportQuality,
        pageNumberConfig: PageNumberConfig = PageNumberConfig(),
        onProgress: (Float) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(pages.isNotEmpty()) { "Document has no pages to export" }
            outputFile.parentFile?.mkdirs()

            val pdf = PdfDocument()
            try {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                pages.forEachIndexed { index, page ->
                    val pageNumText = pageNumberConfig.textForPage(index, pages.size)
                    val bitmap = ImagePipeline.renderPageBitmap(
                        context = context,
                        page = page,
                        maxDimension = quality.maxDim,
                        includeOverlays = true,
                        pageNumberText = pageNumText,
                        pageNumberConfig = pageNumberConfig,
                    ) ?: return@forEachIndexed

                    val (pageW, pageH) = when (pageSize) {
                        PageSizeOption.FIT -> {
                            val maxPt = 1000f
                            val scale = min(maxPt / bitmap.width, maxPt / bitmap.height)
                            (bitmap.width * scale).roundToInt().coerceAtLeast(100) to
                                (bitmap.height * scale).roundToInt().coerceAtLeast(100)
                        }
                        PageSizeOption.A4 -> {
                            if (bitmap.width > bitmap.height) A4_HEIGHT_PT to A4_WIDTH_PT
                            else A4_WIDTH_PT to A4_HEIGHT_PT
                        }
                        PageSizeOption.LETTER -> {
                            if (bitmap.width > bitmap.height) LETTER_HEIGHT_PT to LETTER_WIDTH_PT
                            else LETTER_WIDTH_PT to LETTER_HEIGHT_PT
                        }
                    }

                    val info = PdfDocument.PageInfo.Builder(pageW, pageH, index + 1).create()
                    val pdfPage = pdf.startPage(info)
                    val canvas: Canvas = pdfPage.canvas
                    canvas.drawColor(Color.WHITE)

                    val fitScale = min(pageW.toFloat() / bitmap.width, pageH.toFloat() / bitmap.height)
                    val drawW = bitmap.width * fitScale
                    val drawH = bitmap.height * fitScale
                    val left = (pageW - drawW) / 2f
                    val top = (pageH - drawH) / 2f
                    canvas.drawBitmap(bitmap, null, RectF(left, top, left + drawW, top + drawH), paint)

                    pdf.finishPage(pdfPage)
                    bitmap.recycle()
                    onProgress((index + 1).toFloat() / pages.size)
                }

                FileOutputStream(outputFile).use { fos ->
                    pdf.writeTo(fos)
                }
            } finally {
                pdf.close()
            }
            outputFile
        }
    }

    suspend fun copyFileToUri(context: Context, file: File, targetUri: Uri): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openOutputStream(targetUri)?.use { out ->
                    file.inputStream().use { input ->
                        input.copyTo(out)
                    }
                } ?: error("Cannot open destination URI")
                Unit
            }
        }
}
