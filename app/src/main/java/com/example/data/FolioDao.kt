package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface FolioDao {

    @Transaction
    @Query("SELECT * FROM documents ORDER BY updatedAt DESC")
    fun observeAllDocumentsWithPages(): Flow<List<DocumentWithPages>>

    @Transaction
    @Query("SELECT * FROM documents WHERE id = :docId")
    fun observeDocumentWithPages(docId: Long): Flow<DocumentWithPages?>

    @Query("SELECT * FROM documents WHERE id = :docId")
    suspend fun getDocumentById(docId: Long): DocumentEntity?

    @Query("SELECT * FROM pages WHERE documentId = :docId ORDER BY positionIndex ASC")
    suspend fun getPagesForDocument(docId: Long): List<PageEntity>

    @Query("SELECT * FROM pages WHERE id = :pageId")
    suspend fun getPageById(pageId: Long): PageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDocument(document: DocumentEntity): Long

    @Update
    suspend fun updateDocument(document: DocumentEntity)

    @Query("UPDATE documents SET title = :title, updatedAt = :updatedAt WHERE id = :docId")
    suspend fun renameDocument(docId: Long, title: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE documents SET pageNumberJson = :pageNumberJson, updatedAt = :updatedAt WHERE id = :docId")
    suspend fun updatePageNumberConfig(
        docId: Long,
        pageNumberJson: String,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE documents SET updatedAt = :updatedAt WHERE id = :docId")
    suspend fun touchDocument(docId: Long, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM documents WHERE id = :docId")
    suspend fun deleteDocumentById(docId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPage(page: PageEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPages(pages: List<PageEntity>): List<Long>

    @Update
    suspend fun updatePage(page: PageEntity)

    @Update
    suspend fun updatePages(pages: List<PageEntity>)

    @Query("DELETE FROM pages WHERE id = :pageId")
    suspend fun deletePageById(pageId: Long)

    @Query("UPDATE pages SET positionIndex = positionIndex + :shift WHERE documentId = :docId AND positionIndex >= :fromIndex")
    suspend fun shiftPagesUp(docId: Long, fromIndex: Int, shift: Int)

    @Transaction
    suspend fun insertPageEntitiesAtIndex(
        docId: Long,
        insertIndex: Int,
        draftPages: List<PageEntity>,
    ): Int {
        if (draftPages.isEmpty()) return insertIndex
        val existing = getPagesForDocument(docId)
        val clamped = insertIndex.coerceIn(0, existing.size)
        shiftPagesUp(docId, clamped, draftPages.size)
        val normalized = draftPages.mapIndexed { offset, page ->
            page.copy(id = 0, documentId = docId, positionIndex = clamped + offset)
        }
        insertPages(normalized)
        touchDocument(docId)
        return clamped
    }

    @Transaction
    suspend fun insertPagesAtIndex(
        docId: Long,
        insertIndex: Int,
        imagePaths: List<String>,
        cropQuadJsons: List<String> = emptyList(),
    ): Int {
        if (imagePaths.isEmpty()) return insertIndex
        val draftPages = imagePaths.mapIndexed { offset, path ->
            PageEntity(
                documentId = docId,
                positionIndex = offset,
                originalImagePath = path,
                cropQuadJson = cropQuadJsons.getOrNull(offset) ?: "",
            )
        }
        return insertPageEntitiesAtIndex(docId, insertIndex, draftPages)
    }

    @Transaction
    suspend fun reindexPages(docId: Long, orderedPageIds: List<Long>) {
        val current = getPagesForDocument(docId).associateBy { it.id }
        val updated = orderedPageIds.mapIndexedNotNull { idx, pageId ->
            current[pageId]?.copy(positionIndex = idx)
        }
        if (updated.isNotEmpty()) {
            updatePages(updated)
            touchDocument(docId)
        }
    }

    @Transaction
    suspend fun applyFilterToAllPages(docId: Long, filterPreset: String) {
        val current = getPagesForDocument(docId)
        val now = System.currentTimeMillis()
        updatePages(current.map { it.copy(filterPreset = filterPreset, updatedAt = now) })
        touchDocument(docId, now)
    }

    @Transaction
    suspend fun restoreDeletedPage(page: PageEntity) {
        val existing = getPagesForDocument(page.documentId)
        val clamped = page.positionIndex.coerceIn(0, existing.size)
        shiftPagesUp(page.documentId, clamped, 1)
        insertPage(page.copy(id = 0, positionIndex = clamped))
        touchDocument(page.documentId)
    }
}
