package com.example.data

import androidx.compose.runtime.Immutable
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

@Immutable
@Entity(tableName = "documents")
data class DocumentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val pageNumberJson: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Immutable
@Entity(
    tableName = "pages",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("documentId")],
)
data class PageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val documentId: Long,
    val positionIndex: Int,
    val originalImagePath: String,
    val previewImagePath: String? = null,
    val rotationDegrees: Int = 0,
    val filterPreset: String = FilterPreset.ORIGINAL.name,
    val cropQuadJson: String = "",
    val textOverlaysJson: String = "",
    val markupItemsJson: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
)

@Immutable
data class DocumentWithPages(
    @Embedded val document: DocumentEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "documentId",
    )
    val pages: List<PageEntity>,
) {
    val sortedPages: List<PageEntity>
        get() = pages.sortedBy { it.positionIndex }
}
