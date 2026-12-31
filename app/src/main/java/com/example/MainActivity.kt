package com.example

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.InsertPosition
import com.example.engine.MlKitScannerHelper
import android.util.Log
import com.example.ui.AiScanTarget
import com.example.ui.CameraMode
import com.example.ui.FolioViewModel
import com.example.ui.MlKitTarget
import com.example.ui.screens.AiScanReviewScreen
import com.example.ui.screens.CameraScannerScreen
import com.example.ui.screens.DocumentWorkspaceScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.sheets.CustomizeToolbarSheet
import com.example.ui.theme.FolioPdfTheme

private sealed interface AppScreen {
    data object Library : AppScreen
    data object Editor : AppScreen
    data class Camera(val mode: CameraMode, val returnTo: AppScreen) : AppScreen
    data class AiReview(
        val sourcePath: String,
        val target: AiScanTarget,
        val returnTo: AppScreen,
    ) : AppScreen
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // CRITICAL: Initialize Firebase App Check with launch intent BEFORE Compose UI or ViewModels.
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            FolioPdfTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    FolioPdfApp()
                }
            }
        }
    }
}

@Composable
fun FolioPdfApp(viewModel: FolioViewModel = viewModel()) {
    val context = LocalContext.current
    val activity = context as? Activity

    val allDocs by viewModel.allDocuments.collectAsStateWithLifecycle()
    val filteredDocs by viewModel.filteredDocuments.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val activeDoc by viewModel.activeDocument.collectAsStateWithLifecycle()
    val enabledTools by viewModel.enabledTools.collectAsStateWithLifecycle()
    val requestedPageIndex by viewModel.requestedPageIndex.collectAsStateWithLifecycle()
    val exportState by viewModel.exportState.collectAsStateWithLifecycle()
    val aiScanState by viewModel.aiScanState.collectAsStateWithLifecycle()

    var currentScreen by remember { mutableStateOf<AppScreen>(AppScreen.Library) }
    var showCustomizeSheet by remember { mutableStateOf(false) }
    var pendingAiTarget by remember { mutableStateOf<Pair<AiScanTarget, AppScreen>?>(null) }

    fun fallbackToCamera(target: MlKitTarget, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        currentScreen = when (target) {
            MlKitTarget.CreateNewDocument -> AppScreen.Camera(CameraMode.CreateNewDocument, AppScreen.Library)
            is MlKitTarget.InsertPages -> AppScreen.Camera(
                CameraMode.InsertPages(target.docId, target.position, target.currentPageIndex),
                AppScreen.Editor,
            )
            is MlKitTarget.RetakePage -> AppScreen.Camera(
                CameraMode.RetakePage(target.docId, target.pageId, target.pageIndex, target.resetEdits),
                AppScreen.Editor,
            )
        }
    }

    val mlKitLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val target = viewModel.consumePendingMlKitTarget()
        when {
            result.resultCode == Activity.RESULT_OK -> {
                val uris = MlKitScannerHelper.extractImageUris(result.data)
                if (target != null && uris.isNotEmpty()) {
                    when (target) {
                        MlKitTarget.CreateNewDocument -> {
                            viewModel.createDocumentFromUris(
                                uris = uris,
                                onError = { msg -> fallbackToCamera(target, msg) },
                                onCreated = { currentScreen = AppScreen.Editor },
                            )
                        }

                        is MlKitTarget.InsertPages -> {
                            viewModel.insertPagesFromUris(
                                docId = target.docId,
                                position = target.position,
                                currentPageIndex = target.currentPageIndex,
                                uris = uris,
                                onError = { msg -> fallbackToCamera(target, msg) },
                            )
                            currentScreen = AppScreen.Editor
                        }

                        is MlKitTarget.RetakePage -> {
                            val firstUri = uris.firstOrNull()
                            if (firstUri != null) {
                                viewModel.retakePageFromUri(
                                    pageId = target.pageId,
                                    uri = firstUri,
                                    resetEdits = target.resetEdits,
                                    onError = { msg -> fallbackToCamera(target, msg) },
                                )
                            }
                            currentScreen = AppScreen.Editor
                        }
                    }
                } else if (target != null) {
                    Log.w("MainActivity", "ML Kit returned RESULT_OK with empty/unreadable pages")
                    fallbackToCamera(target, "ML Kit returned no readable pages. Switching to Studio Camera.")
                }
            }

            result.resultCode != Activity.RESULT_CANCELED -> {
                Log.w("MainActivity", "ML Kit returned unexpected resultCode=${result.resultCode}")
                if (target != null) {
                    fallbackToCamera(target, "ML Kit Scanner failed. Switching to Studio Camera.")
                }
            }

            else -> {
                // User cancelled or Play Services aborted with RESULT_CANCELED
                Log.d("MainActivity", "ML Kit cancelled/closed (hasData=${result.data != null})")
                if (target != null && result.data != null) {
                    // Some Play Services GmsDocScanDelAct failures attach error extras with RESULT_CANCELED
                    fallbackToCamera(target, "ML Kit Scanner couldn't complete. Switching to Studio Camera.")
                }
            }
        }
    }

    val aiPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        val entry = pendingAiTarget ?: return@rememberLauncherForActivityResult
        pendingAiTarget = null
        if (uri != null) {
            viewModel.copyUriForAiReview(uri) { localPath ->
                currentScreen = AppScreen.AiReview(
                    sourcePath = localPath,
                    target = entry.first,
                    returnTo = entry.second,
                )
            }
        }
    }

    fun launchMlKitScanner(target: MlKitTarget, allowMultiple: Boolean) {
        val act = activity ?: return
        viewModel.setPendingMlKitTarget(target)
        MlKitScannerHelper.requestStartIntent(
            activity = act,
            allowMultiplePages = allowMultiple,
            onReady = { intentSender ->
                runCatching {
                    mlKitLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                }.onFailure { error ->
                    Log.e("MainActivity", "Failed to launch ML Kit IntentSender", error)
                    viewModel.consumePendingMlKitTarget()
                    fallbackToCamera(target, "Could not launch ML Kit Scanner. Opening Studio Camera.")
                }
            },
            onUnavailable = { msg ->
                viewModel.consumePendingMlKitTarget()
                fallbackToCamera(target, msg)
            },
        )
    }

    when (val screen = currentScreen) {
        AppScreen.Library -> {
            LibraryScreen(
                documents = filteredDocs,
                totalDocumentCount = allDocs.size,
                searchQuery = searchQuery,
                onSearchChange = viewModel::setSearchQuery,
                onOpenDocument = { docId ->
                    viewModel.selectDocument(docId)
                    currentScreen = AppScreen.Editor
                },
                onLaunchMlKit = {
                    launchMlKitScanner(MlKitTarget.CreateNewDocument, allowMultiple = true)
                },
                onLaunchAiScanGallery = {
                    pendingAiTarget = AiScanTarget.CreateNewDocument to AppScreen.Library
                    aiPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                onOpenCameraForNew = {
                    currentScreen = AppScreen.Camera(
                        mode = CameraMode.CreateNewDocument,
                        returnTo = AppScreen.Library,
                    )
                },
                onCreateFromGallery = { uris ->
                    viewModel.createDocumentFromUris(uris) {
                        currentScreen = AppScreen.Editor
                    }
                },
                onRenameDocument = viewModel::renameDocument,
                onDeleteDocument = viewModel::deleteDocument,
                onOpenToolbarCustomize = { showCustomizeSheet = true },
            )
        }

        AppScreen.Editor -> {
            val doc = activeDoc
            if (doc != null) {
                DocumentWorkspaceScreen(
                    documentWithPages = doc,
                    enabledTools = enabledTools,
                    requestedPageIndex = requestedPageIndex,
                    exportState = exportState,
                    onConsumeRequestedPageIndex = viewModel::consumeRequestedPageIndex,
                    onBack = { currentScreen = AppScreen.Library },
                    onRenameDocument = { newTitle ->
                        viewModel.renameDocument(doc.document.id, newTitle)
                    },
                    onLaunchMlKitInsert = { pos, pageIdx ->
                        launchMlKitScanner(
                            MlKitTarget.InsertPages(doc.document.id, pos, pageIdx),
                            allowMultiple = true,
                        )
                    },
                    onLaunchAiInsert = { pos, pageIdx ->
                        pendingAiTarget = AiScanTarget.InsertPages(doc.document.id, pos, pageIdx) to AppScreen.Editor
                        aiPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    onLaunchAiSmartFixPage = { page, pageIdx ->
                        currentScreen = AppScreen.AiReview(
                            sourcePath = page.originalImagePath,
                            target = AiScanTarget.SmartFixExistingPage(doc.document.id, page.id, pageIdx),
                            returnTo = AppScreen.Editor,
                        )
                    },
                    onLaunchMlKitRetake = { pageId, resetEdits ->
                        val pageIdx = doc.sortedPages.indexOfFirst { it.id == pageId }.coerceAtLeast(0)
                        launchMlKitScanner(
                            MlKitTarget.RetakePage(doc.document.id, pageId, pageIdx, resetEdits),
                            allowMultiple = false,
                        )
                    },
                    onLaunchCamera = { mode ->
                        currentScreen = AppScreen.Camera(
                            mode = mode,
                            returnTo = AppScreen.Editor,
                        )
                    },
                    onInsertPagesFromGallery = { pos, pageIdx, uris ->
                        viewModel.insertPagesFromUris(doc.document.id, pos, pageIdx, uris)
                    },
                    onRetakePageFromGallery = { pageId, uri, resetEdits ->
                        viewModel.retakePageFromUri(pageId, uri, resetEdits)
                    },
                    onRotatePage = viewModel::rotatePage,
                    onSelectFilter = viewModel::updatePageFilter,
                    onApplyFilterAll = { preset ->
                        viewModel.applyFilterToAll(doc.document.id, preset)
                    },
                    onApplyCrop = viewModel::updatePageCrop,
                    onSaveMarkup = viewModel::updatePageMarkup,
                    onSaveTextOverlays = viewModel::updatePageTextOverlays,
                    onCommitReorder = { orderedIds ->
                        viewModel.reorderPages(doc.document.id, orderedIds)
                    },
                    onDeletePageWithUndo = viewModel::deletePageWithUndo,
                    onUndoDeletePage = viewModel::undoDeletePage,
                    onCommitPendingDelete = viewModel::commitPendingDelete,
                    onOpenCustomizeToolbar = { showCustomizeSheet = true },
                    onBuildExportPdf = { fileName, pageSize, quality ->
                        viewModel.buildExportPdf(doc, fileName, pageSize, quality)
                    },
                    onSaveExportToUri = viewModel::saveExportedPdfToUri,
                    onResetExportState = viewModel::resetExportState,
                )
            } else {
                currentScreen = AppScreen.Library
            }
        }

        is AppScreen.Camera -> {
            CameraScannerScreen(
                mode = screen.mode,
                createTempFile = viewModel.repository::createTempImageFile,
                onCapturedFilesConfirmed = { captures ->
                    val paths = captures.map { it.first }
                    val quads = captures.map { it.second }
                    when (val mode = screen.mode) {
                        CameraMode.CreateNewDocument -> {
                            viewModel.createDocumentFromFiles(paths, cropQuads = quads) {
                                currentScreen = AppScreen.Editor
                            }
                        }

                        is CameraMode.InsertPages -> {
                            viewModel.insertPagesFromFiles(
                                docId = mode.docId,
                                position = mode.position,
                                currentPageIndex = mode.currentPageIndex,
                                paths = paths,
                                cropQuads = quads,
                                onDone = { currentScreen = AppScreen.Editor },
                            )
                        }

                        is CameraMode.RetakePage -> {
                            captures.firstOrNull()?.let { (firstPath, firstQuad) ->
                                viewModel.retakePageFromFile(
                                    pageId = mode.pageId,
                                    newPath = firstPath,
                                    resetEdits = mode.resetEdits,
                                    detectedCropQuad = firstQuad,
                                    onDone = { currentScreen = AppScreen.Editor },
                                )
                            } ?: run { currentScreen = AppScreen.Editor }
                        }
                    }
                },
                onAnalyzeWithAi = { capturedPath ->
                    val target = when (val mode = screen.mode) {
                        CameraMode.CreateNewDocument -> AiScanTarget.CreateNewDocument
                        is CameraMode.InsertPages -> AiScanTarget.InsertPages(
                            mode.docId,
                            mode.position,
                            mode.currentPageIndex,
                        )
                        is CameraMode.RetakePage -> AiScanTarget.SmartFixExistingPage(
                            mode.docId,
                            mode.pageId,
                            mode.pageIndex,
                        )
                    }
                    currentScreen = AppScreen.AiReview(
                        sourcePath = capturedPath,
                        target = target,
                        returnTo = screen.returnTo,
                    )
                },
                onGalleryUrisPicked = { uris ->
                    when (val mode = screen.mode) {
                        CameraMode.CreateNewDocument -> {
                            viewModel.createDocumentFromUris(uris) {
                                currentScreen = AppScreen.Editor
                            }
                        }

                        is CameraMode.InsertPages -> {
                            viewModel.insertPagesFromUris(
                                docId = mode.docId,
                                position = mode.position,
                                currentPageIndex = mode.currentPageIndex,
                                uris = uris,
                            )
                            currentScreen = AppScreen.Editor
                        }

                        is CameraMode.RetakePage -> {
                            uris.firstOrNull()?.let { uri ->
                                viewModel.retakePageFromUri(mode.pageId, uri, mode.resetEdits)
                            }
                            currentScreen = AppScreen.Editor
                        }
                    }
                },
                onCancel = { currentScreen = screen.returnTo },
            )
        }

        is AppScreen.AiReview -> {
            LaunchedEffect(screen.sourcePath) {
                viewModel.analyzeImageWithAi(screen.sourcePath)
            }
            AiScanReviewScreen(
                sourcePath = screen.sourcePath,
                uiState = aiScanState,
                onRetry = { viewModel.analyzeImageWithAi(screen.sourcePath) },
                onApplySelected = { suggestedTitle, selectedDocs ->
                    viewModel.commitAiScanResult(
                        sourcePath = screen.sourcePath,
                        target = screen.target,
                        suggestedTitle = suggestedTitle,
                        selectedDocs = selectedDocs,
                        onFinished = { currentScreen = AppScreen.Editor },
                    )
                },
                onUseManualCrop = {
                    viewModel.resetAiScanState()
                    when (val target = screen.target) {
                        AiScanTarget.CreateNewDocument -> {
                            viewModel.createDocumentFromFiles(listOf(screen.sourcePath)) {
                                currentScreen = AppScreen.Editor
                            }
                        }

                        is AiScanTarget.InsertPages -> {
                            viewModel.insertPagesFromFiles(
                                target.docId,
                                target.position,
                                target.currentPageIndex,
                                listOf(screen.sourcePath),
                                onDone = { currentScreen = AppScreen.Editor },
                            )
                        }

                        is AiScanTarget.SmartFixExistingPage -> {
                            currentScreen = screen.returnTo
                        }
                    }
                },
                onCancel = {
                    viewModel.resetAiScanState()
                    currentScreen = screen.returnTo
                },
            )
        }
    }

    if (showCustomizeSheet) {
        CustomizeToolbarSheet(
            enabledTools = enabledTools,
            onToggleTool = viewModel::setToolEnabled,
            onResetDefault = viewModel::resetToolbarDefaults,
            onDismiss = { showCustomizeSheet = false },
        )
    }
}
