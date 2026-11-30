package com.example.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.FolioRepository
import com.example.data.model.BookItem
import com.example.engine.epub.BookDiagnostic
import com.example.engine.epub.EpubArchiveFile
import com.example.engine.epub.EpubEngine
import com.example.engine.epub.EpubFileGroup
import com.example.engine.epub.FindMode
import com.example.engine.epub.FindScope
import com.example.engine.epub.SearchMatchSnippet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

enum class EditorPaneTab(val label: String) {
    CODE("Code"),
    PREVIEW("Preview"),
    CHECK("Check Book")
}

data class EditorStudioUiState(
    val bookId: String = "",
    val bookTitle: String = "",
    val workspacePath: String = "",
    val opfRelativePath: String = "OEBPS/content.opf",
    val files: List<EpubArchiveFile> = emptyList(),
    val activeFile: EpubArchiveFile? = null,
    val activeContent: String = "",
    val cursorOffset: Int = 0,
    val jumpToLineRequest: Int? = null,
    val dirtyFiles: Set<String> = emptySet(),
    val undoStack: List<String> = emptyList(),
    val multiFileReplaceUndo: Map<String, String> = emptyMap(),
    val activePane: EditorPaneTab = EditorPaneTab.CODE,
    val darkEditorTheme: Boolean = true,
    val isFindBarOpen: Boolean = false,
    val findQuery: String = "",
    val replaceQuery: String = "",
    val findMode: FindMode = FindMode.NORMAL,
    val findScope: FindScope = FindScope.CURRENT_FILE,
    val caseSensitive: Boolean = false,
    val findMatches: List<SearchMatchSnippet> = emptyList(),
    val diagnostics: List<BookDiagnostic> = emptyList(),
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val isCheckingBook: Boolean = false,
    val previewRevision: Int = 0,
    val statusMessage: String? = null,
    val showUnsavedExitDialog: Boolean = false,
    val showSaveAsDialog: Boolean = false,
    val showReplaceInlineTocDialog: Boolean = false,
    val pendingDeleteFile: EpubArchiveFile? = null
) {
    val hasUnsavedChanges: Boolean
        get() = dirtyFiles.isNotEmpty()
}

/**
 * ViewModel for the Standalone EPUB Editor Studio ("Mini-App in the App").
 * Manages workspace unpacking, windowed editing buffers, external asset injection,
 * Cover/ToC assignment, bulk CSS linking, inline ToC insertion, multi-scope Find & Replace
 * with single-step Undo, Check Book diagnostics, and Save / Save As flows.
 */
