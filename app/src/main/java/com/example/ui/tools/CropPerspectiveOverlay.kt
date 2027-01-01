package com.example.ui.tools

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.example.engine.DocumentCornerDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.CropQuad
import com.example.data.NormalizedPoint
import com.example.data.OverlaySerializer
import com.example.data.PageEntity
import com.example.data.ScanEngineMode
import com.example.engine.ImagePipeline
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun CropPerspectiveOverlay(
    page: PageEntity,
    onApply: (CropQuad) -> Unit,
    onCancel: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var rawBitmap by remember(page.id, page.originalImagePath) { mutableStateOf<Bitmap?>(null) }
    var quad by remember(page.id) { mutableStateOf(OverlaySerializer.decodeCropQuad(page.cropQuadJson)) }
    var activeCornerIndex by remember { mutableIntStateOf(-1) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var detectMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(page.id, page.originalImagePath) {
        rawBitmap = ImagePipeline.renderRawUncroppedBitmap(page.originalImagePath, 1400)
    }

    BackHandler(onBack = onCancel)

    val coralColor = MaterialTheme.colorScheme.primary

    fun fitImageRect(bmp: Bitmap?, size: IntSize): Rect {
        if (bmp == null || size.width <= 0 || size.height <= 0) return Rect.Zero
        val pad = 36f
        val availW = (size.width - pad * 2f).coerceAtLeast(10f)
        val availH = (size.height - pad * 2f).coerceAtLeast(10f)
        val scale = min(availW / bmp.width.toFloat(), availH / bmp.height.toFloat())
        val drawW = bmp.width * scale
        val drawH = bmp.height * scale
        val left = (size.width - drawW) / 2f
        val top = (size.height - drawH) / 2f
        return Rect(Offset(left, top), Size(drawW, drawH))
    }

    fun applyAspectPreset(ratio: Float?) {
        if (ratio == null) {
            quad = CropQuad.FULL
            return
        }
        val bmp = rawBitmap ?: return
        val imgRatio = bmp.width.toFloat() / bmp.height.toFloat()
        val (wNorm, hNorm) = if (imgRatio > ratio) {
            (ratio / imgRatio).coerceIn(0.25f, 1f) to 0.92f
        } else {
            0.92f to (imgRatio / ratio).coerceIn(0.25f, 1f)
        }
        val dx = (1f - wNorm) / 2f
        val dy = (1f - hNorm) / 2f
        quad = CropQuad(
            topLeft = NormalizedPoint(dx, dy),
            topRight = NormalizedPoint(1f - dx, dy),
            bottomRight = NormalizedPoint(1f - dx, 1f - dy),
            bottomLeft = NormalizedPoint(dx, 1f - dy),
            dewarpEnabled = quad.dewarpEnabled,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0E1014))
            .testTag("crop_overlay"),
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(
                onClick = onCancel,
                modifier = Modifier.testTag("crop_cancel_btn"),
            ) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_cancel), tint = Color.White)
            }

            Text(
                text = "Resize & Adjust Corners",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
            )

            TextButton(
                onClick = { quad = CropQuad.FULL },
                modifier = Modifier.testTag("crop_reset_btn"),
            ) {
                Icon(Icons.Rounded.RestartAlt, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.action_reset), color = Color.White)
            }
        }

        // Interactive Canvas
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { containerSize = it }
                .pointerInput(rawBitmap, containerSize) {
                    detectDragGestures(
                        onDragStart = { start ->
                            val rect = fitImageRect(rawBitmap, containerSize)
                            if (rect.width <= 0f) return@detectDragGestures
                            val pts = quad.asPoints().map {
                                Offset(rect.left + it.x * rect.width, rect.top + it.y * rect.height)
                            }
                            val closestIdx = pts.indices.minByOrNull { idx ->
                                hypot(pts[idx].x - start.x, pts[idx].y - start.y)
                            } ?: -1
                            val dist = if (closestIdx >= 0) {
                                hypot(pts[closestIdx].x - start.x, pts[closestIdx].y - start.y)
                            } else Float.MAX_VALUE
                            if (dist < 140f) {
                                activeCornerIndex = closestIdx
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        },
                        onDrag = { change, _ ->
                            if (activeCornerIndex < 0) return@detectDragGestures
                            change.consume()
                            val rect = fitImageRect(rawBitmap, containerSize)
                            if (rect.width <= 0f || rect.height <= 0f) return@detectDragGestures
                            val nx = ((change.position.x - rect.left) / rect.width).coerceIn(0f, 1f)
                            val ny = ((change.position.y - rect.top) / rect.height).coerceIn(0f, 1f)
                            val p = NormalizedPoint(nx, ny)
                            quad = when (activeCornerIndex) {
                                0 -> quad.copy(topLeft = p)
                                1 -> quad.copy(topRight = p)
                                2 -> quad.copy(bottomRight = p)
                                3 -> quad.copy(bottomLeft = p)
                                else -> quad
                            }
                        },
                        onDragEnd = { activeCornerIndex = -1 },
                        onDragCancel = { activeCornerIndex = -1 },
                    )
                },
        ) {
            val bmp = rawBitmap
            if (bmp != null) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val rect = fitImageRect(bmp, IntSize(size.width.roundToInt(), size.height.roundToInt()))
                    val imgBitmap = bmp.asImageBitmap()
                    drawImage(
                        image = imgBitmap,
                        dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                        dstSize = IntSize(rect.width.roundToInt(), rect.height.roundToInt()),
                    )

                    val pts = quad.asPoints().map {
                        Offset(rect.left + it.x * rect.width, rect.top + it.y * rect.height)
                    }

                    // Dim outside polygon
                    val polyPath = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        lineTo(pts[1].x, pts[1].y)
                        lineTo(pts[2].x, pts[2].y)
                        lineTo(pts[3].x, pts[3].y)
                        close()
                    }
                    val outerPath = Path().apply {
                        addRect(rect)
                        addPath(polyPath)
                        fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
                    }
                    drawPath(outerPath, color = Color.Black.copy(alpha = 0.56f))

                    // Subtle grid inside quad
                    for (t in listOf(1f / 3f, 2f / 3f)) {
                        val topMid = Offset(
                            pts[0].x + (pts[1].x - pts[0].x) * t,
                            pts[0].y + (pts[1].y - pts[0].y) * t,
                        )
                        val botMid = Offset(
                            pts[3].x + (pts[2].x - pts[3].x) * t,
                            pts[3].y + (pts[2].y - pts[3].y) * t,
                        )
                        drawLine(Color.White.copy(alpha = 0.35f), topMid, botMid, 1.dp.toPx())

                        val leftMid = Offset(
                            pts[0].x + (pts[3].x - pts[0].x) * t,
                            pts[0].y + (pts[3].y - pts[0].y) * t,
                        )
                        val rightMid = Offset(
                            pts[1].x + (pts[2].x - pts[1].x) * t,
                            pts[1].y + (pts[2].y - pts[1].y) * t,
                        )
                        drawLine(Color.White.copy(alpha = 0.35f), leftMid, rightMid, 1.dp.toPx())
                    }

                    // Polygon border
                    drawPath(
                        path = polyPath,
                        color = coralColor,
                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
                    )

                    // Four draggable corner handles
                    pts.forEachIndexed { idx, pt ->
                        val active = idx == activeCornerIndex
                        drawCircle(
                            color = Color.White,
                            radius = if (active) 16.dp.toPx() else 12.dp.toPx(),
                            center = pt,
                        )
                        drawCircle(
                            color = coralColor,
                            radius = if (active) 16.dp.toPx() else 12.dp.toPx(),
                            center = pt,
                            style = Stroke(width = 3.dp.toPx()),
                        )
                        drawCircle(
                            color = coralColor,
                            radius = if (active) 5.dp.toPx() else 4.dp.toPx(),
                            center = pt,
                        )
                    }

                    // Zoomed magnifier loupe while dragging a corner
                    if (activeCornerIndex in 0..3) {
                        val normPt = quad.asPoints()[activeCornerIndex]
                        val screenPt = pts[activeCornerIndex]
                        val loupeRadius = 46.dp.toPx()
                        val loupeCenter = Offset(
                            x = screenPt.x.coerceIn(loupeRadius + 16f, size.width - loupeRadius - 16f),
                            y = (screenPt.y - loupeRadius * 2.2f).coerceAtLeast(loupeRadius + 24f),
                        )

                        val cropHalf = (min(bmp.width, bmp.height) * 0.08f).roundToInt().coerceAtLeast(24)
                        val srcCx = (normPt.x * bmp.width).roundToInt()
                        val srcCy = (normPt.y * bmp.height).roundToInt()
                        val srcLeft = (srcCx - cropHalf).coerceIn(0, (bmp.width - 1))
                        val srcTop = (srcCy - cropHalf).coerceIn(0, (bmp.height - 1))
                        val srcW = (cropHalf * 2).coerceAtMost(bmp.width - srcLeft).coerceAtLeast(1)
                        val srcH = (cropHalf * 2).coerceAtMost(bmp.height - srcTop).coerceAtLeast(1)

                        drawCircle(Color.Black, loupeRadius + 3.dp.toPx(), loupeCenter)
                        val loupeClip = Path().apply {
                            addOval(
                                Rect(
                                    loupeCenter.x - loupeRadius,
                                    loupeCenter.y - loupeRadius,
                                    loupeCenter.x + loupeRadius,
                                    loupeCenter.y + loupeRadius,
                                )
                            )
                        }
                        drawContext.canvas.save()
                        drawContext.canvas.clipPath(loupeClip)
                        drawImage(
                            image = imgBitmap,
                            srcOffset = IntOffset(srcLeft, srcTop),
                            srcSize = IntSize(srcW, srcH),
                            dstOffset = IntOffset(
                                (loupeCenter.x - loupeRadius).roundToInt(),
                                (loupeCenter.y - loupeRadius).roundToInt(),
                            ),
                            dstSize = IntSize((loupeRadius * 2).roundToInt(), (loupeRadius * 2).roundToInt()),
                        )
                        drawContext.canvas.restore()

                        // Crosshair
                        drawLine(coralColor, Offset(loupeCenter.x - 14f, loupeCenter.y), Offset(loupeCenter.x + 14f, loupeCenter.y), 2.dp.toPx())
                        drawLine(coralColor, Offset(loupeCenter.x, loupeCenter.y - 14f), Offset(loupeCenter.x, loupeCenter.y + 14f), 2.dp.toPx())
                        drawCircle(Color.White, loupeRadius, loupeCenter, style = Stroke(2.5.dp.toPx()))
                    }
                }
            }
        }

        // Bottom Controls
        Surface(
            color = Color(0xFF171A21),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                detectMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.8f),
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(bottom = 10.dp),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        onClick = {
                            val bmp = rawBitmap ?: return@Surface
                            scope.launch {
                                val detected = withContext(Dispatchers.Default) {
                                    DocumentCornerDetector.detectFromBitmapWithConfidence(bmp, ScanEngineMode.DOCUMENTS)
                                }
                                if (detected != null) {
                                    quad = detected.quad.copy(dewarpEnabled = quad.dewarpEnabled)
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    detectMessage = "DocAligner AI locked corners"
                                } else {
                                    detectMessage = "DocAligner AI found no document — drag corners manually or try OpenCV"
                                }
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = Color.White.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("crop_docaligner_detect_btn"),
                    ) {
                        Text(
                            text = "DocAligner",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier = Modifier.padding(vertical = 12.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }

                    Surface(
                        onClick = {
                            val bmp = rawBitmap ?: return@Surface
                            scope.launch {
                                val detected = withContext(Dispatchers.Default) {
                                    DocumentCornerDetector.detectFromBitmapWithConfidence(bmp, ScanEngineMode.EDGES)
                                }
                                if (detected != null) {
                                    quad = detected.quad.copy(dewarpEnabled = quad.dewarpEnabled)
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    detectMessage = "OpenCV locked sharp edges"
                                } else {
                                    detectMessage = "OpenCV found no sharp quad — drag corners manually or try DocAligner"
                                }
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = Color.White.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("crop_opencv_detect_btn"),
                    ) {
                        Text(
                            text = "OpenCV",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier = Modifier.padding(vertical = 12.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }

                    Surface(
                        onClick = {
                            val bmp = rawBitmap ?: return@Surface
                            detectMessage = "Asking Gemini AI for exact page corners…"
                            scope.launch {
                                try {
                                    val aiRes = com.example.engine.AiScanEngine.analyzeDocumentImage(bmp)
                                    val first = aiRes.documents.firstOrNull()
                                    if (first != null) {
                                        quad = first.cropQuad.copy(dewarpEnabled = quad.dewarpEnabled)
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        detectMessage = "Gemini AI locked: ${first.label} (${aiRes.qualityScore}/10)"
                                    } else {
                                        detectMessage = "AI didn't find page edges — drag corners manually"
                                    }
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    detectMessage = e.localizedMessage ?: "AI detect failed — try DocAligner or OpenCV"
                                }
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = coralColor.copy(alpha = 0.28f),
                        border = BorderStroke(1.dp, coralColor),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("crop_ai_detect_btn"),
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(Icons.Outlined.AutoFixHigh, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Gemini AI",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        onClick = {
                            val next = !quad.dewarpEnabled
                            quad = quad.copy(dewarpEnabled = next)
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            detectMessage = if (next) {
                                "Book dewarp ON — flattens curved text lines on save"
                            } else {
                                "Book dewarp OFF — flat perspective warp only"
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = if (quad.dewarpEnabled) coralColor else Color.White.copy(alpha = 0.12f),
                        border = BorderStroke(
                            1.dp,
                            if (quad.dewarpEnabled) coralColor else Color.White.copy(alpha = 0.25f),
                        ),
                        modifier = Modifier
                            .weight(1.2f)
                            .testTag("crop_dewarp_toggle_btn"),
                    ) {
                        Text(
                            text = if (quad.dewarpEnabled) "Book Dewarp ✓" else "Book Dewarp",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier = Modifier.padding(vertical = 12.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }

                    val presets = listOf(
                        "Full" to null,
                        "A4" to (210f / 297f),
                    )
                    presets.forEach { (label, ratio) ->
                        Surface(
                            onClick = {
                                detectMessage = null
                                applyAspectPreset(ratio)
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = Color.White.copy(alpha = 0.1f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                            modifier = Modifier.weight(0.9f),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier.padding(vertical = 12.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                Button(
                    onClick = { onApply(quad) },
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(vertical = 14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("crop_apply_btn"),
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Apply Crop & Perspective")
                }
            }
        }
    }
}
