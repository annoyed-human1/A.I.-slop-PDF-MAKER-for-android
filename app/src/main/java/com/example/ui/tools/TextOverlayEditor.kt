package com.example.ui.tools

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatAlignLeft
import androidx.compose.material.icons.automirrored.outlined.FormatAlignRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FormatAlignCenter
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.R
import com.example.data.OverlaySerializer
import com.example.data.PageEntity
import com.example.data.TextAlignMode
import com.example.data.TextBgStyle
import com.example.data.TextFontStyle
import com.example.data.TextOverlayItem
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.OverlayPalette
import com.example.ui.theme.PlayfairDisplay
import com.example.ui.theme.PlusJakartaSans
import kotlin.math.hypot
import kotlin.math.min

@Composable
fun TextOverlayStudio(
    page: PageEntity,
    onSave: (List<TextOverlayItem>) -> Unit,
    onCancel: () -> Unit,
    pagePreviewContent: @Composable () -> Unit,
) {
    val items = remember(page.id) {
        mutableStateListOf<TextOverlayItem>().apply {
            addAll(OverlaySerializer.decodeTextOverlays(page.textOverlaysJson))
        }
    }

    var stageSize by remember { mutableStateOf(IntSize.Zero) }
    var editingItem by remember { mutableStateOf<TextOverlayItem?>(null) }
    var isNewDraft by remember { mutableStateOf(false) }
    var activeDraggingId by remember { mutableStateOf<String?>(null) }
    var overTrash by remember { mutableStateOf(false) }

    LaunchedEffect(page.id) {
        if (items.isEmpty()) {
            isNewDraft = true
            editingItem = TextOverlayItem(text = "")
        }
    }

    BackHandler(onBack = {
        if (editingItem != null) {
            editingItem = null
        } else {
            onCancel()
        }
    })

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0E1014))
            .testTag("text_overlay_studio"),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = onCancel, modifier = Modifier.testTag("text_studio_cancel_btn")) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_cancel), tint = Color.White)
                }
                Text(
                    text = "Text Stickers",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                )
                Button(
                    onClick = { onSave(items.toList()) },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("text_studio_done_btn"),
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_done))
                }
            }

            // Interactive Page Stage
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(16.dp)
                    .onSizeChanged { stageSize = it },
                contentAlignment = Alignment.Center,
            ) {
                pagePreviewContent()

                // Key each sticker by its stable ID so reordering/editing never glitches gestures
                items.forEach { item ->
                    keyedDraggableSticker(
                        item = item,
                        stageSize = stageSize,
                        isActive = activeDraggingId == item.id,
                        onGestureStart = {
                            activeDraggingId = item.id
                        },
                        onDragYCheck = { normY ->
                            overTrash = normY > 0.87f
                        },
                        onCommit = { newX, newY, newScale, newRotation, shouldDelete ->
                            val idx = items.indexOfFirst { it.id == item.id }
                            if (idx >= 0) {
                                if (shouldDelete) {
                                    items.removeAt(idx)
                                } else {
                                    items[idx] = items[idx].copy(
                                        x = newX,
                                        y = newY,
                                        scale = newScale,
                                        rotation = newRotation,
                                    )
                                }
                            }
                            activeDraggingId = null
                            overTrash = false
                        },
                        onTap = {
                            val current = items.firstOrNull { it.id == item.id } ?: item
                            isNewDraft = false
                            editingItem = current
                        },
                    )
                }

                // Trash drop zone while dragging
                this@Column.AnimatedVisibility(
                    visible = activeDraggingId != null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 18.dp)
                        .zIndex(20f),
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = if (overTrash) MaterialTheme.colorScheme.error else Color.Black.copy(alpha = 0.78f),
                        border = BorderStroke(
                            width = if (overTrash) 2.dp else 1.5.dp,
                            color = Color.White.copy(alpha = if (overTrash) 1f else 0.55f),
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.DeleteOutline, null, tint = Color.White, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.drag_to_delete),
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                            )
                        }
                    }
                }
            }

            // Bottom Hint & Add Button
            Surface(
                color = Color(0xFF171A21),
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Drag to move · Pinch to resize & rotate · Tap to edit",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(12.dp))
                    Button(
                        onClick = {
                            isNewDraft = true
                            editingItem = TextOverlayItem(
                                text = "",
                                y = (0.35f + (items.size % 4) * 0.11f).coerceAtMost(0.75f),
                            )
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.testTag("add_another_text_btn"),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add Text")
                    }
                }
            }
        }

        // Instagram-style Fullscreen Text Composer Modal
        editingItem?.let { draft ->
            InstagramTextComposer(
                initial = draft,
                onDismiss = { editingItem = null },
                onConfirm = { updated ->
                    if (updated.text.trim().isEmpty()) {
                        if (!isNewDraft) items.removeAll { it.id == updated.id }
                    } else if (isNewDraft) {
                        items.add(updated.copy(text = updated.text.trim()))
                    } else {
                        val idx = items.indexOfFirst { it.id == updated.id }
                        if (idx >= 0) items[idx] = updated.copy(text = updated.text.trim())
                    }
                    editingItem = null
                },
            )
        }
    }
}

