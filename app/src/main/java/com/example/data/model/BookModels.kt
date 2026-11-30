package com.example.data.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class PluginCategory {
    METADATA,
    EDITOR_POLISH,
    MAINTENANCE,
    OPDS;

    companion object {
        fun fromRaw(raw: String?): PluginCategory =
            entries.firstOrNull { it.name == raw } ?: MAINTENANCE
    }
}

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

/**
 * Firestore-synced book catalog metadata record.
 * Strictly avoids "is"-prefixed Booleans and never stores "id" inside written maps.
 */
@Keep
@IgnoreExtraProperties
data class CloudBookRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val authors: List<String> = emptyList(),
    val series: String? = null,
    val seriesIndex: Double? = null,
    val isbn: String? = null,
    val publisher: String? = null,
    val language: String? = null,
    val description: String? = null,
    val tags: List<String> = emptyList(),
    val shelf: String? = null,
    val rating: Int = 0,
    val format: String = "EPUB",
    val coverUrl: String? = null,
    val localFileHash: String? = null,
    val wordCount: Int = 0,
    val chapterCount: Int = 0,
    val readingProgress: Double = 0.0,
    val lastEditedSummary: String? = null,
    val opdsSourceUrl: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudPluginConfig(
    @DocumentId val id: String = "",
    val userId: String = "",
    val pluginKey: String = "",
    val name: String = "",
    val category: String = PluginCategory.MAINTENANCE.name,
    val enabled: Boolean = true,
    val customRecipe: Boolean = false,
    val description: String = "",
    val recipeJson: String? = null,
    val settings: Map<String, String>? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudOpdsConnection(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val serverUrl: String = "",
    val requiresAuth: Boolean = false,
    val bookCountHint: Int = 0,
    @ServerTimestamp val lastSyncedAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

/**
 * Unified UI-facing book model merging local EPUB storage state and optional cloud sync metadata.
 */
data class BookItem(
    val id: String,
    val title: String,
    val authors: List<String>,
    val series: String = "",
    val seriesIndex: Double? = null,
    val isbn: String = "",
    val publisher: String = "",
    val language: String = "en",
    val description: String = "",
    val tags: List<String> = emptyList(),
    val shelf: String = "All Books",
    val rating: Int = 0,
    val format: String = "EPUB",
    val coverUrl: String? = null,
    val localCoverPath: String? = null,
    val localEpubPath: String? = null,
    val localFileHash: String? = null,
    val wordCount: Int = 0,
    val chapterCount: Int = 0,
    val readingProgress: Double = 0.0,
    val lastEditedSummary: String? = null,
    val opdsSourceUrl: String? = null,
    val hasRollbackSnapshot: Boolean = false,
    val syncedToCloud: Boolean = false,
    val updatedAtMillis: Long = System.currentTimeMillis()
) {
    val hasLocalFile: Boolean
        get() = !localEpubPath.isNullOrBlank()

    val isCloudOnly: Boolean
        get() = syncedToCloud && !hasLocalFile

    val authorsDisplay: String
        get() = authors.ifEmpty { listOf("Unknown Author") }.joinToString(", ")
}

data class PluginItem(
    val id: String,
    val pluginKey: String,
    val name: String,
    val category: PluginCategory,
    val enabled: Boolean,
    val customRecipe: Boolean,
    val description: String,
    val recipeJson: String? = null,
    val settings: Map<String, String> = emptyMap()
)

data class OpdsConnectionItem(
    val id: String,
    val name: String,
    val serverUrl: String,
    val requiresAuth: Boolean = false,
    val bookCountHint: Int = 0,
    val lastSyncedMillis: Long? = null
)

data class MetadataCandidate(
    val source: String,
    val title: String,
    val authors: List<String>,
    val publisher: String?,
    val isbn: String?,
    val description: String?,
    val tags: List<String>,
    val coverUrl: String?,
    val language: String?
)

data class OpdsFeedEntry(
    val title: String,
    val author: String,
    val summary: String,
    val epubDownloadUrl: String?,
    val coverUrl: String?,
    val categories: List<String>,
    val language: String?
)
