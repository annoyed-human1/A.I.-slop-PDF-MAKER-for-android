package com.example.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.PageNumberConfig
import com.example.data.PageNumberFormat
import com.example.data.PageNumberPosition
import com.example.data.PageNumberStyle

private val PageNumSwatches = listOf(
    0xFF1F2329L, // Charcoal Ink
    0xFFD94826L, // Folio Coral
    0xFF1D4ED8L, // Royal Blue
    0xFF0F766EL, // Deep Teal
    0xFFFFFFFFL, // Crisp White
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageNumberSheet(
    initialConfig: PageNumberConfig,
    totalPages: Int,
    onSave: (PageNumberConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    // Opening the sheet defaults enabled = true on first setup so user sees live preview immediately
    var draft by remember(initialConfig) {
        mutableStateOf(
            if (!initialConfig.enabled) initialConfig.copy(enabled = true) else initialConfig
        )
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .testTag("page_number_sheet"),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Page Numbers",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Overlay clean page numbers on every page & exported PDF",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = draft.enabled,
                    onCheckedChange = { draft = draft.copy(enabled = it) },
                    modifier = Modifier.testTag("page_number_enabled_switch"),
                )
            }

            Spacer(Modifier.height(14.dp))

            // Interactive 6-corner live mini-page preview
            MiniPagePositionPreview(
                config = draft,
                totalPages = totalPages.coerceAtLeast(1),
                onSelectPosition = { pos -> draft = draft.copy(position = pos) },
            )

            Spacer(Modifier.height(16.dp))

            Text("Format", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PageNumberFormat.entries.forEach { fmt ->
                    FilterChip(
                        selected = draft.format == fmt,
                        onClick = { draft = draft.copy(format = fmt) },
                        label = { Text(fmt.label, maxLines = 1) },
                        modifier = Modifier.testTag("page_num_fmt_${fmt.name.lowercase()}"),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Text("Style", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PageNumberStyle.entries.forEach { st ->
                    FilterChip(
                        selected = draft.style == st,
                        onClick = { draft = draft.copy(style = st) },
                        label = { Text(st.label) },
                        modifier = Modifier.testTag("page_num_style_${st.name.lowercase()}"),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text("Start numbering at", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Useful for continuing another PDF",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = {
                            if (draft.startNumber > 1) {
                                draft = draft.copy(startNumber = draft.startNumber - 1)
                            }
                        },
                        modifier = Modifier.testTag("page_num_start_dec"),
                    ) {
                        Icon(Icons.Rounded.Remove, contentDescription = "Decrease start number")
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = "${draft.startNumber}",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                    IconButton(
                        onClick = { draft = draft.copy(startNumber = (draft.startNumber + 1).coerceAtMost(999)) },
                        modifier = Modifier.testTag("page_num_start_inc"),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Increase start number")
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Skip cover page (Page 1)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Hide badge on the very first page",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = draft.skipCoverPage,
                    onCheckedChange = { draft = draft.copy(skipCoverPage = it) },
                    modifier = Modifier.testTag("page_num_skip_cover_switch"),
                )
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Size", style = MaterialTheme.typography.labelLarge)
                Text(
                    text = "${(draft.sizeScale * 100).toInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Slider(
                value = draft.sizeScale,
                onValueChange = { draft = draft.copy(sizeScale = it) },
                valueRange = 0.7f..1.6f,
                modifier = Modifier.testTag("page_num_size_slider"),
            )

            Spacer(Modifier.height(6.dp))
            Text("Color", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PageNumSwatches.forEach { argb ->
                    val swatchColor = Color(argb)
                    val selected = draft.colorArgb == argb
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(swatchColor)
                            .border(
                                width = if (selected) 2.5.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                shape = CircleShape,
                            )
                            .clickable { draft = draft.copy(colorArgb = argb) }
                            .testTag("page_num_color_$argb"),
                    ) {
                        if (selected) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = "Selected color",
                                tint = if (argb == 0xFFFFFFFFL) Color.Black else Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { onSave(draft) },
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(vertical = 14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("page_number_apply_btn"),
            ) {
                Text(if (draft.enabled) "Apply Page Numbers" else "Remove Page Numbers")
            }
        }
    }
}

@Composable
private fun MiniPagePositionPreview(
    config: PageNumberConfig,
    totalPages: Int,
    onSelectPosition: (PageNumberPosition) -> Unit,
) {
    val previewLabel = config.format.format(config.startNumber, config.startNumber + totalPages - 1)
    val isLightTint = config.colorArgb == 0xFFFFFFFFL
    val accentColor = Color(config.colorArgb)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Tap any corner or edge to place the number",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color.White,
                shadowElevation = 2.dp,
                border = BorderStroke(1.dp, Color(0xFFDADDE3)),
                modifier = Modifier
                    .width(210.dp)
                    .aspectRatio(0.8f),
            ) {
                Box(modifier = Modifier.fillMaxSize().padding(10.dp)) {
                    // Subtle faux document lines so users immediately see how the overlay sits
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth(0.76f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.fillMaxWidth(0.6f).height(6.dp).background(Color(0xFFE2E6EC), RoundedCornerShape(4.dp)))
                        Box(Modifier.fillMaxWidth().height(5.dp).background(Color(0xFFECEFF4), RoundedCornerShape(4.dp)))
                        Box(Modifier.fillMaxWidth(0.9f).height(5.dp).background(Color(0xFFECEFF4), RoundedCornerShape(4.dp)))
                        Box(Modifier.fillMaxWidth(0.75f).height(5.dp).background(Color(0xFFECEFF4), RoundedCornerShape(4.dp)))
                    }

                    val spots = listOf(
                        PageNumberPosition.TOP_LEFT to Alignment.TopStart,
                        PageNumberPosition.TOP_CENTER to Alignment.TopCenter,
                        PageNumberPosition.TOP_RIGHT to Alignment.TopEnd,
                        PageNumberPosition.BOTTOM_LEFT to Alignment.BottomStart,
                        PageNumberPosition.BOTTOM_CENTER to Alignment.BottomCenter,
                        PageNumberPosition.BOTTOM_RIGHT to Alignment.BottomEnd,
                    )

                    spots.forEach { (pos, align) ->
                        val selected = config.position == pos
                        Box(
                            modifier = Modifier
                                .align(align)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSelectPosition(pos) }
                                .padding(2.dp)
                                .testTag("page_num_pos_${pos.name.lowercase()}"),
                        ) {
                            if (selected && config.enabled) {
                                val bg = when (config.style) {
                                    PageNumberStyle.PILL -> accentColor
                                    PageNumberStyle.OUTLINE -> if (isLightTint) Color(0xCC181B20) else Color(0xE8FFFFFF)
                                    PageNumberStyle.MINIMAL -> Color.Transparent
                                }
                                val fg = when (config.style) {
                                    PageNumberStyle.PILL -> if (isLightTint) Color(0xFF181B20) else Color.White
                                    PageNumberStyle.OUTLINE, PageNumberStyle.MINIMAL -> accentColor
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(bg)
                                        .then(
                                            if (config.style == PageNumberStyle.OUTLINE) {
                                                Modifier.border(1.2.dp, accentColor, RoundedCornerShape(12.dp))
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                ) {
                                    Text(
                                        text = previewLabel,
                                        color = fg,
                                        fontSize = (10f * config.sizeScale.coerceIn(0.8f, 1.3f)).sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                    )
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFF1F3F7))
                                        .border(1.dp, Color(0xFFCBD2DC), CircleShape),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
