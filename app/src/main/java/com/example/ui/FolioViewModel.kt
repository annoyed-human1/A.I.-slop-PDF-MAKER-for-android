package com.example.ui

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.CropQuad
import com.example.data.DocumentWithPages
import com.example.data.EditorTool
import com.example.data.ExportQuality
import com.example.data.FilterPreset
import com.example.data.FolioDatabase
import com.example.data.HomeLayoutConfig
import com.example.data.HomeLayoutMode
import com.example.data.InsertPosition
import com.example.data.MarkupItem
import com.example.data.OverlaySerializer
import com.example.data.PageEntity
import com.example.data.PageNumberConfig
import com.example.data.PageSizeOption
import com.example.data.PdfRepository
import com.example.data.TextOverlayItem
import com.example.data.ToolbarPreferences
import com.example.engine.AiDetectedDocument
import com.example.engine.AiScanEngine
import com.example.engine.AiScanResult
import com.example.engine.ImagePipeline
import com.example.engine.PdfExportEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

private const val TAG = "FolioViewModel"

sealed interface ExportState {
    data object Idle : ExportState
    data class Working(val progress: Float) : ExportState
    data class Ready(val file: File, val displayName: String) : ExportState
    data class SavedToDevice(val displayName: String) : ExportState
    data class Error(val message: String) : ExportState
}

sealed interface AiScanUiState {
    data object Idle : AiScanUiState
    data object Analyzing : AiScanUiState
    data class Success(val result: AiScanResult) : AiScanUiState
    data class Error(val message: String) : AiScanUiState
}

sealed interface CameraMode {
    data object CreateNewDocument : CameraMode
    data class InsertPages(
        val docId: Long,
        val position: InsertPosition,
        val currentPageIndex: Int,
    ) : CameraMode
    data class RetakePage(
        val docId: Long,
        val pageId: Long,
        val pageIndex: Int,
        val resetEdits: Boolean,
    ) : CameraMode
}

sealed interface AiScanTarget {
    data object CreateNewDocument : AiScanTarget
    data class InsertPages(
        val docId: Long,
        val position: InsertPosition,
        val currentPageIndex: Int,
    ) : AiScanTarget
    data class SmartFixExistingPage(
        val docId: Long,
        val pageId: Long,
        val pageIndex: Int,
    ) : AiScanTarget
}

class FolioViewModel(application: Application) : AndroidViewModel(application) {

    private val database = FolioDatabase.getInstance(application)
    val repository = PdfRepository(application, database.folioDao())
    private val toolbarPrefs = ToolbarPreferences(application)

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val allDocuments: StateFlow<List<DocumentWithPages>> = repository.allDocuments
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val filteredDocuments: StateFlow<List<DocumentWithPages>> = combine(
        allDocuments,
        searchQuery,
    ) { docs, query ->
        val q = query.trim().lowercase()
        if (q.isEmpty()) docs else docs.filter { it.document.title.lowercase().contains(q) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val enabledTools: StateFlow<Set<EditorTool>> = toolbarPrefs.enabledTools
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            EditorTool.entries.toSet(),
        )

    val homeLayoutConfig: StateFlow<HomeLayoutConfig> = toolbarPrefs.homeLayoutConfig
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            HomeLayoutConfig(),
        )

