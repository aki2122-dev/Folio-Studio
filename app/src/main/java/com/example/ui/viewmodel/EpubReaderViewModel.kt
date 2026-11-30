package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.FolioRepository
import com.example.data.local.ReaderBookmark
import com.example.data.local.ReaderFontFamily
import com.example.data.local.ReaderPreferencesStore
import com.example.data.local.ReaderTextAlign
import com.example.data.local.ReaderTheme
import com.example.data.local.ReaderTypographySettings
import com.example.data.model.BookItem
import com.example.engine.epub.EpubEngine
import com.example.engine.epub.ReaderChapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class ReaderSearchHit(
    val chapterIndex: Int,
    val chapterTitle: String,
    val relativePath: String,
    val snippet: String
)

data class EpubReaderUiState(
    val bookId: String = "",
    val bookTitle: String = "",
    val authorsDisplay: String = "",
    val workspacePath: String = "",
    val opfRelativePath: String = "OEBPS/content.opf",
    val chapters: List<ReaderChapter> = emptyList(),
    val currentChapterIndex: Int = 0,
    val settings: ReaderTypographySettings = ReaderTypographySettings(),
    val bookmarks: List<ReaderBookmark> = emptyList(),
    val searchQuery: String = "",
    val searchResults: List<ReaderSearchHit> = emptyList(),
    val isSearching: Boolean = false,
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val previewRevision: Int = 1
) {
    val currentChapter: ReaderChapter?
        get() = chapters.getOrNull(currentChapterIndex)

    val isCurrentChapterBookmarked: Boolean
        get() = bookmarks.any { it.chapterIndex == currentChapterIndex }

    val progressFraction: Float
        get() = if (chapters.isEmpty()) 0f
        else ((currentChapterIndex + 1).toFloat() / chapters.size.toFloat()).coerceIn(0f, 1f)
}

/**
 * ViewModel for the BookFlow-inspired EPUB Reader.
 * Handles chapter extraction, theme/typography persistence, bookmarks,
 * in-book text search, internal link navigation, and reading progress sync.
 */
