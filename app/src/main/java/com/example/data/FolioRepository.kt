package com.example.data

import android.content.Context
import android.net.Uri
import com.example.data.local.FolioDatabase
import com.example.data.local.LocalBookEntity
import com.example.data.local.LocalOpdsEntity
import com.example.data.local.LocalPluginEntity
import com.example.data.local.OpdsCredentialStore
import com.example.data.model.BookItem
import com.example.data.model.CloudBookRecord
import com.example.data.model.CloudOpdsConnection
import com.example.data.model.CloudPluginConfig
import com.example.data.model.MetadataCandidate
import com.example.data.model.OpdsConnectionItem
import com.example.data.model.OpdsFeedEntry
import com.example.data.model.PluginCategory
import com.example.data.model.PluginItem
import com.example.data.remote.CloudSyncRepository
import com.example.data.remote.MetadataNetworkService
import com.example.engine.epub.EpubEditorService
import com.example.engine.epub.EpubEngine
import com.example.engine.plugin.PluginEngine
import com.example.engine.plugin.PluginExecutionOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Offline-first hybrid repository:
 * - Works immediately without sign-in via Room + private on-device EPUB storage.
 * - When the user optionally signs in with Google, merges Firestore cloud streams seamlessly
 *   and flags remote books without local .epub files as Cloud Records.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FolioRepository(
    context: Context,
    val epubEngine: EpubEngine,
    val editorService: EpubEditorService,
    val credentialStore: OpdsCredentialStore,
    val metadataService: MetadataNetworkService,
    val pluginEngine: PluginEngine,
    val cloudSync: CloudSyncRepository
) {
    private val appContext = context.applicationContext
    private val db by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { FolioDatabase.getInstance(appContext) }
    private val bookDao by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { db.bookDao() }
    private val pluginDao by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { db.pluginDao() }
    private val opdsDao by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { db.opdsDao() }

    private val _signedInUid = MutableStateFlow<String?>(null)
    val signedInUid: StateFlow<String?> = _signedInUid.asStateFlow()

    private val _syncError = MutableStateFlow<String?>(null)
    val syncError: StateFlow<String?> = _syncError.asStateFlow()

    fun setSignedInUid(uid: String?) {
        _signedInUid.value = uid?.takeIf { it.isNotBlank() }
        if (uid == null) _syncError.value = null
    }

    suspend fun ensureDefaultsSeeded() = withContext(Dispatchers.IO) {
        val existingPlugins = pluginDao.getAllPluginsOnce()
        if (existingPlugins.isEmpty()) {
            val defaults = pluginEngine.defaultBuiltInPlugins().map { it.toLocalEntity() }
            pluginDao.upsertAll(defaults)
        }
        // Seed Standard Ebooks public OPDS bookmark on first run if empty
        if (opdsDao.getById("opds_standard_ebooks") == null &&
            bookDao.getAllBooksOnce().isEmpty()
        ) {
            opdsDao.upsertConnection(
                LocalOpdsEntity(
                    id = "opds_standard_ebooks",
                    name = "Standard Ebooks (Public OPDS)",
                    serverUrl = "https://standardebooks.org/feeds/opds/all",
                    requiresAuth = false,
                    bookCountHint = 0
                )
            )
        }
    }

    val booksFlow: Flow<List<BookItem>> = _signedInUid.flatMapLatest { uid ->
        val cloudFlow: Flow<List<CloudBookRecord>> = if (uid.isNullOrBlank()) {
            flowOf(emptyList())
        } else {
            cloudSync.observeCloudBooks(uid).catch { err ->
                if (err is CancellationException && err.cause == null) throw err
                _syncError.value = err.localizedMessage ?: "Cloud sync paused"
                emit(emptyList())
            }
        }
        combine(bookDao.observeAllBooks(), cloudFlow) { localList, cloudList ->
            mergeBooks(localList, cloudList)
        }
    }.flowOn(Dispatchers.IO)

    val pluginsFlow: Flow<List<PluginItem>> = _signedInUid.flatMapLatest { uid ->
        val cloudFlow: Flow<List<CloudPluginConfig>> = if (uid.isNullOrBlank()) {
            flowOf(emptyList())
        } else {
            cloudSync.observeCloudPlugins(uid).catch { err ->
                if (err is CancellationException && err.cause == null) throw err
                emit(emptyList())
            }
        }
        combine(pluginDao.observeAllPlugins(), cloudFlow) { localList, cloudList ->
            mergePlugins(localList, cloudList)
        }
    }.flowOn(Dispatchers.IO)

    val opdsConnectionsFlow: Flow<List<OpdsConnectionItem>> = _signedInUid.flatMapLatest { uid ->
        val cloudFlow: Flow<List<CloudOpdsConnection>> = if (uid.isNullOrBlank()) {
            flowOf(emptyList())
        } else {
            cloudSync.observeCloudOpdsConnections(uid).catch { err ->
                if (err is CancellationException && err.cause == null) throw err
                emit(emptyList())
            }
        }
        combine(opdsDao.observeAllConnections(), cloudFlow) { localList, cloudList ->
            mergeOpds(localList, cloudList)
        }
    }.flowOn(Dispatchers.IO)

    private fun mergeBooks(
        localList: List<LocalBookEntity>,
        cloudList: List<CloudBookRecord>
    ): List<BookItem> {
        val byId = linkedMapOf<String, BookItem>()
        for (entity in localList) {
            val fileExists = entity.localEpubPath?.let { File(it).exists() } == true
            val coverExists = entity.localCoverPath?.let { File(it).exists() } == true
            byId[entity.id] = entity.toBookItem(
                localEpubPath = if (fileExists) entity.localEpubPath else null,
                localCoverPath = if (coverExists) entity.localCoverPath else null,
                hasRollback = epubEngine.hasRollbackSnapshot(entity.id)
            )
        }
        for (cloud in cloudList) {
            if (cloud.id.isBlank()) continue
            val existing = byId[cloud.id]
            val cloudUpdated = cloud.updatedAt?.toDate()?.time ?: System.currentTimeMillis()
            if (existing == null) {
                // Cloud-only record on this device (no local .epub binary yet)
                byId[cloud.id] = BookItem(
                    id = cloud.id,
                    title = cloud.title,
                    authors = cloud.authors,
                    series = cloud.series.orEmpty(),
                    seriesIndex = cloud.seriesIndex,
                    isbn = cloud.isbn.orEmpty(),
                    publisher = cloud.publisher.orEmpty(),
                    language = cloud.language.orEmpty().ifBlank { "en" },
                    description = cloud.description.orEmpty(),
                    tags = cloud.tags,
                    shelf = cloud.shelf.orEmpty().ifBlank { "All Books" },
                    rating = cloud.rating,
                    format = cloud.format,
                    coverUrl = cloud.coverUrl,
                    localCoverPath = null,
                    localEpubPath = null,
                    localFileHash = cloud.localFileHash,
                    wordCount = cloud.wordCount,
                    chapterCount = cloud.chapterCount,
                    readingProgress = cloud.readingProgress,
                    lastEditedSummary = cloud.lastEditedSummary,
                    opdsSourceUrl = cloud.opdsSourceUrl,
                    hasRollbackSnapshot = false,
                    syncedToCloud = true,
                    updatedAtMillis = cloudUpdated
                )
            } else {
                // Merge cloud metadata if cloud is newer, always preserving local file & cover paths
                byId[cloud.id] = if (cloudUpdated > existing.updatedAtMillis) {
                    existing.copy(
                        title = cloud.title,
                        authors = cloud.authors,
                        series = cloud.series.orEmpty(),
                        seriesIndex = cloud.seriesIndex,
                        isbn = cloud.isbn.orEmpty(),
                        publisher = cloud.publisher.orEmpty(),
                        language = cloud.language.orEmpty().ifBlank { existing.language },
                        description = cloud.description.orEmpty(),
                        tags = cloud.tags,
                        shelf = cloud.shelf.orEmpty().ifBlank { existing.shelf },
                        rating = cloud.rating,
                        coverUrl = cloud.coverUrl ?: existing.coverUrl,
                        readingProgress = cloud.readingProgress,
                        lastEditedSummary = cloud.lastEditedSummary ?: existing.lastEditedSummary,
                        opdsSourceUrl = cloud.opdsSourceUrl ?: existing.opdsSourceUrl,
                        syncedToCloud = true,
                        updatedAtMillis = cloudUpdated
                    )
                } else {
                    existing.copy(syncedToCloud = true)
                }
            }
        }
        return byId.values.sortedByDescending { it.updatedAtMillis }
    }

    private fun mergePlugins(
        localList: List<LocalPluginEntity>,
        cloudList: List<CloudPluginConfig>
    ): List<PluginItem> {
        val byId = linkedMapOf<String, PluginItem>()
        for (entity in localList) {
            byId[entity.id] = entity.toPluginItem()
        }
        for (cloud in cloudList) {
            if (cloud.id.isBlank()) continue
            byId[cloud.id] = PluginItem(
                id = cloud.id,
                pluginKey = cloud.pluginKey,
                name = cloud.name,
                category = PluginCategory.fromRaw(cloud.category),
                enabled = cloud.enabled,
                customRecipe = cloud.customRecipe,
                description = cloud.description,
                recipeJson = cloud.recipeJson,
                settings = cloud.settings.orEmpty()
            )
        }
        return byId.values.sortedWith(compareBy<PluginItem> { it.customRecipe }.thenBy { it.name })
    }

    private fun mergeOpds(
        localList: List<LocalOpdsEntity>,
        cloudList: List<CloudOpdsConnection>
    ): List<OpdsConnectionItem> {
        val byId = linkedMapOf<String, OpdsConnectionItem>()
        for (e in localList) {
            byId[e.id] = OpdsConnectionItem(
                id = e.id,
                name = e.name,
                serverUrl = e.serverUrl,
                requiresAuth = e.requiresAuth || credentialStore.hasCredentials(e.id),
                bookCountHint = e.bookCountHint,
                lastSyncedMillis = e.lastSyncedMillis
            )
        }
        for (c in cloudList) {
            if (c.id.isBlank()) continue
            byId[c.id] = OpdsConnectionItem(
                id = c.id,
                name = c.name,
                serverUrl = c.serverUrl,
                requiresAuth = c.requiresAuth || credentialStore.hasCredentials(c.id),
                bookCountHint = c.bookCountHint,
                lastSyncedMillis = c.lastSyncedAt?.toDate()?.time
            )
        }
        return byId.values.sortedBy { it.name }
    }

    suspend fun importLocalEpub(uri: Uri, targetBookId: String? = null): Result<BookItem> {
        return try {
            val bookId = targetBookId ?: "book_${UUID.randomUUID().toString().replace("-", "").take(16)}"
            val epubFile = epubEngine.copyUriToBookFile(uri, bookId)
            val workspace = epubEngine.getWorkspaceDir(bookId)
            epubEngine.unpackEpubToWorkspace(epubFile, workspace)
            val parsed = epubEngine.inspectWorkspace(workspace)
            val coverPath = parsed.coverRelativePath?.let { rel ->
                val f = runCatching { EpubEngine.safeResolve(workspace, rel) }.getOrNull()
                if (f != null && f.exists()) epubEngine.extractDownsampledCover(f, bookId) else null
            }
            val hash = epubEngine.computeFileSha256(epubFile)
            val existing = bookDao.getBookById(bookId)

            val item = BookItem(
                id = bookId,
                title = existing?.title?.takeIf { targetBookId != null && it.isNotBlank() } ?: parsed.title,
                authors = existing?.authorsCsv?.split("|")?.filter { it.isNotBlank() }
                    ?.takeIf { targetBookId != null && it.isNotEmpty() } ?: parsed.authors,
                series = existing?.series?.ifBlank { parsed.series } ?: parsed.series,
                seriesIndex = existing?.seriesIndex ?: parsed.seriesIndex,
                isbn = existing?.isbn?.ifBlank { parsed.isbn } ?: parsed.isbn,
                publisher = existing?.publisher?.ifBlank { parsed.publisher } ?: parsed.publisher,
                language = parsed.language,
                description = existing?.description?.ifBlank { parsed.description } ?: parsed.description,
                tags = if (existing != null && targetBookId != null) {
                    (existing.tagsCsv.split("|").filter { it.isNotBlank() } + parsed.tags).distinct().take(30)
                } else parsed.tags,
                shelf = existing?.shelf ?: "All Books",
                rating = existing?.rating ?: 0,
                format = "EPUB",
                coverUrl = existing?.coverUrl,
                localCoverPath = coverPath,
                localEpubPath = epubFile.absolutePath,
                localFileHash = hash,
                wordCount = parsed.wordCount,
                chapterCount = parsed.chapterCount,
                readingProgress = existing?.readingProgress ?: 0.0,
                lastEditedSummary = if (targetBookId != null) "Linked local EPUB archive" else "Imported from device",
                opdsSourceUrl = existing?.opdsSourceUrl,
                hasRollbackSnapshot = epubEngine.hasRollbackSnapshot(bookId),
                syncedToCloud = _signedInUid.value != null,
                updatedAtMillis = System.currentTimeMillis()
            )
            saveBook(item)
            Result.success(item)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun createNewStarterBook(
        title: String,
        author: String,
        series: String = "",
        tags: List<String> = listOf("editorial", "starter")
    ): Result<BookItem> {
        return try {
            val bookId = "book_${UUID.randomUUID().toString().replace("-", "").take(16)}"
            val epubFile = epubEngine.createStarterEpub(
                bookId = bookId,
                title = title.ifBlank { "Untitled Manuscript" },
                author = author.ifBlank { "Studio Author" },
                series = series,
                tags = tags
            )
            val workspace = epubEngine.getWorkspaceDir(bookId)
            val parsed = epubEngine.inspectWorkspace(workspace)
            val hash = epubEngine.computeFileSha256(epubFile)
            val coverFile = epubEngine.getCoverFile(bookId)

            val item = BookItem(
                id = bookId,
                title = parsed.title,
                authors = parsed.authors,
                series = series,
                publisher = parsed.publisher,
                language = parsed.language,
                description = parsed.description,
                tags = parsed.tags,
                shelf = "Studio Drafts",
                rating = 0,
                format = "EPUB",
                localCoverPath = coverFile.takeIf { it.exists() }?.absolutePath,
                localEpubPath = epubFile.absolutePath,
                localFileHash = hash,
                wordCount = parsed.wordCount,
                chapterCount = parsed.chapterCount,
                lastEditedSummary = "Created starter EPUB 3",
                syncedToCloud = _signedInUid.value != null,
                updatedAtMillis = System.currentTimeMillis()
            )
            saveBook(item)
            Result.success(item)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun cloneWorkspaceAsNewBook(
        sourceBookId: String,
        newTitle: String
    ): Result<BookItem> {
        return try {
            val sourceWorkspace = epubEngine.getWorkspaceDir(sourceBookId)
            if (!sourceWorkspace.exists()) {
                return Result.failure(IllegalStateException("Workspace not found for cloning."))
            }
            val newId = "book_${UUID.randomUUID().toString().replace("-", "").take(16)}"
            val destWorkspace = epubEngine.getWorkspaceDir(newId)
            sourceWorkspace.copyRecursively(destWorkspace, overwrite = true)
            val opfRel = epubEngine.resolveOpfRelativePath(destWorkspace)
            val parsed = epubEngine.inspectWorkspace(destWorkspace)
            val cleanTitle = newTitle.trim().ifBlank { "${parsed.title} (Copy)" }
            editorService.updateOpfMetadataFields(
                workspaceDir = destWorkspace,
                opfRelativePath = opfRel,
                title = cleanTitle,
                authors = parsed.authors,
                publisher = parsed.publisher,
                language = parsed.language,
                description = parsed.description,
                isbn = parsed.isbn,
                tags = parsed.tags
            )
            val newEpub = epubEngine.repackWorkspaceToEpub(destWorkspace, epubEngine.getBookFile(newId))
            val coverPath = parsed.coverRelativePath?.let { rel ->
                val f = runCatching { EpubEngine.safeResolve(destWorkspace, rel) }.getOrNull()
                if (f != null && f.exists()) epubEngine.extractDownsampledCover(f, newId) else null
            }
            val hash = epubEngine.computeFileSha256(newEpub)
            val sourceMeta = bookDao.getBookById(sourceBookId)
            val newBook = BookItem(
                id = newId,
                title = cleanTitle,
                authors = parsed.authors,
                series = sourceMeta?.series.orEmpty(),
                seriesIndex = sourceMeta?.seriesIndex,
                isbn = parsed.isbn,
                publisher = parsed.publisher,
                language = parsed.language,
                description = parsed.description,
                tags = parsed.tags,
                shelf = sourceMeta?.shelf ?: "All Books",
                rating = sourceMeta?.rating ?: 0,
                format = "EPUB",
                localCoverPath = coverPath,
                localEpubPath = newEpub.absolutePath,
                localFileHash = hash,
                wordCount = parsed.wordCount,
                chapterCount = parsed.chapterCount,
                lastEditedSummary = "Cloned via Save As",
                syncedToCloud = _signedInUid.value != null,
                updatedAtMillis = System.currentTimeMillis()
            )
            saveBook(newBook)
            Result.success(newBook)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun saveBook(book: BookItem) {
        bookDao.upsertBook(book.toLocalEntity())
        if (_signedInUid.value != null) {
            cloudSync.upsertBook(book)
        }
    }

    suspend fun updateBookMetadataAndOpf(book: BookItem): Result<BookItem> {
        return try {
            var updated = book.copy(updatedAtMillis = System.currentTimeMillis())
            val epubFile = epubEngine.getBookFile(book.id)
            if (epubFile.exists()) {
                val workspace = epubEngine.getWorkspaceDir(book.id)
                epubEngine.unpackEpubToWorkspace(epubFile, workspace)
                val opfRel = epubEngine.resolveOpfRelativePath(workspace)
                editorService.updateOpfMetadataFields(
                    workspaceDir = workspace,
                    opfRelativePath = opfRel,
                    title = updated.title,
                    authors = updated.authors,
                    publisher = updated.publisher,
                    language = updated.language,
                    description = updated.description,
                    isbn = updated.isbn,
                    tags = updated.tags
                )
                epubEngine.repackWorkspaceToEpub(workspace, epubFile)
                updated = updated.copy(
                    localFileHash = epubEngine.computeFileSha256(epubFile),
                    lastEditedSummary = "Updated OPF metadata"
                )
            }
            saveBook(updated)
            Result.success(updated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun replaceBookCoverFromPhotoPicker(book: BookItem, imageUri: Uri): Result<BookItem> {
        return try {
            val coverPath = epubEngine.saveDownsampledCoverFromUri(imageUri, book.id)
                ?: return Result.failure(IllegalStateException("Could not decode selected cover image."))
            val updated = book.copy(
                localCoverPath = coverPath,
                lastEditedSummary = "Updated custom cover",
                updatedAtMillis = System.currentTimeMillis()
            )
            saveBook(updated)
            Result.success(updated)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteBook(bookId: String) {
        epubEngine.deleteBookAssets(bookId)
        bookDao.deleteBookById(bookId)
        if (_signedInUid.value != null) {
            cloudSync.deleteBook(bookId)
        }
    }

    suspend fun rollbackBookSnapshot(book: BookItem): Result<BookItem> {
        val ok = epubEngine.restoreRollbackSnapshot(book.id)
        if (!ok) return Result.failure(IllegalStateException("No rollback snapshot available."))
        val epubFile = epubEngine.getBookFile(book.id)
        val workspace = epubEngine.getWorkspaceDir(book.id)
        epubEngine.unpackEpubToWorkspace(epubFile, workspace)
        val parsed = epubEngine.inspectWorkspace(workspace)
        val restored = book.copy(
            title = parsed.title,
            chapterCount = parsed.chapterCount,
            wordCount = parsed.wordCount,
            localFileHash = epubEngine.computeFileSha256(epubFile),
            hasRollbackSnapshot = false,
            lastEditedSummary = "Rolled back to pre-plugin snapshot",
            updatedAtMillis = System.currentTimeMillis()
        )
        saveBook(restored)
        return Result.success(restored)
    }

    suspend fun searchOnlineMetadata(book: BookItem): Result<List<MetadataCandidate>> {
        return metadataService.searchOnlineMetadata(
            title = book.title,
            author = book.authors.firstOrNull().orEmpty(),
            isbn = book.isbn
        )
    }

    suspend fun savePlugin(plugin: PluginItem) {
        pluginDao.upsertPlugin(plugin.toLocalEntity())
        if (_signedInUid.value != null) {
            cloudSync.upsertPlugin(plugin)
        }
    }

    suspend fun deleteCustomPlugin(pluginId: String) {
        pluginDao.deletePluginById(pluginId)
        if (_signedInUid.value != null) {
            cloudSync.deletePlugin(pluginId)
        }
    }

    suspend fun runPluginOnBook(plugin: PluginItem, book: BookItem): PluginExecutionOutcome {
        val outcome = pluginEngine.runPluginOnBook(plugin, book)
        if (outcome.success && outcome.updatedBook != null) {
            saveBook(outcome.updatedBook)
        }
        return outcome
    }

    suspend fun saveOpdsConnection(
        connection: OpdsConnectionItem,
        username: String? = null,
        password: String? = null
    ) = withContext(Dispatchers.IO) {
        if (!username.isNullOrBlank() || !password.isNullOrBlank()) {
            credentialStore.saveCredentials(connection.id, username.orEmpty(), password.orEmpty())
        } else if (!connection.requiresAuth) {
            credentialStore.clearCredentials(connection.id)
        }
        val persisted = connection.copy(
            requiresAuth = connection.requiresAuth || credentialStore.hasCredentials(connection.id)
        )
        opdsDao.upsertConnection(
            LocalOpdsEntity(
                id = persisted.id,
                name = persisted.name,
                serverUrl = persisted.serverUrl,
                requiresAuth = persisted.requiresAuth,
                bookCountHint = persisted.bookCountHint,
                lastSyncedMillis = persisted.lastSyncedMillis,
                updatedAtMillis = System.currentTimeMillis()
            )
        )
        if (_signedInUid.value != null) {
            cloudSync.upsertOpdsConnection(persisted)
        }
    }

    suspend fun deleteOpdsConnection(connectionId: String) = withContext(Dispatchers.IO) {
        credentialStore.clearCredentials(connectionId)
        opdsDao.deleteById(connectionId)
        if (_signedInUid.value != null) {
            cloudSync.deleteOpdsConnection(connectionId)
        }
    }

    suspend fun browseOpdsFeed(connection: OpdsConnectionItem): Result<List<OpdsFeedEntry>> {
        val res = metadataService.fetchOpdsFeed(connection.id, connection.serverUrl)
        if (res.isSuccess) {
            val count = res.getOrNull()?.size ?: 0
            saveOpdsConnection(
                connection.copy(
                    bookCountHint = count,
                    lastSyncedMillis = System.currentTimeMillis()
                )
            )
        }
        return res
    }

    suspend fun downloadBookFromOpds(
        connectionId: String?,
        entry: OpdsFeedEntry,
        targetBookId: String? = null
    ): Result<BookItem> {
        val url = entry.epubDownloadUrl
            ?: return Result.failure(IllegalStateException("This OPDS entry does not provide an EPUB download link."))
        val bookId = targetBookId ?: "book_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val targetFile = epubEngine.getBookFile(bookId)
        val download = metadataService.downloadOpdsEpub(connectionId, url, targetFile)
        if (download.isFailure) {
            return Result.failure(download.exceptionOrNull() ?: IllegalStateException("Download failed"))
        }
        val workspace = epubEngine.getWorkspaceDir(bookId)
        epubEngine.unpackEpubToWorkspace(targetFile, workspace)
        val parsed = epubEngine.inspectWorkspace(workspace)
        val coverPath = parsed.coverRelativePath?.let { rel ->
            val f = runCatching { EpubEngine.safeResolve(workspace, rel) }.getOrNull()
            if (f != null && f.exists()) epubEngine.extractDownsampledCover(f, bookId) else null
        }
        val hash = epubEngine.computeFileSha256(targetFile)
        val item = BookItem(
            id = bookId,
            title = parsed.title.ifBlank { entry.title },
            authors = parsed.authors.ifEmpty { listOf(entry.author) },
            publisher = parsed.publisher,
            language = parsed.language.ifBlank { entry.language ?: "en" },
            description = parsed.description.ifBlank { entry.summary },
            tags = (parsed.tags + entry.categories).distinct().take(30),
            shelf = "OPDS Downloads",
            format = "EPUB",
            coverUrl = entry.coverUrl,
            localCoverPath = coverPath,
            localEpubPath = targetFile.absolutePath,
            localFileHash = hash,
            wordCount = parsed.wordCount,
            chapterCount = parsed.chapterCount,
            lastEditedSummary = "Downloaded via OPDS",
            opdsSourceUrl = url,
            syncedToCloud = _signedInUid.value != null,
            updatedAtMillis = System.currentTimeMillis()
        )
        saveBook(item)
        return Result.success(item)
    }

    suspend fun syncAllLocalToCloud(): Result<Int> {
        if (_signedInUid.value == null) {
            return Result.failure(IllegalStateException("Sign in with Google first to sync with cloud."))
        }
        var syncedCount = 0
        for (entity in bookDao.getAllBooksOnce()) {
            val item = entity.toBookItem(entity.localEpubPath, entity.localCoverPath, epubEngine.hasRollbackSnapshot(entity.id))
            val res = cloudSync.upsertBook(item)
            if (res.isSuccess) {
                bookDao.upsertBook(entity.copy(syncedToCloud = true))
                syncedCount++
            }
        }
        for (plugin in pluginDao.getAllPluginsOnce()) {
            cloudSync.upsertPlugin(plugin.toPluginItem())
        }
        return Result.success(syncedCount)
    }

    private fun LocalBookEntity.toBookItem(
        localEpubPath: String?,
        localCoverPath: String?,
        hasRollback: Boolean
    ): BookItem = BookItem(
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
        hasRollbackSnapshot = hasRollback,
        syncedToCloud = syncedToCloud,
        updatedAtMillis = updatedAtMillis
    )

    private fun BookItem.toLocalEntity(): LocalBookEntity = LocalBookEntity(
        id = id,
        title = title,
        authorsCsv = authors.joinToString("|"),
        series = series,
        seriesIndex = seriesIndex,
        isbn = isbn,
        publisher = publisher,
        language = language,
        description = description,
        tagsCsv = tags.joinToString("|"),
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
        syncedToCloud = syncedToCloud,
        updatedAtMillis = updatedAtMillis
    )

    private fun LocalPluginEntity.toPluginItem(): PluginItem {
        val parsedSettings = runCatching {
            val obj = JSONObject(settingsJson)
            buildMap {
                obj.keys().forEach { k -> put(k, obj.optString(k)) }
            }
        }.getOrDefault(emptyMap())
        return PluginItem(
            id = id,
            pluginKey = pluginKey,
            name = name,
            category = PluginCategory.fromRaw(category),
            enabled = enabled,
            customRecipe = customRecipe,
            description = description,
            recipeJson = recipeJson,
            settings = parsedSettings
        )
    }

    private fun PluginItem.toLocalEntity(): LocalPluginEntity {
        val json = JSONObject().apply {
            settings.forEach { (k, v) -> put(k, v) }
        }.toString()
        return LocalPluginEntity(
            id = id,
            pluginKey = pluginKey,
            name = name,
            category = category.name,
            enabled = enabled,
            customRecipe = customRecipe,
            description = description,
            recipeJson = recipeJson,
            settingsJson = json,
            updatedAtMillis = System.currentTimeMillis()
        )
    }
}