    private val _activeDocId = MutableStateFlow<Long?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val activeDocument: StateFlow<DocumentWithPages?> = _activeDocId
        .flatMapLatest { id ->
            if (id == null) flowOf(null) else repository.observeDocument(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _requestedPageIndex = MutableStateFlow<Int?>(null)
    val requestedPageIndex: StateFlow<Int?> = _requestedPageIndex.asStateFlow()

    private val _exportState = MutableStateFlow<ExportState>(ExportState.Idle)
    val exportState: StateFlow<ExportState> = _exportState.asStateFlow()

    private val _aiScanState = MutableStateFlow<AiScanUiState>(AiScanUiState.Idle)
    val aiScanState: StateFlow<AiScanUiState> = _aiScanState.asStateFlow()

    private var pendingDeletedPage: PageEntity? = null

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun selectDocument(docId: Long) {
        _activeDocId.value = docId
    }

    fun consumeRequestedPageIndex() {
        _requestedPageIndex.value = null
    }

    fun setToolEnabled(tool: EditorTool, enabled: Boolean) {
        viewModelScope.launch {
            toolbarPrefs.setToolEnabled(tool, enabled)
        }
    }

    fun resetToolbarDefaults() {
        viewModelScope.launch {
            toolbarPrefs.resetAllToEnabled()
        }
    }

    fun updateHomeLayout(config: HomeLayoutConfig) {
        viewModelScope.launch {
            toolbarPrefs.updateHomeLayout { config }
        }
    }

    fun quickToggleHomeLayoutMode() {
        viewModelScope.launch {
            toolbarPrefs.updateHomeLayout { current ->
                current.copy(
                    mode = if (current.mode == HomeLayoutMode.BLOCKS) {
                        HomeLayoutMode.LIST
                    } else {
                        HomeLayoutMode.BLOCKS
                    }
                )
            }
        }
    }

    fun resetHomeLayout() {
        viewModelScope.launch {
            toolbarPrefs.resetHomeLayout()
        }
    }

    fun updatePageNumberConfig(docId: Long, config: PageNumberConfig) {
        viewModelScope.launch {
            repository.updatePageNumberConfig(docId, config)
        }
    }

    fun analyzeImageWithAi(sourcePath: String) {
        viewModelScope.launch {
            _aiScanState.value = AiScanUiState.Analyzing
            try {
                val bitmap = ImagePipeline.renderRawUncroppedBitmap(sourcePath, 1280)
                    ?: throw IllegalStateException("Could not decode image for AI analysis.")
                val result = AiScanEngine.analyzeDocumentImage(bitmap)
                bitmap.recycle()
                _aiScanState.value = AiScanUiState.Success(result)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI scan timed out", e)
                _aiScanState.value = AiScanUiState.Error("AI scan timed out. Please retry or use Manual Crop.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI scan failed", e)
                _aiScanState.value = AiScanUiState.Error(
                    e.localizedMessage ?: "AI scan failed. Check your connection and try again."
                )
            }
        }
    }

    fun resetAiScanState() {
        _aiScanState.value = AiScanUiState.Idle
    }

    fun commitAiScanResult(
        sourcePath: String,
        target: AiScanTarget,
        suggestedTitle: String,
        selectedDocs: List<AiDetectedDocument>,
        onFinished: () -> Unit,
    ) {
        if (selectedDocs.isEmpty()) return
        viewModelScope.launch {
            when (target) {
                AiScanTarget.CreateNewDocument -> {
                    val drafts = selectedDocs.mapIndexed { idx, doc ->
                        val imgPath = if (idx == 0) sourcePath else repository.duplicateImageFile(sourcePath)
                        PageEntity(
                            documentId = 0,
                            positionIndex = idx,
                            originalImagePath = imgPath,
                            rotationDegrees = doc.rotationDegrees,
                            filterPreset = doc.recommendedFilter.name,
                            cropQuadJson = if (doc.cropQuad.isFullFrame()) "" else OverlaySerializer.encodeCropQuad(doc.cropQuad),
                        )
                    }
                    val docId = repository.createDocumentFromPageEntities(drafts, title = suggestedTitle)
                    _activeDocId.value = docId
                    _requestedPageIndex.value = 0
                }

                is AiScanTarget.InsertPages -> {
                    val drafts = selectedDocs.mapIndexed { idx, doc ->
                        val imgPath = if (idx == 0) sourcePath else repository.duplicateImageFile(sourcePath)
                        PageEntity(
                            documentId = target.docId,
                            positionIndex = idx,
                            originalImagePath = imgPath,
                            rotationDegrees = doc.rotationDegrees,
                            filterPreset = doc.recommendedFilter.name,
                            cropQuadJson = if (doc.cropQuad.isFullFrame()) "" else OverlaySerializer.encodeCropQuad(doc.cropQuad),
                        )
                    }
                    val insertedAt = repository.insertPageEntitiesAtPosition(
                        target.docId,
                        target.position,
                        target.currentPageIndex,
                        drafts,
                    )
                    _requestedPageIndex.value = insertedAt
                }

                is AiScanTarget.SmartFixExistingPage -> {
                    val first = selectedDocs.first()
                    val pages = database.folioDao().getPagesForDocument(target.docId)
                    val current = pages.firstOrNull { it.id == target.pageId }
                    if (current != null) {
                        repository.updatePage(
                            current.copy(
                                rotationDegrees = first.rotationDegrees,
                                filterPreset = first.recommendedFilter.name,
                                cropQuadJson = if (first.cropQuad.isFullFrame()) "" else OverlaySerializer.encodeCropQuad(first.cropQuad),
                            )
                        )
                    }
                    // If AI found MORE than 1 document in that existing page, split extras right after it!
                    if (selectedDocs.size > 1) {
                        val extras = selectedDocs.drop(1).mapIndexed { idx, doc ->
                            val dupPath = repository.duplicateImageFile(sourcePath)
                            PageEntity(
                                documentId = target.docId,
                                positionIndex = idx,
                                originalImagePath = dupPath,
                                rotationDegrees = doc.rotationDegrees,
                                filterPreset = doc.recommendedFilter.name,
                                cropQuadJson = if (doc.cropQuad.isFullFrame()) "" else OverlaySerializer.encodeCropQuad(doc.cropQuad),
                            )
                        }
                        repository.insertPageEntitiesAtPosition(
                            target.docId,
                            InsertPosition.AFTER_CURRENT,
                            target.pageIndex,
                            extras,
                        )
                    }
                }
            }
            _aiScanState.value = AiScanUiState.Idle
            onFinished()
        }
    }

    fun copyUriForAiReview(uri: Uri, onReady: (String) -> Unit) {
        viewModelScope.launch {
            val path = runCatching { repository.copyUriToPrivateStorage(uri) }.getOrNull() ?: return@launch
            onReady(path)
        }
    }

    fun createDocumentFromUris(
        uris: List<Uri>,
        onError: ((String) -> Unit)? = null,
        onCreated: (Long) -> Unit,
    ) {
        if (uris.isEmpty()) {
            onError?.invoke("No scanned images were returned.")
            return
        }
        viewModelScope.launch {
            val paths = repository.copyFilePathsOrUris(uris)
            if (paths.isNotEmpty()) {
                val docId = repository.createDocumentFromImages(paths)
                _activeDocId.value = docId
                _requestedPageIndex.value = 0
                onCreated(docId)
            } else {
                onError?.invoke("Could not read the scanned image(s). Please try Studio Camera.")
            }
        }
    }

    fun createDocumentFromFiles(
        paths: List<String>,
        cropQuads: List<CropQuad?> = emptyList(),
        onCreated: (Long) -> Unit,
    ) {
        if (paths.isEmpty()) return
        viewModelScope.launch {
            val docId = repository.createDocumentFromImages(paths, cropQuads = cropQuads)
            _activeDocId.value = docId
            _requestedPageIndex.value = 0
            onCreated(docId)
        }
    }

    fun insertPagesFromUris(
        docId: Long,
        position: InsertPosition,
        currentPageIndex: Int,
        uris: List<Uri>,
        onError: ((String) -> Unit)? = null,
    ) {
        if (uris.isEmpty()) {
            onError?.invoke("No scanned images were returned.")
            return
        }
        viewModelScope.launch {
            val paths = repository.copyFilePathsOrUris(uris)
            if (paths.isNotEmpty()) {
                val insertedAt = repository.insertPagesAtPosition(docId, position, currentPageIndex, paths)
                _requestedPageIndex.value = insertedAt
            } else {
                onError?.invoke("Could not read the scanned image(s). Please try Studio Camera.")
            }
        }
    }

    fun insertPagesFromFiles(
        docId: Long,
        position: InsertPosition,
        currentPageIndex: Int,
        paths: List<String>,
        cropQuads: List<CropQuad?> = emptyList(),
        onDone: () -> Unit = {},
    ) {
        if (paths.isEmpty()) {
            onDone()
            return
        }
        viewModelScope.launch {
            val insertedAt = repository.insertPagesAtPosition(docId, position, currentPageIndex, paths, cropQuads)
            _requestedPageIndex.value = insertedAt
            onDone()
        }
    }

    fun retakePageFromUri(
        pageId: Long,
        uri: Uri,
        resetEdits: Boolean,
        onError: ((String) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            val newPath = runCatching { repository.copyUriToPrivateStorage(uri) }
                .onFailure { Log.w(TAG, "Failed to copy retake URI: $uri", it) }
                .getOrNull()
            if (newPath == null) {
                onError?.invoke("Could not read the scanned image. Please try Studio Camera.")
                return@launch
            }
            val oldPath = repository.replacePageImage(pageId, newPath, resetEdits)
            repository.deleteFileQuietly(oldPath)
        }
    }

    fun retakePageFromFile(
        pageId: Long,
        newPath: String,
        resetEdits: Boolean,
        detectedCropQuad: CropQuad? = null,
        onDone: () -> Unit = {},
    ) {
        viewModelScope.launch {
            val oldPath = repository.replacePageImage(pageId, newPath, resetEdits, detectedCropQuad)
            repository.deleteFileQuietly(oldPath)
            onDone()
        }
    }

    fun rotatePage(pageId: Long) {
        viewModelScope.launch {
            repository.rotatePageClockwise(pageId)
        }
    }

    fun updatePageFilter(page: PageEntity, preset: FilterPreset) {
        viewModelScope.launch {
            repository.updatePage(page.copy(filterPreset = preset.name))
        }
    }

    fun applyFilterToAll(docId: Long, preset: FilterPreset) {
        viewModelScope.launch {
            repository.applyFilterToAll(docId, preset)
        }
    }

    fun updatePageCrop(page: PageEntity, quad: CropQuad) {
        viewModelScope.launch {
            val encoded = if (quad.isFullFrame()) "" else OverlaySerializer.encodeCropQuad(quad)
            repository.updatePage(page.copy(cropQuadJson = encoded))
        }
    }

    fun updatePageMarkup(page: PageEntity, items: List<MarkupItem>) {
        viewModelScope.launch {
            val encoded = if (items.isEmpty()) "" else OverlaySerializer.encodeMarkupItems(items)
            repository.updatePage(page.copy(markupItemsJson = encoded))
        }
    }

    fun updatePageTextOverlays(page: PageEntity, items: List<TextOverlayItem>) {
        viewModelScope.launch {
            val encoded = if (items.isEmpty()) "" else OverlaySerializer.encodeTextOverlays(items)
            repository.updatePage(page.copy(textOverlaysJson = encoded))
        }
    }

    fun reorderPages(docId: Long, orderedPageIds: List<Long>) {
        viewModelScope.launch {
            repository.reorderPages(docId, orderedPageIds)
        }
    }

    fun renameDocument(docId: Long, newTitle: String) {
        viewModelScope.launch {
            repository.renameDocument(docId, newTitle)
        }
    }

    fun deleteDocument(docId: Long) {
        viewModelScope.launch {
            repository.deleteDocument(docId)
            if (_activeDocId.value == docId) {
                _activeDocId.value = null
            }
        }
    }

    fun deletePageWithUndo(page: PageEntity) {
        pendingDeletedPage = page
        viewModelScope.launch {
            repository.deletePageTemporarily(page)
        }
    }

    fun undoDeletePage() {
        val page = pendingDeletedPage ?: return
        pendingDeletedPage = null
        viewModelScope.launch {
            repository.restorePage(page)
            _requestedPageIndex.value = page.positionIndex
        }
    }

    fun commitPendingDelete() {
        val page = pendingDeletedPage ?: return
        pendingDeletedPage = null
        repository.deleteFileQuietly(page.originalImagePath)
    }

    fun buildExportPdf(
        doc: DocumentWithPages,
        fileName: String,
        pageSize: PageSizeOption,
        quality: ExportQuality,
    ) {
        val pages = doc.sortedPages
        if (pages.isEmpty()) {
            _exportState.value = ExportState.Error("Add at least one page before exporting.")
            return
        }
        val safeName = fileName.trim().ifEmpty { doc.document.title }
            .replace(Regex("[^a-zA-Z0-9._ -]"), "_")
            .trim()
            .ifEmpty { "FolioPDF_Document" }
        val finalName = if (safeName.lowercase().endsWith(".pdf")) safeName else "$safeName.pdf"
        val outFile = File(repository.pdfCacheDir, finalName)

        viewModelScope.launch {
            _exportState.value = ExportState.Working(0.05f)
            val pageNumberConfig = OverlaySerializer.decodePageNumberConfig(doc.document.pageNumberJson)
            val result = PdfExportEngine.exportToFile(
                context = getApplication(),
                pages = pages,
                outputFile = outFile,
                pageSize = pageSize,
                quality = quality,
                pageNumberConfig = pageNumberConfig,
                onProgress = { progress -> _exportState.value = ExportState.Working(progress) },
            )
            result.fold(
                onSuccess = { _exportState.value = ExportState.Ready(it, finalName) },
                onFailure = { _exportState.value = ExportState.Error(it.message ?: "Export failed") },
            )
        }
    }

    fun saveExportedPdfToUri(file: File, displayName: String, uri: Uri) {
        viewModelScope.launch {
            val result = PdfExportEngine.copyFileToUri(getApplication(), file, uri)
            result.fold(
                onSuccess = { _exportState.value = ExportState.SavedToDevice(displayName) },
                onFailure = { _exportState.value = ExportState.Error(it.message ?: "Could not save file") },
            )
        }
    }

    fun resetExportState() {
        _exportState.value = ExportState.Idle
    }
}
