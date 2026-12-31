package com.example.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.R
import com.example.data.CropQuad
import com.example.data.DocumentWithPages
import com.example.data.EditorTool
import com.example.data.ExportQuality
import com.example.data.FilterPreset
import com.example.data.InsertPosition
import com.example.data.MarkupItem
import com.example.data.PageEntity
import com.example.data.PageSizeOption
import com.example.data.TextOverlayItem
import com.example.engine.ImagePipeline
import com.example.ui.CameraMode
import com.example.ui.ExportState
import com.example.ui.sheets.ExportPdfSheet
import com.example.ui.sheets.InsertPageSheet
import com.example.ui.sheets.InsertScanEngine
import com.example.ui.sheets.ReorderPanelScreen
import com.example.ui.sheets.RetakePageSheet
import com.example.ui.sheets.RetakeScanEngine
import com.example.ui.sheets.iconForTool
import com.example.ui.tools.CropPerspectiveOverlay
import com.example.ui.tools.FilterToolPanel
import com.example.ui.tools.MarkupOverlay
import com.example.ui.tools.TextOverlayStudio
import kotlinx.coroutines.launch
import java.io.File

private enum class ActiveEditorOverlay {
    NONE,
    FILTER,
    CROP,
    MARKUP,
    TEXT,
    REORDER,
}