class EpubReaderViewModel(
    private val repository: FolioRepository,
    private val preferencesStore: ReaderPreferencesStore
) : ViewModel() {

    private val _uiState = MutableStateFlow(EpubReaderUiState())
    val uiState: StateFlow<EpubReaderUiState> = _uiState.asStateFlow()

    private var activeBookItem: BookItem? = null
    private var bookmarksJob: Job? = null
    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            preferencesStore.settingsFlow.collect { prefs ->
                _uiState.update { state ->
                    state.copy(
                        settings = prefs,
                        previewRevision = state.previewRevision + 1
                    )
                }
            }
        }
    }

    fun openBook(bookId: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    bookId = bookId,
                    isLoading = true,
                    errorMessage = null
                )
            }

            bookmarksJob?.cancel()
            bookmarksJob = viewModelScope.launch {
                preferencesStore.observeBookmarks(bookId).collect { list ->
                    _uiState.update { it.copy(bookmarks = list) }
                }
            }

            try {
                val book = repository.booksFlow.first().firstOrNull { it.id == bookId }
                activeBookItem = book
                val epubFile = repository.epubEngine.getBookFile(bookId)
                val workspace = repository.epubEngine.getWorkspaceDir(bookId)

                if (!epubFile.exists() && !workspace.exists()) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = "No local EPUB file found on this device. Link or pull via OPDS first."
                        )
                    }
                    return@launch
                }

                withContext(Dispatchers.IO) {
                    if (epubFile.exists() && (!workspace.exists() || !File(workspace, "META-INF/container.xml").exists())) {
                        repository.epubEngine.unpackEpubToWorkspace(epubFile, workspace)
                    }
                }

                val opfRel = repository.epubEngine.resolveOpfRelativePath(workspace)
                val chapters = repository.editorService.extractChapterList(workspace, opfRel)

                if (chapters.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = "This EPUB archive has no readable spine chapters."
                        )
                    }
                    return@launch
                }

                val savedChapter = preferencesStore.observeLastChapter(bookId).first()
                val clampedIndex = savedChapter.coerceIn(0, chapters.lastIndex)

                _uiState.update { state ->
                    state.copy(
                        bookId = bookId,
                        bookTitle = book?.title ?: "Reader",
                        authorsDisplay = book?.authorsDisplay.orEmpty(),
                        workspacePath = workspace.absolutePath,
                        opfRelativePath = opfRel,
                        chapters = chapters,
                        currentChapterIndex = clampedIndex,
                        isLoading = false,
                        errorMessage = null,
                        previewRevision = state.previewRevision + 1
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Unable to open EPUB: ${e.localizedMessage ?: "unknown error"}"
                    )
                }
            }
        }
    }

    fun goToChapter(index: Int) {
        val state = _uiState.value
        if (state.chapters.isEmpty()) return
        val clamped = index.coerceIn(0, state.chapters.lastIndex)
        if (clamped == state.currentChapterIndex) return

        _uiState.update {
            it.copy(
                currentChapterIndex = clamped,
                previewRevision = it.previewRevision + 1
            )
        }
        persistReadingPosition(state.bookId, clamped, state.chapters.size)
    }

    fun goToRelativePath(relativePath: String) {
        val clean = relativePath.substringBefore('#').trimStart('/')
        val state = _uiState.value
        val idx = state.chapters.indexOfFirst { it.relativePath.equals(clean, ignoreCase = true) }
        if (idx >= 0) {
            goToChapter(idx)
        }
    }

    fun nextChapter() {
        val state = _uiState.value
        if (state.currentChapterIndex < state.chapters.lastIndex) {
            goToChapter(state.currentChapterIndex + 1)
        }
    }

    fun previousChapter() {
        val state = _uiState.value
        if (state.currentChapterIndex > 0) {
            goToChapter(state.currentChapterIndex - 1)
        }
    }

    private fun persistReadingPosition(bookId: String, chapterIndex: Int, totalChapters: Int) {
        if (bookId.isBlank() || totalChapters <= 0) return
        viewModelScope.launch(Dispatchers.IO) {
            preferencesStore.saveLastChapter(bookId, chapterIndex)
            val currentBook = activeBookItem ?: return@launch
            val progress = ((chapterIndex + 1).toDouble() / totalChapters.toDouble()).coerceIn(0.0, 1.0)
            val updated = currentBook.copy(
                readingProgress = progress,
                updatedAtMillis = System.currentTimeMillis()
            )
            activeBookItem = updated
            runCatching { repository.saveBook(updated) }
        }
    }

    fun setTheme(theme: ReaderTheme) {
        viewModelScope.launch {
            preferencesStore.updateSettings { it.copy(theme = theme) }
        }
    }

    fun setFontFamily(fontFamily: ReaderFontFamily) {
        viewModelScope.launch {
            preferencesStore.updateSettings { it.copy(fontFamily = fontFamily) }
        }
    }

    fun setFontSizeSp(sizeSp: Int) {
        viewModelScope.launch {
            preferencesStore.updateSettings { it.copy(fontSizeSp = sizeSp.coerceIn(13, 30)) }
        }
    }

    fun setLineHeight(lineHeight: Float) {
        viewModelScope.launch {
            preferencesStore.updateSettings { it.copy(lineHeight = lineHeight.coerceIn(1.2f, 2.2f)) }
        }
    }

    fun setHorizontalMarginDp(marginDp: Int) {
        viewModelScope.launch {
            preferencesStore.updateSettings { it.copy(horizontalMarginDp = marginDp.coerceIn(8, 44)) }
        }
    }

    fun setTextAlign(textAlign: ReaderTextAlign) {
        viewModelScope.launch {
            preferencesStore.updateSettings { it.copy(textAlign = textAlign) }
        }
    }

    fun toggleCurrentBookmark() {
        val state = _uiState.value
        val chapter = state.currentChapter ?: return
        viewModelScope.launch {
            val added = preferencesStore.toggleBookmark(
                bookId = state.bookId,
                chapterIndex = chapter.index,
                chapterTitle = chapter.title,
                relativePath = chapter.relativePath
            )
            _uiState.update {
                it.copy(
                    statusMessage = if (added) "Bookmarked \"${chapter.title}\"" else "Removed bookmark"
                )
            }
        }
    }

    fun removeBookmark(chapterIndex: Int) {
        val bookId = _uiState.value.bookId
        viewModelScope.launch {
            preferencesStore.removeBookmark(bookId, chapterIndex)
        }
    }

    fun searchInBook(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            _uiState.update { it.copy(searchResults = emptyList(), isSearching = false) }
            return
        }

        val state = _uiState.value
        val workspace = File(state.workspacePath)
        if (!workspace.exists()) return

        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearching = true) }
            val hits = withContext(Dispatchers.IO) {
                val tagRegex = Regex("<[^>]+>")
                val spaceRegex = Regex("\\s+")
                val found = mutableListOf<ReaderSearchHit>()
                for (chapter in state.chapters) {
                    val file = runCatching { EpubEngine.safeResolve(workspace, chapter.relativePath) }.getOrNull()
                        ?: continue
                    if (!file.exists()) continue
                    val plainText = file.readText(Charsets.UTF_8)
                        .replace(tagRegex, " ")
                        .replace("&nbsp;", " ")
                        .replace("&amp;", "&")
                        .replace(spaceRegex, " ")
                        .trim()
                    val matchIdx = plainText.indexOf(trimmed, ignoreCase = true)
                    if (matchIdx >= 0) {
                        val start = (matchIdx - 42).coerceAtLeast(0)
                        val end = (matchIdx + trimmed.length + 78).coerceAtMost(plainText.length)
                        val prefix = if (start > 0) "…" else ""
                        val suffix = if (end < plainText.length) "…" else ""
                        found += ReaderSearchHit(
                            chapterIndex = chapter.index,
                            chapterTitle = chapter.title,
                            relativePath = chapter.relativePath,
                            snippet = "$prefix${plainText.substring(start, end)}$suffix"
                        )
                    }
                    if (found.size >= 40) break
                }
                found
            }
            _uiState.update { it.copy(searchResults = hits, isSearching = false) }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun buildInjectedReaderCss(settings: ReaderTypographySettings): String {
        val fontRule = settings.fontFamily.cssValue?.let {
            "font-family: $it !important;"
        }.orEmpty()
        return """
            html, body {
                background-color: ${settings.theme.bgHex} !important;
                color: ${settings.theme.fgHex} !important;
                $fontRule
                font-size: ${settings.fontSizeSp}px !important;
                line-height: ${settings.lineHeight} !important;
                margin: 0 !important;
                padding: 18px ${settings.horizontalMarginDp}px 44px ${settings.horizontalMarginDp}px !important;
                box-sizing: border-box !important;
                max-width: 100% !important;
                overflow-wrap: break-word !important;
            }
            body p, body div, body span, body li, body blockquote {
                color: ${settings.theme.fgHex} !important;
                ${if (fontRule.isNotEmpty()) fontRule else ""}
                line-height: ${settings.lineHeight} !important;
            }
            p {
                text-align: ${settings.textAlign.cssValue} !important;
                margin-top: 0.45em;
                margin-bottom: 0.75em;
            }
            h1, h2, h3, h4, h5, h6 {
                color: ${settings.theme.fgHex} !important;
                line-height: 1.3 !important;
                margin-top: 1.1em;
                margin-bottom: 0.5em;
            }
            a {
                color: ${settings.theme.linkHex} !important;
            }
            img, svg {
                max-width: 100% !important;
                height: auto !important;
                display: block;
                margin: 12px auto;
            }
            blockquote {
                border-left: 3px solid ${settings.theme.linkHex};
                padding-left: 12px;
                margin-left: 6px;
                opacity: 0.9;
            }
            pre, code {
                white-space: pre-wrap !important;
                word-break: break-word !important;
            }
        """.trimIndent()
    }
}