/**
 * Silky-smooth GPU-composited text sticker using a single unified gesture detector.
 * Eliminates layout thrash, stale closures, and tap/drag pointer conflicts.
 */
@Composable
private fun keyedDraggableSticker(
    item: TextOverlayItem,
    stageSize: IntSize,
    isActive: Boolean,
    onGestureStart: () -> Unit,
    onDragYCheck: (Float) -> Unit,
    onCommit: (newX: Float, newY: Float, newScale: Float, newRotation: Float, shouldDelete: Boolean) -> Unit,
    onTap: () -> Unit,
) {
    androidx.compose.runtime.key(item.id) {
        val touchSlop = LocalViewConfiguration.current.touchSlop
        val density = LocalDensity.current.density

        // Local GPU-layer states mutated directly during gesture — zero lag or snap-back!
        var normX by remember { mutableFloatStateOf(item.x) }
        var normY by remember { mutableFloatStateOf(item.y) }
        var scale by remember { mutableFloatStateOf(item.scale) }
        var rotation by remember { mutableFloatStateOf(item.rotation) }

        // Keep local values synced when item updates externally (e.g., after re-editing text)
        LaunchedEffect(item.x, item.y, item.scale, item.rotation) {
            if (!isActive) {
                normX = item.x
                normY = item.y
                scale = item.scale
                rotation = item.rotation
            }
        }

        val currentStageSize by rememberUpdatedState(stageSize)
        val currentOnTap by rememberUpdatedState(onTap)
        val currentOnStart by rememberUpdatedState(onGestureStart)
        val currentOnDragYCheck by rememberUpdatedState(onDragYCheck)
        val currentOnCommit by rememberUpdatedState(onCommit)

        val baseFontSize = if (stageSize.width > 0) {
            (min(stageSize.width, stageSize.height) / density * 0.052f).coerceIn(14f, 34f)
        } else 20f

        val fontFamily = when (item.fontStyle) {
            TextFontStyle.SANS -> PlusJakartaSans
            TextFontStyle.SERIF -> PlayfairDisplay
            TextFontStyle.MONO -> JetBrainsMono
            TextFontStyle.DISPLAY -> PlusJakartaSans
        }
        val textAlign = when (item.alignMode) {
            TextAlignMode.LEFT -> TextAlign.Start
            TextAlignMode.CENTER -> TextAlign.Center
            TextAlignMode.RIGHT -> TextAlign.End
        }

        val fgColor = Color(item.colorArgb.toInt())
        val bgColor = Color(item.bgColorArgb.toInt())
        val shape = RoundedCornerShape(10.dp)

        Box(
            modifier = Modifier
                .zIndex(if (isActive) 15f else 5f)
                .graphicsLayer {
                    val s = currentStageSize
                    translationX = (normX - 0.5f) * s.width
                    translationY = (normY - 0.5f) * s.height
                    scaleX = scale
                    scaleY = scale
                    rotationZ = rotation
                }
                .pointerInput(item.id) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var startedDrag = false
                        var totalMoved = 0f
                        var localX = normX
                        var localY = normY
                        var localScale = scale
                        var localRotation = rotation

                        do {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount == 0) break

                            val zoomChange = event.calculateZoom()
                            val rotChange = event.calculateRotation()
                            val panChange = event.calculatePan()
                            val panDist = hypot(panChange.x, panChange.y)
                            totalMoved += panDist

                            val isMultiTouch = pressedCount > 1
                            if (!startedDrag && (isMultiTouch || totalMoved > touchSlop)) {
                                startedDrag = true
                                currentOnStart()
                            }

                            if (startedDrag) {
                                val s = currentStageSize
                                if (s.width > 0 && s.height > 0) {
                                    localX = (localX + panChange.x / s.width).coerceIn(0.04f, 0.96f)
                                    localY = (localY + panChange.y / s.height).coerceIn(0.04f, 0.98f)
                                    localScale = (localScale * zoomChange).coerceIn(0.45f, 3.8f)
                                    localRotation += rotChange

                                    normX = localX
                                    normY = localY
                                    scale = localScale
                                    rotation = localRotation

                                    currentOnDragYCheck(localY)
                                }
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })

                        if (startedDrag) {
                            val dropDelete = localY > 0.87f
                            currentOnCommit(localX, localY, localScale, localRotation, dropDelete)
                        } else {
                            currentOnTap()
                        }
                    }
                },
        ) {
            Surface(
                color = when (item.bgStyle) {
                    TextBgStyle.SOLID -> bgColor
                    TextBgStyle.TRANSLUCENT -> bgColor.copy(alpha = 0.58f)
                    else -> Color.Transparent
                },
                shape = shape,
                border = when {
                    isActive -> BorderStroke(1.5.dp, Color.White.copy(alpha = 0.75f))
                    item.bgStyle == TextBgStyle.OUTLINE -> BorderStroke(2.dp, bgColor)
                    else -> null
                },
            ) {
                Text(
                    text = item.text,
                    color = fgColor,
                    fontFamily = fontFamily,
                    fontWeight = if (item.fontStyle == TextFontStyle.DISPLAY) FontWeight.Bold else FontWeight.SemiBold,
                    fontSize = baseFontSize.sp,
                    textAlign = textAlign,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun InstagramTextComposer(
    initial: TextOverlayItem,
    onDismiss: () -> Unit,
    onConfirm: (TextOverlayItem) -> Unit,
) {
    var text by remember { mutableStateOf(initial.text) }
    var fontStyle by remember { mutableStateOf(initial.fontStyle) }
    var bgStyle by remember { mutableStateOf(initial.bgStyle) }
    var alignMode by remember { mutableStateOf(initial.alignMode) }
    var selectedSwatch by remember { mutableStateOf(Color(initial.bgColorArgb.toInt())) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    val fgColor = when (bgStyle) {
        TextBgStyle.SOLID -> if (selectedSwatch == Color.White) Color(0xFF141821) else Color.White
        TextBgStyle.TRANSLUCENT -> Color.White
        TextBgStyle.OUTLINE -> selectedSwatch
        TextBgStyle.NONE -> selectedSwatch
    }
    val fontFamily = when (fontStyle) {
        TextFontStyle.SANS -> PlusJakartaSans
        TextFontStyle.SERIF -> PlayfairDisplay
        TextFontStyle.MONO -> JetBrainsMono
        TextFontStyle.DISPLAY -> PlusJakartaSans
    }
    val textAlign = when (alignMode) {
        TextAlignMode.LEFT -> TextAlign.Start
        TextAlignMode.CENTER -> TextAlign.Center
        TextAlignMode.RIGHT -> TextAlign.End
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.86f))
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .testTag("ig_text_composer"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_cancel), tint = Color.White)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    onClick = {
                        alignMode = when (alignMode) {
                            TextAlignMode.LEFT -> TextAlignMode.CENTER
                            TextAlignMode.CENTER -> TextAlignMode.RIGHT
                            TextAlignMode.RIGHT -> TextAlignMode.LEFT
                        }
                    },
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.16f),
                ) {
                    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = when (alignMode) {
                                TextAlignMode.LEFT -> Icons.AutoMirrored.Outlined.FormatAlignLeft
                                TextAlignMode.CENTER -> Icons.Outlined.FormatAlignCenter
                                TextAlignMode.RIGHT -> Icons.AutoMirrored.Outlined.FormatAlignRight
                            },
                            contentDescription = "Text alignment",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Surface(
                    onClick = {
                        val all = TextBgStyle.entries
                        bgStyle = all[(all.indexOf(bgStyle) + 1) % all.size]
                    },
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White.copy(alpha = 0.16f),
                ) {
                    Text(
                        text = bgStyle.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            Button(
                onClick = {
                    onConfirm(
                        initial.copy(
                            text = text,
                            fontStyle = fontStyle,
                            bgStyle = bgStyle,
                            alignMode = alignMode,
                            colorArgb = fgColor.toArgb().toLong() and 0xFFFFFFFFL,
                            bgColorArgb = selectedSwatch.toArgb().toLong() and 0xFFFFFFFFL,
                        )
                    )
                },
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                modifier = Modifier.testTag("ig_text_confirm_btn"),
            ) {
                Text(stringResource(R.string.action_done))
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            val shape = RoundedCornerShape(14.dp)
            Surface(
                color = when (bgStyle) {
                    TextBgStyle.SOLID -> selectedSwatch
                    TextBgStyle.TRANSLUCENT -> selectedSwatch.copy(alpha = 0.58f)
                    else -> Color.Transparent
                },
                shape = shape,
                border = if (bgStyle == TextBgStyle.OUTLINE) BorderStroke(2.5.dp, selectedSwatch) else null,
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(min = 160.dp)
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (text.isEmpty()) {
                        Text(
                            text = stringResource(R.string.text_hint),
                            style = TextStyle(
                                color = fgColor.copy(alpha = 0.5f),
                                fontFamily = fontFamily,
                                fontSize = 26.sp,
                                fontWeight = if (fontStyle == TextFontStyle.DISPLAY) FontWeight.Bold else FontWeight.SemiBold,
                                textAlign = textAlign,
                            ),
                        )
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        textStyle = TextStyle(
                            color = fgColor,
                            fontFamily = fontFamily,
                            fontSize = 26.sp,
                            fontWeight = if (fontStyle == TextFontStyle.DISPLAY) FontWeight.Bold else FontWeight.SemiBold,
                            textAlign = textAlign,
                        ),
                        cursorBrush = SolidColor(fgColor),
                        modifier = Modifier
                            .widthIn(min = 120.dp)
                            .focusRequester(focusRequester)
                            .testTag("ig_text_input"),
                    )
                }
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 12.dp),
        ) {
            items(TextFontStyle.entries) { style ->
                val selected = style == fontStyle
                Surface(
                    onClick = { fontStyle = style },
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) Color.White else Color.White.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = style.label,
                        color = if (selected) Color(0xFF141821) else Color.White,
                        fontFamily = when (style) {
                            TextFontStyle.SANS -> PlusJakartaSans
                            TextFontStyle.SERIF -> PlayfairDisplay
                            TextFontStyle.MONO -> JetBrainsMono
                            TextFontStyle.DISPLAY -> PlusJakartaSans
                        },
                        fontWeight = if (style == TextFontStyle.DISPLAY) FontWeight.Bold else FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(bottom = 18.dp),
        ) {
            items(OverlayPalette) { swatch ->
                val selected = swatch == selectedSwatch
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(swatch)
                        .clickable { selectedSwatch = swatch },
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Surface(
                            shape = CircleShape,
                            color = Color.Transparent,
                            border = BorderStroke(3.dp, Color.White),
                            modifier = Modifier.size(36.dp),
                        ) {}
                    }
                }
            }
        }
    }
}
