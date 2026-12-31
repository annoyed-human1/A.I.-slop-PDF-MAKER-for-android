package com.example.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class PdfRepository(
    private val context: Context,
    private val dao: FolioDao,
) {
    val pagesDir: File = File(context.filesDir, "pages").apply { mkdirs() }
    val pdfCacheDir: File = File(context.cacheDir, "pdfs").apply { mkdirs() }

    val allDocuments: Flow<List<DocumentWithPages>> = dao.observeAllDocumentsWithPages()

    fun observeDocument(docId: Long): Flow<DocumentWithPages?> = dao.observeDocumentWithPages(docId)

    fun createTempImageFile(): File =
        File(pagesDir, "scan_${UUID.randomUUID()}.jpg")

    suspend fun copyUriToPrivateStorage(uri: Uri): String = withContext(Dispatchers.IO) {
        val dest = createTempImageFile()
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val sourceFile = File(uri.path!!)
            if (!sourceFile.exists() || sourceFile.length() == 0L) {
                error("Scanned image file is missing or empty")
            }
            sourceFile.copyTo(dest, overwrite = true)
        } else {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { output ->
                    input.copyTo(output)
                }
            } ?: error("Unable to read selected photo")
        }
        if (!dest.exists() || dest.length() == 0L) {
            error("Copied image file is empty")
        }
        dest.absolutePath
    }

    suspend fun copyFilePathsOrUris(uris: List<Uri>): List<String> = withContext(Dispatchers.IO) {
        uris.mapNotNull { uri ->
            runCatching { copyUriToPrivateStorage(uri) }
                .onFailure { android.util.Log.w("PdfRepository", "Failed to copy URI: $uri", it) }
                .getOrNull()
        }
    }

    suspend fun duplicateImageFile(sourcePath: String): String = withContext(Dispatchers.IO) {
        val dest = createTempImageFile()
        File(sourcePath).copyTo(dest, overwrite = true)
        dest.absolutePath
    }

    suspend fun createDocumentFromPageEntities(
        pages: List<PageEntity>,
        title: String? = null,
    ): Long = withContext(Dispatchers.IO) {
        val defaultTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Scan ${SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())}"
        val docId = dao.insertDocument(DocumentEntity(title = defaultTitle))
        dao.insertPageEntitiesAtIndex(docId, 0, pages)
        docId
    }

    suspend fun insertPageEntitiesAtPosition(
        docId: Long,
        position: InsertPosition,
        currentPageIndex: Int,
        pages: List<PageEntity>,
    ): Int = withContext(Dispatchers.IO) {
        val count = dao.getPagesForDocument(docId).size
        val targetIndex = when (position) {
            InsertPosition.START -> 0
            InsertPosition.BEFORE_CURRENT -> currentPageIndex.coerceIn(0, count)
            InsertPosition.AFTER_CURRENT -> (currentPageIndex + 1).coerceIn(0, count)
            InsertPosition.END -> count
        }
        dao.insertPageEntitiesAtIndex(docId, targetIndex, pages)
    }

    suspend fun createDocumentFromImages(
        imagePaths: List<String>,
        title: String? = null,
        cropQuads: List<CropQuad?> = emptyList(),
    ): Long = withContext(Dispatchers.IO) {
        val defaultTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Scan ${SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())}"
        val docId = dao.insertDocument(DocumentEntity(title = defaultTitle))
        val encodedQuads = cropQuads.map { q ->
            if (q == null || q.isFullFrame()) "" else OverlaySerializer.encodeCropQuad(q)
        }
        dao.insertPagesAtIndex(docId, 0, imagePaths, encodedQuads)
        docId
    }

    suspend fun insertPagesAtPosition(
        docId: Long,
        position: InsertPosition,
        currentPageIndex: Int,
        imagePaths: List<String>,
        cropQuads: List<CropQuad?> = emptyList(),
    ): Int = withContext(Dispatchers.IO) {
        val count = dao.getPagesForDocument(docId).size
        val targetIndex = when (position) {
            InsertPosition.START -> 0
            InsertPosition.BEFORE_CURRENT -> currentPageIndex.coerceIn(0, count)
            InsertPosition.AFTER_CURRENT -> (currentPageIndex + 1).coerceIn(0, count)
            InsertPosition.END -> count
        }
        val encodedQuads = cropQuads.map { q ->
            if (q == null || q.isFullFrame()) "" else OverlaySerializer.encodeCropQuad(q)
        }
        dao.insertPagesAtIndex(docId, targetIndex, imagePaths, encodedQuads)
    }

    suspend fun replacePageImage(
        pageId: Long,
        newImagePath: String,
        resetEdits: Boolean,
        detectedCropQuad: CropQuad? = null,
    ): String? = withContext(Dispatchers.IO) {
        val page = dao.getPageById(pageId) ?: return@withContext null
        val oldPath = page.originalImagePath
        val quadJson = when {
            detectedCropQuad != null && !detectedCropQuad.isFullFrame() ->
                OverlaySerializer.encodeCropQuad(detectedCropQuad)
            resetEdits -> ""
            else -> page.cropQuadJson
        }
        val updated = if (resetEdits) {
            page.copy(
                originalImagePath = newImagePath,
                rotationDegrees = 0,
                filterPreset = FilterPreset.ORIGINAL.name,
                cropQuadJson = quadJson,
                textOverlaysJson = "",
                markupItemsJson = "",
                updatedAt = System.currentTimeMillis(),
            )
        } else {
            page.copy(
                originalImagePath = newImagePath,
                cropQuadJson = quadJson,
                updatedAt = System.currentTimeMillis(),
            )
        }
        dao.updatePage(updated)
        dao.touchDocument(page.documentId)
        oldPath
    }

    suspend fun updatePage(page: PageEntity) = withContext(Dispatchers.IO) {
        dao.updatePage(page.copy(updatedAt = System.currentTimeMillis()))
        dao.touchDocument(page.documentId)
    }

    suspend fun rotatePageClockwise(pageId: Long) = withContext(Dispatchers.IO) {
        val page = dao.getPageById(pageId) ?: return@withContext
        val nextRotation = (page.rotationDegrees + 90) % 360
        dao.updatePage(page.copy(rotationDegrees = nextRotation, updatedAt = System.currentTimeMillis()))
        dao.touchDocument(page.documentId)
    }

    suspend fun applyFilterToAll(docId: Long, preset: FilterPreset) = withContext(Dispatchers.IO) {
        dao.applyFilterToAllPages(docId, preset.name)
    }

    suspend fun reorderPages(docId: Long, orderedPageIds: List<Long>) = withContext(Dispatchers.IO) {
        dao.reindexPages(docId, orderedPageIds)
    }

    suspend fun renameDocument(docId: Long, newTitle: String) = withContext(Dispatchers.IO) {
        val clean = newTitle.trim()
        if (clean.isNotEmpty()) {
            dao.renameDocument(docId, clean)
        }
    }

    suspend fun updatePageNumberConfig(docId: Long, config: PageNumberConfig) = withContext(Dispatchers.IO) {
        dao.updatePageNumberConfig(docId, OverlaySerializer.encodePageNumberConfig(config))
    }

    suspend fun deletePageTemporarily(page: PageEntity) = withContext(Dispatchers.IO) {
        dao.deletePageById(page.id)
        val remaining = dao.getPagesForDocument(page.documentId)
        dao.reindexPages(page.documentId, remaining.map { it.id })
    }

    suspend fun restorePage(page: PageEntity) = withContext(Dispatchers.IO) {
        dao.restoreDeletedPage(page)
    }

    fun deleteFileQuietly(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching { File(path).delete() }
    }

    suspend fun deleteDocument(docId: Long) = withContext(Dispatchers.IO) {
        val pages = dao.getPagesForDocument(docId)
        dao.deleteDocumentById(docId)
        pages.forEach { deleteFileQuietly(it.originalImagePath) }
    }
}
