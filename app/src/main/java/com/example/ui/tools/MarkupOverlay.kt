package com.example.ui.tools

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.AutoFixNormal
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.CropSquare
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.FormatColorFill
import androidx.compose.material.icons.outlined.HorizontalRule
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.MarkupItem
import com.example.data.MarkupTool
import com.example.data.NormalizedPoint
import com.example.data.OverlaySerializer
import com.example.data.PageEntity
import com.example.engine.ImagePipeline
import com.example.ui.theme.OverlayPalette
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun MarkupOverlay(
    page: PageEntity,
    onSave: (List<MarkupItem>) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    var baseBitmap by remember(page.id, page.originalImagePath, page.cropQuadJson, page.rotationDegrees, page.filterPreset) {
        mutableStateOf<Bitmap?>(null)
    }

    val items = remember(page.id) {
        mutableStateListOf<MarkupItem>().apply {
            addAll(OverlaySerializer.decodeMarkupItems(page.markupItemsJson))
        }
    }
    val redoStack = remember(page.id) { mutableStateListOf<MarkupItem>() }

    var activeTool by remember { mutableStateOf(MarkupTool.PEN) }
    var activeColor by remember { mutableStateOf(OverlayPalette[2]) } // Vermilion coral
    var strokeNorm by remember { mutableFloatStateOf(0.010f) }
    var currentDraft by remember { mutableStateOf<MarkupItem?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(page.id, page.originalImagePath, page.cropQuadJson, page.rotationDegrees, page.filterPreset) {
        baseBitmap = ImagePipeline.renderPageBitmap(
            context = context,
            page = page,
            maxDimension = 1400,
            includeOverlays = false,
        )
    }

    BackHandler(onBack = onCancel)

    fun fitRect(bmp: Bitmap?, size: IntSize): Rect {
        if (bmp == null || size.width <= 0 || size.height <= 0) return Rect.Zero
        val pad = 20f
        val scale = min(
            (size.width - pad * 2f).coerceAtLeast(10f) / bmp.width.toFloat(),
            (size.height - pad * 2f).coerceAtLeast(10f) / bmp.height.toFloat(),
        )
        val w = bmp.width * scale
        val h = bmp.height * scale
        return Rect(Offset((size.width - w) / 2f, (size.height - h) / 2f), Size(w, h))
    }

    fun eraseNear(pt: NormalizedPoint) {
        val threshold = 0.055f
        val toRemove = items.lastOrNull { item ->
            item.points.any { hypot(it.x - pt.x, it.y - pt.y) < threshold }
        }
        if (toRemove != null) {
            items.remove(toRemove)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0E1014))
            .testTag("markup_overlay"),
    ) {
        // Top Action Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onCancel, modifier = Modifier.testTag("markup_cancel_btn")) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_cancel), tint = Color.White)
            }
            Text(
                text = stringResource(R.string.tool_markup),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = {
                    if (items.isNotEmpty()) {
                        redoStack.add(items.removeAt(items.lastIndex))
                    }
                },
                enabled = items.isNotEmpty(),
                modifier = Modifier.testTag("markup_undo_btn"),
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.Undo,
                    contentDescription = stringResource(R.string.cd_undo),
                    tint = if (items.isNotEmpty()) Color.White else Color.White.copy(alpha = 0.35f),
                )
            }
            IconButton(
                onClick = {
                    if (redoStack.isNotEmpty()) {
                        items.add(redoStack.removeAt(redoStack.lastIndex))
                    }
                },
                enabled = redoStack.isNotEmpty(),
                modifier = Modifier.testTag("markup_redo_btn"),
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.Redo,
                    contentDescription = stringResource(R.string.cd_redo),
                    tint = if (redoStack.isNotEmpty()) Color.White else Color.White.copy(alpha = 0.35f),
                )
            }
            IconButton(
                onClick = {
                    items.clear()
                    redoStack.clear()
                },
                enabled = items.isNotEmpty(),
                modifier = Modifier.testTag("markup_clear_btn"),
            ) {
                Icon(
                    Icons.Outlined.DeleteSweep,
                    contentDescription = stringResource(R.string.action_clear),
                    tint = if (items.isNotEmpty()) Color.White else Color.White.copy(alpha = 0.35f),
                )
            }
            Spacer(Modifier.width(4.dp))
            Button(
                onClick = { onSave(items.toList()) },
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.testTag("markup_save_btn"),
            ) {
                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.action_done))
            }
        }

        // Drawing Stage
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { canvasSize = it }
                .pointerInput(activeTool, activeColor, strokeNorm, baseBitmap, canvasSize) {
                    detectDragGestures(
                        onDragStart = { start ->
                            val rect = fitRect(baseBitmap, canvasSize)
                            if (rect.width <= 0f) return@detectDragGestures
                            val nx = ((start.x - rect.left) / rect.width).coerceIn(0f, 1f)
                            val ny = ((start.y - rect.top) / rect.height).coerceIn(0f, 1f)
                            val pt = NormalizedPoint(nx, ny)
                            if (activeTool == MarkupTool.ERASER) {
                                eraseNear(pt)
                            } else {
                                redoStack.clear()
                                currentDraft = MarkupItem(
                                    tool = activeTool,
                                    colorArgb = activeColor.toArgb().toLong() and 0xFFFFFFFFL,
                                    strokeWidthNorm = strokeNorm,
                                    points = listOf(pt),
                                )
                            }
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val rect = fitRect(baseBitmap, canvasSize)
                            if (rect.width <= 0f) return@detectDragGestures
                            val nx = ((change.position.x - rect.left) / rect.width).coerceIn(0f, 1f)
                            val ny = ((change.position.y - rect.top) / rect.height).coerceIn(0f, 1f)
                            val pt = NormalizedPoint(nx, ny)
                            if (activeTool == MarkupTool.ERASER) {
                                eraseNear(pt)
                            } else {
                                val draft = currentDraft ?: return@detectDragGestures
                                currentDraft = if (draft.tool == MarkupTool.PEN || draft.tool == MarkupTool.HIGHLIGHTER) {
                                    draft.copy(points = draft.points + pt)
                                } else {
                                    draft.copy(points = listOf(draft.points.first(), pt))
                                }
                            }
                        },
                        onDragEnd = {
                            currentDraft?.let { draft ->
                                if (draft.points.isNotEmpty()) items.add(draft)
                            }
                            currentDraft = null
                        },
                        onDragCancel = { currentDraft = null },
                    )
                },
        ) {
            val bmp = baseBitmap
            if (bmp != null) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val rect = fitRect(bmp, IntSize(size.width.roundToInt(), size.height.roundToInt()))
                    drawImage(
                        image = bmp.asImageBitmap(),
                        dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                        dstSize = IntSize(rect.width.roundToInt(), rect.height.roundToInt()),
                    )

                    val native = drawContext.canvas.nativeCanvas
                    native.save()
                    native.translate(rect.left, rect.top)
                    native.clipRect(0f, 0f, rect.width, rect.height)
                    items.forEach { item ->
                        ImagePipeline.drawMarkupOnCanvas(native, item, rect.width, rect.height)
                    }
                    currentDraft?.let { draft ->
                        ImagePipeline.drawMarkupOnCanvas(native, draft, rect.width, rect.height)
                    }
                    native.restore()
                }
            }
        }

        // Bottom Controls (Tools + Color + Thickness)
        Surface(
            color = Color(0xFF171A21),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(vertical = 12.dp),
            ) {
                // Tool Selector
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val toolConfigs = listOf(
                        MarkupTool.PEN to Icons.Outlined.Draw,
                        MarkupTool.HIGHLIGHTER to Icons.Outlined.FormatColorFill,
                        MarkupTool.LINE to Icons.Outlined.HorizontalRule,
                        MarkupTool.ARROW to Icons.AutoMirrored.Rounded.ArrowForward,
                        MarkupTool.RECT to Icons.Outlined.CropSquare,
                        MarkupTool.CIRCLE to Icons.Outlined.Circle,
                        MarkupTool.ERASER to Icons.Outlined.AutoFixNormal,
                    )
                    items(toolConfigs) { (tool, icon) ->
                        val selected = tool == activeTool
                        Surface(
                            onClick = { activeTool = tool },
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.08f),
                            modifier = Modifier.testTag("markup_tool_${tool.name.lowercase()}"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = tool.label,
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = tool.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                // Swatches + Thickness Slider
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(OverlayPalette) { swatch ->
                            val selected = swatch == activeColor
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                                    .clickable { activeColor = swatch },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Surface(
                                        shape = CircleShape,
                                        color = Color.Transparent,
                                        border = BorderStroke(2.5.dp, Color.White),
                                        modifier = Modifier.size(34.dp),
                                    ) {}
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Stroke",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                    Spacer(Modifier.width(12.dp))
                    Slider(
                        value = strokeNorm,
                        onValueChange = { strokeNorm = it },
                        valueRange = 0.004f..0.028f,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size((strokeNorm * 900f).dp.coerceIn(8.dp, 26.dp))
                            .clip(CircleShape)
                            .background(activeColor),
                    )
                }
            }
        }
    }
}