class EditorStudioViewModel(
    private val repository: FolioRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(EditorStudioUiState())
    val uiState: StateFlow<EditorStudioUiState> = _uiState.asStateFlow()

    private val fileBuffers = mutableMapOf<String, String>()
    private var loadedBookItem: BookItem? = null
    private val checkAndFixMutex = Mutex()
    private var checkBookJob: Job? = null

    fun openBook(bookId: String) {
        if (_uiState.value.bookId == bookId && !_uiState.value.isLoading && _uiState.value.workspacePath.isNotEmpty()) {
            return
        }
        viewModelScope.launch {
            _uiState.update { EditorStudioUiState(bookId = bookId, isLoading = true) }
            fileBuffers.clear()

            val book = repository.booksFlow.first().firstOrNull { it.id == bookId }
            loadedBookItem = book
            val epubFile = repository.epubEngine.getBookFile(bookId)
            if (!epubFile.exists()) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusMessage = "No local EPUB binary found. Link or download the EPUB first."
                    )
                }
                return@launch
            }

            try {
                val workspace = repository.epubEngine.getWorkspaceDir(bookId)
                repository.epubEngine.unpackEpubToWorkspace(epubFile, workspace)
                val opfRel = repository.epubEngine.resolveOpfRelativePath(workspace)
                val archiveFiles = repository.editorService.listArchiveFiles(workspace, opfRel)

                val initialFile = archiveFiles.firstOrNull { it.group == EpubFileGroup.TEXT }
                    ?: archiveFiles.firstOrNull { it.isEditableText }
                    ?: archiveFiles.firstOrNull()

                val initialContent = initialFile?.let { loadTextForFile(workspace, it) } ?: ""

                _uiState.update {
                    it.copy(
                        bookId = bookId,
                        bookTitle = book?.title ?: "EPUB Studio",
                        workspacePath = workspace.absolutePath,
                        opfRelativePath = opfRel,
                        files = archiveFiles,
                        activeFile = initialFile,
                        activeContent = initialContent,
                        cursorOffset = 0,
                        isLoading = false,
                        previewRevision = 1
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusMessage = "Failed to unpack EPUB: ${e.localizedMessage}"
                    )
                }
            }
        }
    }

    private suspend fun loadTextForFile(workspace: File, fileInfo: EpubArchiveFile): String =
        withContext(Dispatchers.IO) {
            if (!fileInfo.isEditableText) return@withContext ""
            fileBuffers[fileInfo.relativePath]?.let { return@withContext it }
            val file = EpubEngine.safeResolve(workspace, fileInfo.relativePath)
            val text = if (file.exists()) file.readText(Charsets.UTF_8) else ""
            fileBuffers[fileInfo.relativePath] = text
            text
        }

    fun selectFile(fileInfo: EpubArchiveFile, jumpToLine: Int? = null) {
        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return

        // Persist current buffer in memory before switching
        state.activeFile?.let { current ->
            if (current.isEditableText) {
                fileBuffers[current.relativePath] = state.activeContent
            }
        }

        viewModelScope.launch {
            val content = loadTextForFile(workspace, fileInfo)
            val offset = if (jumpToLine != null && jumpToLine > 1) {
                lineNumberToOffset(content, jumpToLine)
            } else 0
            _uiState.update {
                it.copy(
                    activeFile = fileInfo,
                    activeContent = content,
                    cursorOffset = offset,
                    jumpToLineRequest = jumpToLine,
                    undoStack = emptyList(),
                    activePane = if (fileInfo.isEditableText) EditorPaneTab.CODE else it.activePane,
                    previewRevision = it.previewRevision + 1
                )
            }
        }
    }

    fun consumeJumpRequest() {
        _uiState.update { it.copy(jumpToLineRequest = null) }
    }

    fun onCodeEdited(newText: String, newCursorOffset: Int) {
        val state = _uiState.value
        val active = state.activeFile ?: return
        if (!active.isEditableText) return

        val prev = state.activeContent
        val nextUndo = if (prev != newText) {
            (state.undoStack + prev).takeLast(25)
        } else state.undoStack

        fileBuffers[active.relativePath] = newText
        _uiState.update {
            it.copy(
                activeContent = newText,
                cursorOffset = newCursorOffset.coerceIn(0, newText.length),
                dirtyFiles = if (prev != newText) it.dirtyFiles + active.relativePath else it.dirtyFiles,
                undoStack = nextUndo
            )
        }
    }

    fun updateCursorOffset(offset: Int) {
        _uiState.update {
            it.copy(cursorOffset = offset.coerceIn(0, it.activeContent.length))
        }
    }

    fun insertSnippetAtCursor(snippet: String) {
        val state = _uiState.value
        val active = state.activeFile ?: return
        if (!active.isEditableText) return
        val content = state.activeContent
        val pos = state.cursorOffset.coerceIn(0, content.length)
        val updated = buildString {
            append(content.substring(0, pos))
            append(snippet)
            append(content.substring(pos))
        }
        onCodeEdited(updated, pos + snippet.length)
    }

    fun undoLastEdit() {
        val state = _uiState.value
        if (state.multiFileReplaceUndo.isNotEmpty()) {
            val workspace = File(state.workspacePath)
            viewModelScope.launch(Dispatchers.IO) {
                for ((rel, originalText) in state.multiFileReplaceUndo) {
                    val f = EpubEngine.safeResolve(workspace, rel)
                    f.writeText(originalText, Charsets.UTF_8)
                    fileBuffers[rel] = originalText
                }
                val activeRel = state.activeFile?.relativePath
                val restoredActive = activeRel?.let { fileBuffers[it] } ?: state.activeContent
                _uiState.update {
                    it.copy(
                        activeContent = restoredActive,
                        multiFileReplaceUndo = emptyMap(),
                        previewRevision = it.previewRevision + 1,
                        statusMessage = "Undid last Find & Replace operation."
                    )
                }
            }
            return
        }

        val prev = state.undoStack.lastOrNull() ?: return
        val active = state.activeFile ?: return
        fileBuffers[active.relativePath] = prev
        _uiState.update {
            it.copy(
                activeContent = prev,
                undoStack = it.undoStack.dropLast(1),
                previewRevision = it.previewRevision + 1
            )
        }
    }

    fun setActivePane(tab: EditorPaneTab) {
        flushActiveBufferToWorkspace()
        _uiState.update { it.copy(activePane = tab, previewRevision = it.previewRevision + 1) }
        if (tab == EditorPaneTab.CHECK) {
            runCheckBook()
        }
    }

    fun toggleEditorTheme() {
        _uiState.update { it.copy(darkEditorTheme = !it.darkEditorTheme) }
    }

    fun toggleFindBar(open: Boolean? = null) {
        _uiState.update { it.copy(isFindBarOpen = open ?: !it.isFindBarOpen) }
    }

    fun updateFindParams(
        findQuery: String = _uiState.value.findQuery,
        replaceQuery: String = _uiState.value.replaceQuery,
        mode: FindMode = _uiState.value.findMode,
        scope: FindScope = _uiState.value.findScope,
        caseSensitive: Boolean = _uiState.value.caseSensitive
    ) {
        _uiState.update {
            it.copy(
                findQuery = findQuery,
                replaceQuery = replaceQuery,
                findMode = mode,
                findScope = scope,
                caseSensitive = caseSensitive
            )
        }
        runFind()
    }

    fun runFind() {
        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return
        viewModelScope.launch {
            flushAllBuffersToWorkspace()
            val res = repository.editorService.findMatches(
                workspaceDir = workspace,
                opfRelativePath = state.opfRelativePath,
                activeFileRel = state.activeFile?.relativePath,
                activeBufferContent = state.activeContent,
                query = state.findQuery,
                mode = state.findMode,
                scope = state.findScope,
                caseSensitive = state.caseSensitive
            )
            _uiState.update {
                it.copy(
                    findMatches = res.getOrDefault(emptyList()),
                    statusMessage = res.exceptionOrNull()?.let { e -> "Invalid pattern: ${e.localizedMessage}" }
                )
            }
        }
    }

    fun runReplaceAll() {
        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists() || state.findQuery.isEmpty()) return
        viewModelScope.launch {
            flushAllBuffersToWorkspace()
            val res = repository.editorService.replaceAll(
                workspaceDir = workspace,
                opfRelativePath = state.opfRelativePath,
                activeFileRel = state.activeFile?.relativePath,
                activeBufferContent = state.activeContent,
                query = state.findQuery,
                replacement = state.replaceQuery,
                mode = state.findMode,
                scope = state.findScope,
                caseSensitive = state.caseSensitive
            )
            res.fold(
                onSuccess = { outcome ->
                    // Reload modified buffers from disk
                    withContext(Dispatchers.IO) {
                        for (rel in outcome.undoSnapshots.keys) {
                            val f = EpubEngine.safeResolve(workspace, rel)
                            if (f.exists()) fileBuffers[rel] = f.readText(Charsets.UTF_8)
                        }
                    }
                    val activeRel = state.activeFile?.relativePath
                    val refreshedActive = activeRel?.let { fileBuffers[it] } ?: state.activeContent
                    _uiState.update {
                        it.copy(
                            activeContent = refreshedActive,
                            dirtyFiles = it.dirtyFiles + outcome.undoSnapshots.keys,
                            multiFileReplaceUndo = outcome.undoSnapshots,
                            previewRevision = it.previewRevision + 1,
                            statusMessage = "Replaced ${outcome.replacementsMade} match(es) across ${outcome.filesModified} file(s). Tap Undo to revert."
                        )
                    }
                    runFind()
                },
                onFailure = { e ->
                    _uiState.update { it.copy(statusMessage = "Replace error: ${e.localizedMessage}") }
                }
            )
        }
    }

    fun importExternalAssets(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return
        viewModelScope.launch {
            flushAllBuffersToWorkspace()
            val imported = repository.editorService.importExternalAssets(
                workspaceDir = workspace,
                opfRelativePath = state.opfRelativePath,
                uris = uris
            )
            refreshFileListAndOpfBuffer(
                workspace = workspace,
                opfRel = state.opfRelativePath,
                dirtyAdditions = imported.toSet() + state.opfRelativePath,
                message = "Imported ${imported.size} asset(s) & registered in ${state.opfRelativePath}."
            )
        }
    }

    fun setFileAsCover(fileInfo: EpubArchiveFile) {
        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return
        viewModelScope.launch {
            flushAllBuffersToWorkspace()
            val coverPath = repository.editorService.setAsCover(
                workspaceDir = workspace,
                opfRelativePath = state.opfRelativePath,
                imageRelativePath = fileInfo.relativePath,
                bookId = state.bookId
            )
            loadedBookItem?.let { book ->
                if (coverPath != null) {
                    val updated = book.copy(localCoverPath = coverPath, updatedAtMillis = System.currentTimeMillis())
                    loadedBookItem = updated
                    repository.saveBook(updated)
                }
            }
            refreshFileListAndOpfBuffer(
                workspace = workspace,
                opfRel = state.opfRelativePath,
                dirtyAdditions = setOf(state.opfRelativePath),
                message = "Assigned '${fileInfo.displayName}' as EPUB 2 & EPUB 3 cover."
            )
        }
    }

    fun revokeCoverRole() {
        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return
        viewModelScope.launch {
            flushAllBuffersToWorkspace()
            repository.editorService.revokeCover(
                workspaceDir = workspace,
                opfRelativePath = state.opfRelativePath,
                bookId = state.bookId
            )
            loadedBookItem?.let { book ->
                val updated = book.copy(localCoverPath = null, updatedAtMillis = System.currentTimeMillis())
                loadedBookItem = updated
                repository.saveBook(updated)
            }
            refreshFileListAndOpfBuffer(
                workspace = workspace,
                opfRel = state.opfRelativePath,
                dirtyAdditions = setOf(state.opfRelativePath),
                message = "Revoked active cover role from content.opf."
            )
        }
    }

    fun setFileAsToc(fileInfo: EpubArchiveFile) {
        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return
        viewModelScope.launch {
            flushAllBuffersToWorkspace()
            val ok = repository.editorService.setAsTableOfContents(
                workspaceDir = workspace,
                opfRelativePath = state.opfRelativePath,
                targetRelativePath = fileInfo.relativePath
            )
            refreshFileListAndOpfBuffer(
                workspace = workspace,
                opfRel = state.opfRelativePath,
                dirtyAdditions = if (ok) setOf(state.opfRelativePath) else emptySet(),
                message = if (ok) "Bound '${fileInfo.displayName}' as active Table of Contents."
                else "Could not bind Table of Contents."
            )
        }
    }

    fun revokeTocRole(fileInfo: EpubArchiveFile) {
        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return
        viewModelScope.launch {
            flushAllBuffersToWorkspace()
            val ok = repository.editorService.revokeTableOfContents(
                workspaceDir = workspace,
                opfRelativePath = state.opfRelativePath,
                targetRelativePath = fileInfo.relativePath
            )
            refreshFileListAndOpfBuffer(
                workspace = workspace,
                opfRel = state.opfRelativePath,
                dirtyAdditions = if (ok) setOf(state.opfRelativePath) else emptySet(),
                message = if (ok) "Revoked Table of Contents role from '${fileInfo.displayName}'."
                else "Could not revoke Table of Contents role."
            )
        }
    }

    fun requestDeleteFile(fileInfo: EpubArchiveFile) {
        if (fileInfo.relativePath.equals(_uiState.value.opfRelativePath, ignoreCase = true)) {
            _uiState.update { it.copy(statusMessage = "The package metadata (.opf) file cannot be deleted.") }
            return
        }
        _uiState.update { it.copy(pendingDeleteFile = fileInfo) }
    }

    fun dismissDeleteFileDialog() {
        _uiState.update { it.copy(pendingDeleteFile = null) }
    }

    fun confirmDeleteFile() {
        val state = _uiState.value
        val target = state.pendingDeleteFile ?: return
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return
        _uiState.update { it.copy(pendingDeleteFile = null) }

        viewModelScope.launch {
            flushAllBuffersToWorkspace()
            val res = repository.editorService.deleteArchiveFile(
                workspaceDir = workspace,
                opfRelativePath = state.opfRelativePath,
                targetRelativePath = target.relativePath,
                bookId = state.bookId
            )
            res.fold(
                onSuccess = {
                    fileBuffers.remove(target.relativePath)
                    fileBuffers.remove(state.opfRelativePath)
                    val refreshedFiles = repository.editorService.listArchiveFiles(workspace, state.opfRelativePath)
                    val nextActive = if (state.activeFile?.relativePath == target.relativePath) {
                        refreshedFiles.firstOrNull { it.group == EpubFileGroup.TEXT }
                            ?: refreshedFiles.firstOrNull { it.isEditableText }
                            ?: refreshedFiles.firstOrNull()
                    } else {
                        refreshedFiles.firstOrNull { it.relativePath == state.activeFile?.relativePath }
                            ?: state.activeFile
                    }
                    val nextContent = if (nextActive != null && nextActive.isEditableText) {
                        loadTextForFile(workspace, nextActive)
                    } else ""

                    _uiState.update {
                        it.copy(
                            files = refreshedFiles,
                            activeFile = nextActive,
                            activeContent = nextContent,
                            dirtyFiles = (it.dirtyFiles - target.relativePath) + state.opfRelativePath,
                            previewRevision = it.previewRevision + 1,
                            statusMessage = "Deleted '${target.displayName}' from EPUB archive."
                        )
                    }
                },
                onFailure = { e ->
                    _uiState.update {
                        it.copy(statusMessage = e.localizedMessage ?: "Delete failed.")
                    }
                }
            )
        }
    }

    fun applyActiveCssToAllChapters() {
        val state = _uiState.value
        val active = state.activeFile ?: return
        if (active.group != EpubFileGroup.STYLES) return
        val workspace = File(state.workspacePath)
        viewModelScope.launch {
            flushAllBuffersToWorkspace()
            val count = repository.editorService.applyCssToAllChapters(
                workspaceDir = workspace,
                opfRelativePath = state.opfRelativePath,
                cssRelativePath = active.relativePath
            )
            val refreshedFiles = repository.editorService.listArchiveFiles(workspace, state.opfRelativePath)
            refreshedFiles.filter { it.group == EpubFileGroup.TEXT }.forEach {
                fileBuffers.remove(it.relativePath)
            }
            _uiState.update {
                it.copy(
                    dirtyFiles = it.dirtyFiles + active.relativePath,
                    previewRevision = it.previewRevision + 1,
                    statusMessage = if (count > 0) "Linked '${active.displayName}' into $count spine chapter(s) (no duplicates)."
                    else "All spine chapters already link '${active.displayName}'."
                )
            }
        }
    }

    fun insertInlineTocAtCursor(forceReplaceExisting: Boolean = false) {
        val state = _uiState.value
        val active = state.activeFile ?: return
        if (active.group != EpubFileGroup.TEXT && active.group != EpubFileGroup.NAVIGATION) return
        val workspace = File(state.workspacePath)
        _uiState.update { it.copy(showReplaceInlineTocDialog = false) }

        viewModelScope.launch {
            flushAllBuffersToWorkspace()
            val tocHtml = repository.editorService.buildInlineTocHtml(
                workspaceDir = workspace,
                opfRelativePath = state.opfRelativePath,
                currentChapterRel = active.relativePath
            )
            val latestState = _uiState.value
            val result = repository.editorService.insertOrReplaceInlineToc(
                xhtmlContent = latestState.activeContent,
                cursorOffset = latestState.cursorOffset,
                tocHtml = tocHtml,
                replaceExisting = forceReplaceExisting
            )
            if (result.alreadyExists) {
                _uiState.update {
                    it.copy(
                        showReplaceInlineTocDialog = true,
                        statusMessage = "An inline Table of Contents already exists in '${active.displayName}'."
                    )
                }
                return@launch
            }

            onCodeEdited(result.updatedContent, result.newCursorOffset)
            _uiState.update {
                it.copy(
                    previewRevision = it.previewRevision + 1,
                    statusMessage = if (forceReplaceExisting) {
                        "Updated existing <nav class=\"inline-toc\"> in '${active.displayName}'."
                    } else {
                        "Inserted <nav class=\"inline-toc\"> cleanly inside <body> of '${active.displayName}'."
                    }
                )
            }
        }
    }

    fun dismissReplaceInlineTocDialog() {
        _uiState.update { it.copy(showReplaceInlineTocDialog = false) }
    }

    fun runCheckBook() {
        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return
        checkBookJob?.cancel()
        checkBookJob = viewModelScope.launch {
            checkAndFixMutex.withLock {
                _uiState.update { it.copy(isCheckingBook = true) }
                try {
                    flushAllBuffersToWorkspace()
                    val results = repository.editorService.checkBook(workspace, _uiState.value.opfRelativePath)
                    _uiState.update {
                        it.copy(
                            isCheckingBook = false,
                            diagnostics = results,
                            statusMessage = if (results.isEmpty()) "Check Book passed with zero issues."
                            else "Check Book found ${results.size} item(s)."
                        )
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    _uiState.update {
                        it.copy(
                            isCheckingBook = false,
                            statusMessage = "Check Book error: ${e.localizedMessage}"
                        )
                    }
                }
            }
        }
    }

    fun applyQuickFix(diagnostic: BookDiagnostic) {
        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return
        viewModelScope.launch {
            checkAndFixMutex.withLock {
                _uiState.update { it.copy(isCheckingBook = true) }
                try {
                    flushAllBuffersToWorkspace()
                    val opfRel = _uiState.value.opfRelativePath
                    val ok = repository.editorService.applyQuickFix(workspace, opfRel, diagnostic)
                    if (ok) {
                        fileBuffers.remove(diagnostic.relativePath)
                        fileBuffers.remove(opfRel)
                        val active = _uiState.value.activeFile
                        val refreshedContent = if (active != null && (active.relativePath == diagnostic.relativePath || active.relativePath == opfRel)) {
                            loadTextForFile(workspace, active)
                        } else _uiState.value.activeContent
                        val files = repository.editorService.listArchiveFiles(workspace, opfRel)
                        val results = repository.editorService.checkBook(workspace, opfRel)
                        _uiState.update {
                            it.copy(
                                isCheckingBook = false,
                                files = files,
                                activeContent = refreshedContent,
                                dirtyFiles = it.dirtyFiles + diagnostic.relativePath,
                                diagnostics = results,
                                previewRevision = it.previewRevision + 1,
                                statusMessage = "Applied Quick Fix: ${diagnostic.title}"
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                isCheckingBook = false,
                                statusMessage = "Quick Fix was already applied or not needed."
                            )
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    _uiState.update {
                        it.copy(
                            isCheckingBook = false,
                            statusMessage = "Quick Fix failed: ${e.localizedMessage}"
                        )
                    }
                }
            }
        }
    }

    fun saveBook(onSaved: () -> Unit = {}) {
        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            try {
                flushAllBuffersToWorkspace()
                val outEpub = repository.epubEngine.getBookFile(state.bookId)
                repository.epubEngine.repackWorkspaceToEpub(workspace, outEpub)
                val parsed = repository.epubEngine.inspectWorkspace(workspace)
                val hash = repository.epubEngine.computeFileSha256(outEpub)

                val existing = loadedBookItem
                if (existing != null) {
                    val updated = existing.copy(
                        title = parsed.title,
                        authors = parsed.authors,
                        publisher = parsed.publisher.ifBlank { existing.publisher },
                        language = parsed.language,
                        description = parsed.description.ifBlank { existing.description },
                        chapterCount = parsed.chapterCount,
                        wordCount = parsed.wordCount,
                        localFileHash = hash,
                        lastEditedSummary = "Edited & repacked in EPUB Studio",
                        updatedAtMillis = System.currentTimeMillis()
                    )
                    loadedBookItem = updated
                    repository.saveBook(updated)
                }

                _uiState.update {
                    it.copy(
                        isSaving = false,
                        bookTitle = parsed.title,
                        dirtyFiles = emptySet(),
                        multiFileReplaceUndo = emptyMap(),
                        statusMessage = "Saved & repacked EPUB (spec-compliant STORED mimetype)."
                    )
                }
                onSaved()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        statusMessage = "Save failed: ${e.localizedMessage}"
                    )
                }
            }
        }
    }

    fun exportSaveAsToUri(destUri: Uri) {
        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, showSaveAsDialog = false) }
            try {
                flushAllBuffersToWorkspace()
                val tempOut = File(workspace.parentFile, "${state.bookId}_export.epub")
                repository.epubEngine.repackWorkspaceToEpub(workspace, tempOut)
                // Copy tempOut to SAF destUri
                val ok = withContext(Dispatchers.IO) {
                    val bookTarget = repository.epubEngine.getBookFile(state.bookId)
                    tempOut.copyTo(bookTarget, overwrite = true)
                    tempOut.delete()
                    repository.epubEngine.exportBookFileToUri(state.bookId, destUri)
                }
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        statusMessage = if (ok) "Exported EPUB copy to device storage."
                        else "Export failed."
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isSaving = false, statusMessage = "Export error: ${e.localizedMessage}")
                }
            }
        }
    }

    fun cloneAsNewLibraryBook(newTitle: String) {
        val state = _uiState.value
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, showSaveAsDialog = false) }
            flushAllBuffersToWorkspace()
            val res = repository.cloneWorkspaceAsNewBook(state.bookId, newTitle)
            _uiState.update {
                it.copy(
                    isSaving = false,
                    statusMessage = res.fold(
                        onSuccess = { b -> "Cloned into library as '${b.title}'." },
                        onFailure = { e -> "Clone failed: ${e.localizedMessage}" }
                    )
                )
            }
        }
    }

    fun setSaveAsDialogVisible(visible: Boolean) {
        _uiState.update { it.copy(showSaveAsDialog = visible) }
    }

    fun requestExit(onAllowExit: () -> Unit) {
        if (_uiState.value.hasUnsavedChanges) {
            _uiState.update { it.copy(showUnsavedExitDialog = true) }
        } else {
            onAllowExit()
        }
    }

    fun dismissExitDialog() {
        _uiState.update { it.copy(showUnsavedExitDialog = false) }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun flushActiveBufferToWorkspace() {
        val state = _uiState.value
        val active = state.activeFile ?: return
        if (!active.isEditableText) return
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return
        fileBuffers[active.relativePath] = state.activeContent
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                EpubEngine.safeResolve(workspace, active.relativePath)
                    .writeText(state.activeContent, Charsets.UTF_8)
            }
        }
    }

    private suspend fun flushAllBuffersToWorkspace() = withContext(Dispatchers.IO) {
        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return@withContext
        state.activeFile?.let { active ->
            if (active.isEditableText) {
                fileBuffers[active.relativePath] = state.activeContent
            }
        }
        for ((rel, text) in fileBuffers) {
            runCatching {
                EpubEngine.safeResolve(workspace, rel).writeText(text, Charsets.UTF_8)
            }
        }
    }

    private suspend fun refreshFileListAndOpfBuffer(
        workspace: File,
        opfRel: String,
        dirtyAdditions: Set<String>,
        message: String
    ) {
        fileBuffers.remove(opfRel)
        val refreshedFiles = repository.editorService.listArchiveFiles(workspace, opfRel)
        val active = _uiState.value.activeFile
        val activeContent = if (active != null && active.relativePath == opfRel) {
            loadTextForFile(workspace, active)
        } else _uiState.value.activeContent

        _uiState.update {
            it.copy(
                files = refreshedFiles,
                activeFile = refreshedFiles.firstOrNull { f -> f.relativePath == active?.relativePath } ?: active,
                activeContent = activeContent,
                dirtyFiles = it.dirtyFiles + dirtyAdditions,
                previewRevision = it.previewRevision + 1,
                statusMessage = message
            )
        }
    }

    private fun lineNumberToOffset(text: String, targetLine: Int): Int {
        var line = 1
        for (i in text.indices) {
            if (line >= targetLine) return i
            if (text[i] == '\n') line++
        }
        return 0
    }
}
