package com.example.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.data.FolioRepository
import com.example.data.model.BookItem
import com.example.data.model.OpdsConnectionItem
import com.example.data.model.OpdsFeedEntry
import com.example.data.model.PluginCategory
import com.example.data.model.PluginItem
import com.example.engine.plugin.BatchPluginWorker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

data class PluginSyncUiState(
    val plugins: List<PluginItem> = emptyList(),
    val books: List<BookItem> = emptyList(),
    val opdsConnections: List<OpdsConnectionItem> = emptyList(),
    val activeOpdsConnection: OpdsConnectionItem? = null,
    val opdsEntries: List<OpdsFeedEntry> = emptyList(),
    val isBrowsingOpds: Boolean = false,
    val isRunningPlugin: Boolean = false,
    val batchProgressLabel: String? = null,
    val isSyncingCloud: Boolean = false,
    val statusMessage: String? = null
)

class PluginSyncViewModel(
    private val appContext: Context,
    private val repository: FolioRepository
) : ViewModel() {

    private data class Transient(
        val activeOpdsConnection: OpdsConnectionItem? = null,
        val opdsEntries: List<OpdsFeedEntry> = emptyList(),
        val isBrowsingOpds: Boolean = false,
        val isRunningPlugin: Boolean = false,
        val batchProgressLabel: String? = null,
        val isSyncingCloud: Boolean = false,
        val statusMessage: String? = null
    )

    private val _transient = MutableStateFlow(Transient())

    val uiState: StateFlow<PluginSyncUiState> = combine(
        repository.pluginsFlow,
        repository.booksFlow,
        repository.opdsConnectionsFlow,
        _transient
    ) { plugins, books, opds, t ->
        PluginSyncUiState(
            plugins = plugins,
            books = books,
            opdsConnections = opds,
            activeOpdsConnection = t.activeOpdsConnection,
            opdsEntries = t.opdsEntries,
            isBrowsingOpds = t.isBrowsingOpds,
            isRunningPlugin = t.isRunningPlugin,
            batchProgressLabel = t.batchProgressLabel,
            isSyncingCloud = t.isSyncingCloud,
            statusMessage = t.statusMessage
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = PluginSyncUiState()
    )

    fun togglePlugin(plugin: PluginItem, enabled: Boolean) {
        viewModelScope.launch {
            repository.savePlugin(plugin.copy(enabled = enabled))
        }
    }

    fun saveCustomJsonPlugin(
        name: String,
        category: PluginCategory,
        description: String,
        recipeJson: String
    ) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) {
            _transient.update { it.copy(statusMessage = "Plugin name is required.") }
            return
        }
        // Validate JSON syntax before saving
        val validJson = runCatching { JSONObject(recipeJson) }.isSuccess
        if (!validJson) {
            _transient.update { it.copy(statusMessage = "Recipe must be valid JSON.") }
            return
        }
        val id = "custom_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val item = PluginItem(
            id = id,
            pluginKey = id,
            name = cleanName,
            category = category,
            enabled = true,
            customRecipe = true,
            description = description.trim().ifBlank { "Custom declarative JSON automation recipe." },
            recipeJson = recipeJson.trim()
        )
        viewModelScope.launch {
            repository.savePlugin(item)
            _transient.update { it.copy(statusMessage = "Saved custom plugin '${item.name}'.") }
        }
    }

    fun deleteCustomPlugin(pluginId: String) {
        viewModelScope.launch {
            repository.deleteCustomPlugin(pluginId)
            _transient.update { it.copy(statusMessage = "Deleted custom plugin.") }
        }
    }

    fun runPluginOnSingleBook(plugin: PluginItem, book: BookItem) {
        viewModelScope.launch {
            _transient.update { it.copy(isRunningPlugin = true) }
            val outcome = repository.runPluginOnBook(plugin, book)
            _transient.update {
                it.copy(
                    isRunningPlugin = false,
                    statusMessage = outcome.summary
                )
            }
        }
    }

    /**
     * Schedules batch plugin execution across all library books via WorkManager.
     */
    fun runPluginBatchViaWorkManager(plugin: PluginItem) {
        if (!plugin.enabled) {
            _transient.update { it.copy(statusMessage = "Enable '${plugin.name}' before running batch.") }
            return
        }
        val request = OneTimeWorkRequestBuilder<BatchPluginWorker>()
            .setInputData(workDataOf(BatchPluginWorker.KEY_PLUGIN_ID to plugin.id))
            .build()

        val wm = WorkManager.getInstance(appContext)
        wm.enqueue(request)

        _transient.update {
            it.copy(
                isRunningPlugin = true,
                batchProgressLabel = "Queued batch '${plugin.name}' on WorkManager…"
            )
        }

        viewModelScope.launch {
            wm.getWorkInfoByIdFlow(request.id).collect { info ->
                if (info == null) return@collect
                when (info.state) {
                    WorkInfo.State.RUNNING -> {
                        val done = info.progress.getInt(BatchPluginWorker.KEY_PROGRESS_DONE, 0)
                        val total = info.progress.getInt(BatchPluginWorker.KEY_PROGRESS_TOTAL, 0)
                        _transient.update {
                            it.copy(
                                isRunningPlugin = true,
                                batchProgressLabel = if (total > 0) "Running '${plugin.name}' ($done / $total books)…"
                                else "Running '${plugin.name}'…"
                            )
                        }
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        val msg = info.outputData.getString(BatchPluginWorker.KEY_RESULT_MESSAGE)
                            ?: "Batch '${plugin.name}' completed."
                        _transient.update {
                            it.copy(isRunningPlugin = false, batchProgressLabel = null, statusMessage = msg)
                        }
                    }
                    WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> {
                        val msg = info.outputData.getString(BatchPluginWorker.KEY_RESULT_MESSAGE)
                            ?: "Batch '${plugin.name}' failed."
                        _transient.update {
                            it.copy(isRunningPlugin = false, batchProgressLabel = null, statusMessage = msg)
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    fun addOrUpdateOpdsConnection(
        id: String?,
        name: String,
        serverUrl: String,
        username: String,
        password: String
    ) {
        val cleanUrl = serverUrl.trim()
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            _transient.update { it.copy(statusMessage = "OPDS URL must start with http:// or https://") }
            return
        }
        val connId = id ?: "opds_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val requiresAuth = username.isNotBlank() || password.isNotBlank()
        val item = OpdsConnectionItem(
            id = connId,
            name = name.trim().ifBlank { "Calibre Server" },
            serverUrl = cleanUrl,
            requiresAuth = requiresAuth
        )
        viewModelScope.launch {
            repository.saveOpdsConnection(
                connection = item,
                username = username.takeIf { it.isNotBlank() },
                password = password.takeIf { it.isNotBlank() }
            )
            _transient.update {
                it.copy(
                    statusMessage = if (requiresAuth) {
                        "Saved '${item.name}' (credentials stored locally in EncryptedSharedPreferences)."
                    } else {
                        "Saved OPDS feed '${item.name}'."
                    }
                )
            }
        }
    }

    fun deleteOpdsConnection(connectionId: String) {
        viewModelScope.launch {
            repository.deleteOpdsConnection(connectionId)
            _transient.update {
                it.copy(
                    activeOpdsConnection = if (it.activeOpdsConnection?.id == connectionId) null else it.activeOpdsConnection,
                    opdsEntries = if (it.activeOpdsConnection?.id == connectionId) emptyList() else it.opdsEntries,
                    statusMessage = "Removed OPDS connection and cleared local credentials."
                )
            }
        }
    }

    fun browseOpdsConnection(connection: OpdsConnectionItem) {
        viewModelScope.launch {
            _transient.update {
                it.copy(
                    activeOpdsConnection = connection,
                    isBrowsingOpds = true,
                    opdsEntries = emptyList()
                )
            }
            val res = repository.browseOpdsFeed(connection)
            _transient.update {
                it.copy(
                    isBrowsingOpds = false,
                    opdsEntries = res.getOrDefault(emptyList()),
                    statusMessage = res.fold(
                        onSuccess = { list -> "Loaded ${list.size} OPDS entries from '${connection.name}'." },
                        onFailure = { e -> e.localizedMessage ?: "Failed to load OPDS feed." }
                    )
                )
            }
        }
    }

    fun downloadOpdsEntry(connectionId: String, entry: OpdsFeedEntry) {
        viewModelScope.launch {
            _transient.update { it.copy(isBrowsingOpds = true) }
            val res = repository.downloadBookFromOpds(connectionId, entry)
            _transient.update {
                it.copy(
                    isBrowsingOpds = false,
                    statusMessage = res.fold(
                        onSuccess = { b -> "Downloaded '${b.title}' into your local library." },
                        onFailure = { e -> "Download failed: ${e.localizedMessage}" }
                    )
                )
            }
        }
    }

    fun syncNowToCloud() {
        viewModelScope.launch {
            _transient.update { it.copy(isSyncingCloud = true) }
            val res = repository.syncAllLocalToCloud()
            _transient.update {
                it.copy(
                    isSyncingCloud = false,
                    statusMessage = res.fold(
                        onSuccess = { count -> "Synced $count library record(s) & plugins to Firestore." },
                        onFailure = { e -> e.localizedMessage ?: "Cloud sync unavailable." }
                    )
                )
            }
        }
    }

    fun clearStatusMessage() {
        _transient.update { it.copy(statusMessage = null) }
    }
}
