package com.example.ui.sheets

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.R
import com.example.data.InsertPosition
import com.example.data.PageEntity
import com.example.engine.ImagePipeline
import kotlin.math.ceil
import kotlin.math.roundToInt

@Composable
fun ReorderPanelScreen(
    pages: List<PageEntity>,
    onCommitOrder: (List<Long>) -> Unit,
    onInsertAt: (InsertPosition) -> Unit,
    onDeletePage: (PageEntity) -> Unit,
    onCancel: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val workingPages = remember(pages) {
        mutableStateListOf<PageEntity>().apply { addAll(pages) }
    }

    var draggingId by remember { mutableStateOf<Long?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }

    BackHandler(onBack = onCancel)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("reorder_panel_screen"),
    ) {
        // Header
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(onClick = onCancel, modifier = Modifier.testTag("reorder_cancel_btn")) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.action_cancel),
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = stringResource(R.string.reorder_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "${workingPages.size} page${if (workingPages.size == 1) "" else "s"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = { onCommitOrder(workingPages.map { it.id }) },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .testTag("reorder_done_btn"),
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.action_done))
                    }
                }
                Text(
                    text = stringResource(R.string.reorder_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 4.dp, bottom = 4.dp),
                )
            }
        }

        // Scrollable true drag-and-drop grid using measured absolute slots
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            val density = LocalDensity.current
            val columns = if (maxWidth > 540.dp) 3 else 2
            val gapDp = 12.dp
            val totalGapDp = gapDp * (columns - 1)
            val cardWidthDp = (maxWidth - totalGapDp) / columns
            val cardHeightDp = cardWidthDp * 1.28f

            val gapPx = with(density) { gapDp.toPx() }
            val cellWidthPx = with(density) { cardWidthDp.toPx() }
            val cellHeightPx = with(density) { cardHeightDp.toPx() }
            val stepXPx = cellWidthPx + gapPx
            val stepYPx = cellHeightPx + gapPx

            val rowCount = ceil(workingPages.size.toFloat() / columns).toInt().coerceAtLeast(1)
            val containerHeightDp = (cardHeightDp * rowCount) + (gapDp * (rowCount - 1))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(containerHeightDp + 16.dp),
            ) {
                workingPages.forEachIndexed { index, page ->
                    val col = index % columns
                    val row = index / columns
                    val baseX = col * stepXPx
                    val baseY = row * stepYPx

                    val isDragging = draggingId == page.id
                    val scale by animateFloatAsState(
                        targetValue = if (isDragging) 1.07f else 1f,
                        animationSpec = spring(dampingRatio = 0.6f),
                        label = "drag_scale",
                    )
                    val elevation by animateDpAsState(
                        targetValue = if (isDragging) 16.dp else 2.dp,
                        label = "drag_elev",
                    )

                    val offsetX = if (isDragging) baseX + dragOffset.x else baseX
                    val offsetY = if (isDragging) baseY + dragOffset.y else baseY

                    ReorderPageCard(
                        page = page,
                        pageNumber = index + 1,
                        isDragging = isDragging,
                        canDelete = workingPages.size > 1,
                        onDelete = {
                            workingPages.removeAll { it.id == page.id }
                            onDeletePage(page)
                        },
                        modifier = Modifier
                            .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                            .size(width = cardWidthDp, height = cardHeightDp)
                            .zIndex(if (isDragging) 10f else 1f)
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                            }
                            .shadow(elevation, RoundedCornerShape(16.dp))
                            .pointerInput(page.id, workingPages.size, columns) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        draggingId = page.id
                                        dragOffset = Offset.Zero
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        dragOffset += dragAmount
                                        val curIdx = workingPages.indexOfFirst { it.id == page.id }
                                        if (curIdx < 0) return@detectDragGesturesAfterLongPress
                                        val curCol = curIdx % columns
                                        val curRow = curIdx / columns
                                        val centerX = curCol * stepXPx + cellWidthPx / 2f + dragOffset.x
                                        val centerY = curRow * stepYPx + cellHeightPx / 2f + dragOffset.y

                                        val targetCol = (centerX / stepXPx).toInt().coerceIn(0, columns - 1)
                                        val targetRow = (centerY / stepYPx).toInt().coerceAtLeast(0)
                                        val targetIdx = (targetRow * columns + targetCol)
                                            .coerceIn(0, workingPages.lastIndex)

                                        if (targetIdx != curIdx) {
                                            val item = workingPages.removeAt(curIdx)
                                            workingPages.add(targetIdx, item)
                                            val newCol = targetIdx % columns
                                            val newRow = targetIdx / columns
                                            dragOffset = Offset(
                                                x = dragOffset.x - (newCol - curCol) * stepXPx,
                                                y = dragOffset.y - (newRow - curRow) * stepYPx,
                                            )
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    },
                                    onDragEnd = {
                                        draggingId = null
                                        dragOffset = Offset.Zero
                                    },
                                    onDragCancel = {
                                        draggingId = null
                                        dragOffset = Offset.Zero
                                    },
                                )
                            },
                    )
                }
            }
        }

        // Quick Add at Start / End footer
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = { onInsertAt(InsertPosition.START) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("reorder_add_start_btn"),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add at Start")
                }
                OutlinedButton(
                    onClick = { onInsertAt(InsertPosition.END) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("reorder_add_end_btn"),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add at End")
                }
            }
        }
    }
}

@Composable
private fun ReorderPageCard(
    page: PageEntity,
    pageNumber: Int,
    isDragging: Boolean,
    canDelete: Boolean,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var thumb by remember(
        page.id,
        page.originalImagePath,
        page.filterPreset,
        page.rotationDegrees,
        page.cropQuadJson,
        page.updatedAt,
    ) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(
        page.id,
        page.originalImagePath,
        page.filterPreset,
        page.rotationDegrees,
        page.cropQuadJson,
        page.updatedAt,
    ) {
        thumb = ImagePipeline.renderPageBitmap(
            context = context,
            page = page,
            maxDimension = 340,
            includeOverlays = true,
        )
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (isDragging) 2.5.dp else 1.dp,
            color = if (isDragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = modifier.testTag("reorder_page_card_$pageNumber"),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            val bmp = thumb
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Page $pageNumber",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
            }

            // Top badge with page number + drag handle icon
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (isDragging) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.85f)
                },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.DragIndicator,
                        contentDescription = null,
                        tint = if (isDragging) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(2.dp))
                    Text(
                        text = "$pageNumber",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (isDragging) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.inverseOnSurface,
                    )
                }
            }

            if (canDelete && !isDragging) {
                Surface(
                    onClick = onDelete,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.72f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(34.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Outlined.DeleteOutline,
                            contentDescription = stringResource(R.string.cd_delete_page),
                            tint = MaterialTheme.colorScheme.inverseOnSurface,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
        }
    }
}
