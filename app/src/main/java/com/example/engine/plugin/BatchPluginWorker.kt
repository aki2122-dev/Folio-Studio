package com.example.engine.plugin

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.data.local.FolioDatabase
import com.example.data.local.LocalBookEntity
import com.example.data.local.OpdsCredentialStore
import com.example.data.model.BookItem
import com.example.data.model.PluginCategory
import com.example.data.model.PluginItem
import com.example.data.remote.CloudSyncRepository
import com.example.data.remote.MetadataNetworkService
import com.example.engine.epub.EpubEditorService
import com.example.engine.epub.EpubEngine

/**
 * WorkManager CoroutineWorker for reliable batch plugin execution across the user's library.
 * Automatically creates a rollback snapshot per book before mutating archives and reports progress.
 */
class BatchPluginWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val pluginId = inputData.getString(KEY_PLUGIN_ID) ?: return Result.failure(
            workDataOf(KEY_RESULT_MESSAGE to "Missing plugin ID.")
        )

        val db = FolioDatabase.getInstance(applicationContext)
        val epubEngine = EpubEngine(applicationContext)
        val editorService = EpubEditorService(applicationContext, epubEngine)
        val credStore = OpdsCredentialStore(applicationContext)
        val metadataService = MetadataNetworkService(credStore)
        val pluginEngine = PluginEngine(epubEngine, editorService, metadataService)
        val cloudSync = CloudSyncRepository(applicationContext)

        val pluginEntity = db.pluginDao().getAllPluginsOnce().firstOrNull { it.id == pluginId }
            ?: return Result.failure(workDataOf(KEY_RESULT_MESSAGE to "Plugin not found."))

        val pluginItem = PluginItem(
            id = pluginEntity.id,
            pluginKey = pluginEntity.pluginKey,
            name = pluginEntity.name,
            category = PluginCategory.fromRaw(pluginEntity.category),
            enabled = pluginEntity.enabled,
            customRecipe = pluginEntity.customRecipe,
            description = pluginEntity.description,
            recipeJson = pluginEntity.recipeJson
        )

        val localBooks = db.bookDao().getAllBooksOnce()
        if (localBooks.isEmpty()) {
            return Result.success(workDataOf(KEY_RESULT_MESSAGE to "No books in library to process."))
        }

        var processed = 0
        var updatedCount = 0

        for (entity in localBooks) {
            val book = entity.toBookItem(epubEngine.hasRollbackSnapshot(entity.id))
            val outcome = pluginEngine.runPluginOnBook(pluginItem, book)
            processed++
            if (outcome.success && outcome.updatedBook != null) {
                val u = outcome.updatedBook
                db.bookDao().upsertBook(
                    entity.copy(
                        title = u.title,
                        series = u.series,
                        publisher = u.publisher,
                        isbn = u.isbn,
                        description = u.description,
                        tagsCsv = u.tags.joinToString("|"),
                        shelf = u.shelf,
                        coverUrl = u.coverUrl,
                        localFileHash = u.localFileHash,
                        lastEditedSummary = u.lastEditedSummary,
                        updatedAtMillis = u.updatedAtMillis
                    )
                )
                // Optional cloud sync only when user is authenticated
                if (cloudSync.currentUserIdOrNull() != null) {
                    cloudSync.upsertBook(u)
                }
                updatedCount++
            }
            setProgress(
                workDataOf(
                    KEY_PROGRESS_DONE to processed,
                    KEY_PROGRESS_TOTAL to localBooks.size
                )
            )
        }

        val summary = "Batch '${pluginItem.name}' finished: $updatedCount of ${localBooks.size} books updated (snapshots saved)."
        return Result.success(workDataOf(KEY_RESULT_MESSAGE to summary))
    }

    private fun LocalBookEntity.toBookItem(hasSnapshot: Boolean): BookItem = BookItem(
        id = id,
        title = title,
        authors = authorsCsv.split("|").filter { it.isNotBlank() },
        series = series,
        seriesIndex = seriesIndex,
        isbn = isbn,
        publisher = publisher,
        language = language,
        description = description,
        tags = tagsCsv.split("|").filter { it.isNotBlank() },
        shelf = shelf,
        rating = rating,
        format = format,
        coverUrl = coverUrl,
        localCoverPath = localCoverPath,
        localEpubPath = localEpubPath,
        localFileHash = localFileHash,
        wordCount = wordCount,
        chapterCount = chapterCount,
        readingProgress = readingProgress,
        lastEditedSummary = lastEditedSummary,
        opdsSourceUrl = opdsSourceUrl,
        hasRollbackSnapshot = hasSnapshot,
        syncedToCloud = syncedToCloud,
        updatedAtMillis = updatedAtMillis
    )

    companion object {
        const val KEY_PLUGIN_ID = "plugin_id"
        const val KEY_PROGRESS_DONE = "progress_done"
        const val KEY_PROGRESS_TOTAL = "progress_total"
        const val KEY_RESULT_MESSAGE = "result_message"
    }
}