@Composable
fun DocumentWorkspaceScreen(
    documentWithPages: DocumentWithPages,
    enabledTools: Set<EditorTool>,
    requestedPageIndex: Int?,
    exportState: ExportState,
    onConsumeRequestedPageIndex: () -> Unit,
    onBack: () -> Unit,
    onRenameDocument: (String) -> Unit,
    onLaunchMlKitInsert: (InsertPosition, Int) -> Unit,
    onLaunchAiInsert: (InsertPosition, Int) -> Unit,
    onLaunchAiSmartFixPage: (PageEntity, Int) -> Unit,
    onLaunchMlKitRetake: (Long, Boolean) -> Unit,
    onLaunchCamera: (CameraMode) -> Unit,
    onInsertPagesFromGallery: (InsertPosition, Int, List<Uri>) -> Unit,
    onRetakePageFromGallery: (Long, Uri, Boolean) -> Unit,
    onRotatePage: (Long) -> Unit,
    onSelectFilter: (PageEntity, FilterPreset) -> Unit,
    onApplyFilterAll: (FilterPreset) -> Unit,
    onApplyCrop: (PageEntity, CropQuad) -> Unit,
    onSaveMarkup: (PageEntity, List<MarkupItem>) -> Unit,
    onSaveTextOverlays: (PageEntity, List<TextOverlayItem>) -> Unit,
    onCommitReorder: (List<Long>) -> Unit,
    onDeletePageWithUndo: (PageEntity) -> Unit,
    onUndoDeletePage: () -> Unit,
    onCommitPendingDelete: () -> Unit,
    onOpenCustomizeToolbar: () -> Unit,
    onBuildExportPdf: (String, PageSizeOption, ExportQuality) -> Unit,
    onSaveExportToUri: (File, String, Uri) -> Unit,
    onResetExportState: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val pages = documentWithPages.sortedPages
    val pagerState = rememberPagerState(pageCount = { pages.size.coerceAtLeast(1) })

    var activeOverlay by remember { mutableStateOf(ActiveEditorOverlay.NONE) }
    var showInsertSheet by remember { mutableStateOf(false) }
    var showRetakeSheet by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }

    var pendingInsertPos by remember { mutableStateOf(InsertPosition.END) }
    var pendingRetakeReset by remember { mutableStateOf(false) }
    var pendingSaveFile by remember { mutableStateOf<Pair<File, String>?>(null) }

    val insertGalleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 30),
    ) { uris ->
        if (uris.isNotEmpty()) {
            onInsertPagesFromGallery(pendingInsertPos, pagerState.currentPage, uris)
        }
    }

    val retakeGalleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        val page = pages.getOrNull(pagerState.currentPage)
        if (uri != null && page != null) {
            onRetakePageFromGallery(page.id, uri, pendingRetakeReset)
        }
    }

    val createPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri ->
        val pair = pendingSaveFile
        if (uri != null && pair != null) {
            onSaveExportToUri(pair.first, pair.second, uri)
        }
    }

    LaunchedEffect(requestedPageIndex, pages.size) {
        if (requestedPageIndex != null && pages.isNotEmpty()) {
            val target = requestedPageIndex.coerceIn(0, pages.lastIndex)
            pagerState.animateScrollToPage(target)
            onConsumeRequestedPageIndex()
        }
    }

    LaunchedEffect(pages.size) {
        if (pages.isNotEmpty() && pagerState.currentPage >= pages.size) {
            pagerState.scrollToPage(pages.lastIndex)
        }
    }

    BackHandler(enabled = activeOverlay == ActiveEditorOverlay.NONE) {
        onBack()
    }

    val currentPage = pages.getOrNull(pagerState.currentPage)

    fun triggerDelete(page: PageEntity) {
        if (pages.size <= 1) {
            scope.launch {
                snackbarHostState.showSnackbar("A document needs at least 1 page.")
            }
            return
        }
        onDeletePageWithUndo(page)
        scope.launch {
            val result = snackbarHostState.showSnackbar(
                message = "Page deleted",
                actionLabel = "Undo",
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) {
                onUndoDeletePage()
            } else {
                onCommitPendingDelete()
            }
        }
    }

    fun sharePdfFile(file: File, displayName: String) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, displayName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share PDF"))
    }

    // Lazy-mounted full-screen editors — allocated ONLY when active!
    when (activeOverlay) {
        ActiveEditorOverlay.CROP -> {
            if (currentPage != null) {
                CropPerspectiveOverlay(
                    page = currentPage,
                    onApply = { quad ->
                        onApplyCrop(currentPage, quad)
                        activeOverlay = ActiveEditorOverlay.NONE
                    },
                    onCancel = { activeOverlay = ActiveEditorOverlay.NONE },
                )
                return
            }
        }

        ActiveEditorOverlay.MARKUP -> {
            if (currentPage != null) {
                MarkupOverlay(
                    page = currentPage,
                    onSave = { items ->
                        onSaveMarkup(currentPage, items)
                        activeOverlay = ActiveEditorOverlay.NONE
                    },
                    onCancel = { activeOverlay = ActiveEditorOverlay.NONE },
                )
                return
            }
        }

        ActiveEditorOverlay.TEXT -> {
            if (currentPage != null) {
                TextOverlayStudio(
                    page = currentPage,
                    onSave = { items ->
                        onSaveTextOverlays(currentPage, items)
                        activeOverlay = ActiveEditorOverlay.NONE
                    },
                    onCancel = { activeOverlay = ActiveEditorOverlay.NONE },
                    pagePreviewContent = {
                        RenderedPageView(
                            page = currentPage,
                            includeTextOverlays = false,
                            maxDimension = 1200,
                            modifier = Modifier.fillMaxSize(),
                        )
                    },
                )
                return
            }
        }

        ActiveEditorOverlay.REORDER -> {
            ReorderPanelScreen(
                pages = pages,
                onCommitOrder = { orderedIds ->
                    onCommitReorder(orderedIds)
                    activeOverlay = ActiveEditorOverlay.NONE
                },
                onInsertAt = { pos ->
                    pendingInsertPos = pos
                    activeOverlay = ActiveEditorOverlay.NONE
                    showInsertSheet = true
                },
                onDeletePage = { page -> triggerDelete(page) },
                onCancel = { activeOverlay = ActiveEditorOverlay.NONE },
            )
            return
        }

        else -> Unit
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("editor_back_btn"),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back),
                        )
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showRenameDialog = true }
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = documentWithPages.document.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            Icons.Outlined.DriveFileRenameOutline,
                            contentDescription = "Rename",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    IconButton(
                        onClick = onOpenCustomizeToolbar,
                        modifier = Modifier.testTag("editor_customize_btn"),
                    ) {
                        Icon(
                            Icons.Outlined.Tune,
                            contentDescription = stringResource(R.string.cd_toolbar_settings),
                        )
                    }

                    Button(
                        onClick = {
                            onResetExportState()
                            showExportSheet = true
                        },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .testTag("editor_export_btn"),
                    ) {
                        Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("PDF", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        },
        bottomBar = {
            AnimatedContent(
                targetState = activeOverlay == ActiveEditorOverlay.FILTER && currentPage != null,
                label = "bottom_bar_swap",
            ) { showingFilter ->
                if (showingFilter && currentPage != null) {
                    FilterToolPanel(
                        page = currentPage,
                        onSelectFilter = { preset -> onSelectFilter(currentPage, preset) },
                        onApplyAll = { preset ->
                            onApplyFilterAll(preset)
                            scope.launch {
                                snackbarHostState.showSnackbar("Applied ${preset.displayName} to all pages")
                            }
                        },
                        onClose = { activeOverlay = ActiveEditorOverlay.NONE },
                    )
                } else {
                    CustomizableToolBar(
                        enabledTools = enabledTools,
                        onToolClick = { tool ->
                            val page = currentPage ?: return@CustomizableToolBar
                            when (tool) {
                                EditorTool.ADD_PAGE -> showInsertSheet = true
                                EditorTool.ADD_TEXT -> activeOverlay = ActiveEditorOverlay.TEXT
                                EditorTool.FILTER -> activeOverlay = ActiveEditorOverlay.FILTER
                                EditorTool.RESIZE -> activeOverlay = ActiveEditorOverlay.CROP
                                EditorTool.RETAKE -> showRetakeSheet = true
                                EditorTool.ROTATE -> onRotatePage(page.id)
                                EditorTool.MARKUP -> activeOverlay = ActiveEditorOverlay.MARKUP
                                EditorTool.REORDER -> activeOverlay = ActiveEditorOverlay.REORDER
                                EditorTool.DELETE -> triggerDelete(page)
                            }
                        },
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Subtle Page Counter & Quick Insert Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    val activeFilter = currentPage?.let { FilterPreset.fromName(it.filterPreset) }
                    Text(
                        text = buildString {
                            append("Page ${pagerState.currentPage + 1} / ${pages.size.coerceAtLeast(1)}")
                            if (activeFilter != null && activeFilter != FilterPreset.ORIGINAL) {
                                append(" · ${activeFilter.displayName}")
                            }
                        },
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (currentPage != null) {
                        Surface(
                            onClick = { onLaunchAiSmartFixPage(currentPage, pagerState.currentPage) },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.testTag("editor_ai_fix_btn"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Outlined.AutoAwesome,
                                    contentDescription = "AI Smart Scan",
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "AI Scan",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                        }
                    }

                    if (enabledTools.contains(EditorTool.ADD_PAGE)) {
                        Surface(
                            onClick = { showInsertSheet = true },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.testTag("quick_insert_pill"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Outlined.Add,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "Insert",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    }
                }
            }

            // Main Page Stage
            if (pages.isNotEmpty()) {
                HorizontalPager(
                    state = pagerState,
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    pageSpacing = 16.dp,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                ) { pageIdx ->
                    val page = pages[pageIdx]
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .fillMaxSize()
                                .shadow(6.dp, RoundedCornerShape(10.dp)),
                        ) {
                            RenderedPageView(
                                page = page,
                                includeTextOverlays = true,
                                maxDimension = 1400,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No pages yet",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (showInsertSheet) {
        InsertPageSheet(
            currentPageNumber = pagerState.currentPage + 1,
            totalPages = pages.size,
            onPickSource = { pos, engine ->
                showInsertSheet = false
                pendingInsertPos = pos
                when (engine) {
                    InsertScanEngine.ML_KIT -> onLaunchMlKitInsert(pos, pagerState.currentPage)
                    InsertScanEngine.AI_SMART -> onLaunchAiInsert(pos, pagerState.currentPage)
                    InsertScanEngine.STUDIO_CAMERA -> onLaunchCamera(
                        CameraMode.InsertPages(
                            docId = documentWithPages.document.id,
                            position = pos,
                            currentPageIndex = pagerState.currentPage,
                        )
                    )
                    InsertScanEngine.GALLERY -> insertGalleryLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                }
            },
            onDismiss = { showInsertSheet = false },
        )
    }

    if (showRetakeSheet && currentPage != null) {
        RetakePageSheet(
            pageNumber = pagerState.currentPage + 1,
            onPickSource = { engine, resetEdits ->
                showRetakeSheet = false
                pendingRetakeReset = resetEdits
                when (engine) {
                    RetakeScanEngine.ML_KIT -> onLaunchMlKitRetake(currentPage.id, resetEdits)
                    RetakeScanEngine.STUDIO_CAMERA -> onLaunchCamera(
                        CameraMode.RetakePage(
                            docId = documentWithPages.document.id,
                            pageId = currentPage.id,
                            pageIndex = pagerState.currentPage,
                            resetEdits = resetEdits,
                        )
                    )
                    RetakeScanEngine.GALLERY -> retakeGalleryLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                }
            },
            onDismiss = { showRetakeSheet = false },
        )
    }

    if (showRenameDialog) {
        var titleDraft by remember(documentWithPages.document.id) {
            mutableStateOf(documentWithPages.document.title)
        }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename Document") },
            text = {
                OutlinedTextField(
                    value = titleDraft,
                    onValueChange = { titleDraft = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRenameDocument(titleDraft)
                        showRenameDialog = false
                    },
                    enabled = titleDraft.trim().isNotEmpty(),
                ) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showExportSheet) {
        ExportPdfSheet(
            defaultTitle = documentWithPages.document.title,
            pageCount = pages.size,
            exportState = exportState,
            onGeneratePdf = onBuildExportPdf,
            onSharePdf = { file, name -> sharePdfFile(file, name) },
            onSaveToDevice = { file, name ->
                pendingSaveFile = file to name
                createPdfLauncher.launch(name)
            },
            onDismiss = {
                showExportSheet = false
                onResetExportState()
            },
        )
    }
}

@Composable
private fun CustomizableToolBar(
    enabledTools: Set<EditorTool>,
    onToolClick: (EditorTool) -> Unit,
) {
    val visibleTools = remember(enabledTools) {
        EditorTool.entries.filter { enabledTools.contains(it) }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("editor_bottom_toolbar"),
    ) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            items(visibleTools, key = { it.name }) { tool ->
                val isDestructive = tool == EditorTool.DELETE
                Surface(
                    onClick = { onToolClick(tool) },
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .width(68.dp)
                        .testTag("toolbar_btn_${tool.name.lowercase()}"),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                    ) {
                        Icon(
                            imageVector = iconForTool(tool),
                            contentDescription = tool.label,
                            tint = if (isDestructive) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.size(23.dp),
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = tool.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isDestructive) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderedPageView(
    page: PageEntity,
    includeTextOverlays: Boolean,
    maxDimension: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var bitmap by remember(
        page.id,
        page.originalImagePath,
        page.cropQuadJson,
        page.rotationDegrees,
        page.filterPreset,
        page.markupItemsJson,
        page.textOverlaysJson,
        page.updatedAt,
        includeTextOverlays,
    ) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(
        page.id,
        page.originalImagePath,
        page.cropQuadJson,
        page.rotationDegrees,
        page.filterPreset,
        page.markupItemsJson,
        page.textOverlaysJson,
        page.updatedAt,
        includeTextOverlays,
    ) {
        bitmap = ImagePipeline.renderPageBitmap(
            context = context,
            page = if (includeTextOverlays) page else page.copy(textOverlaysJson = ""),
            maxDimension = maxDimension,
            includeOverlays = true,
        )
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Document page ${page.positionIndex + 1}",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            CircularProgressIndicator(
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}
