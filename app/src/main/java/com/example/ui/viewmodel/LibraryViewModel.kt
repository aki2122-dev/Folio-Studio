package com.example.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.FolioRepository
import com.example.data.model.BookItem
import com.example.data.model.MetadataCandidate
import com.example.data.model.OpdsFeedEntry
import com.example.domain.search.CalibreSearchLexer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class LibraryViewMode { GRID, LIST }
enum class LibrarySortOption(val label: String) {
    RECENT("Recently Updated"),
    TITLE("Title A–Z"),
    AUTHOR("Author"),
    RATING("Highest Rated")
}

data class LibraryUiState(
    val books: List<BookItem> = emptyList(),
    val filteredBooks: List<BookItem> = emptyList(),
    val searchQuery: String = "",
    val activeQuickFilter: String = "ALL",
    val viewMode: LibraryViewMode = LibraryViewMode.GRID,
    val sortOption: LibrarySortOption = LibrarySortOption.RECENT,
    val selectedBookId: String? = null,
    val isBusy: Boolean = false,
    val metadataCandidates: List<MetadataCandidate> = emptyList(),
    val isSearchingMetadata: Boolean = false,
    val statusMessage: String? = null
) {
    val selectedBook: BookItem?
        get() = books.firstOrNull { it.id == selectedBookId }
}

class LibraryViewModel(
    private val repository: FolioRepository
) : ViewModel() {

    private val _searchQuery = MutableStateFlow("")
    private val _quickFilter = MutableStateFlow("ALL")
    private val _viewMode = MutableStateFlow(LibraryViewMode.GRID)
    private val _sortOption = MutableStateFlow(LibrarySortOption.RECENT)
    private val _selectedBookId = MutableStateFlow<String?>(null)
    private val _transient = MutableStateFlow(TransientState())

    private data class TransientState(
        val isBusy: Boolean = false,
        val metadataCandidates: List<MetadataCandidate> = emptyList(),
        val isSearchingMetadata: Boolean = false,
        val statusMessage: String? = null
    )

    init {
        viewModelScope.launch {
            repository.ensureDefaultsSeeded()
        }
    }

    val uiState: StateFlow<LibraryUiState> = combine(
        repository.booksFlow,
        _searchQuery,
        _quickFilter,
        _viewMode,
        _sortOption,
        _selectedBookId,
        _transient
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val allBooks = values[0] as List<BookItem>
        val query = values[1] as String
        val quick = values[2] as String
        val viewMode = values[3] as LibraryViewMode
        val sort = values[4] as LibrarySortOption
        val selectedId = values[5] as String?
        val trans = values[6] as TransientState

        val preFiltered = when (quick) {
            "CLOUD" -> allBooks.filter { it.isCloudOnly }
            "LOCAL" -> allBooks.filter { it.hasLocalFile }
            "RATED" -> allBooks.filter { it.rating >= 4 }
            "EDITED" -> allBooks.filter { !it.lastEditedSummary.isNullOrBlank() }
            else -> allBooks
        }
        val searched = CalibreSearchLexer.filterBooks(preFiltered, query)
        val sorted = when (sort) {
            LibrarySortOption.RECENT -> searched.sortedByDescending { it.updatedAtMillis }
            LibrarySortOption.TITLE -> searched.sortedBy { it.title.lowercase() }
            LibrarySortOption.AUTHOR -> searched.sortedBy { it.authorsDisplay.lowercase() }
            LibrarySortOption.RATING -> searched.sortedByDescending { it.rating }
        }

        LibraryUiState(
            books = allBooks,
            filteredBooks = sorted,
            searchQuery = query,
            activeQuickFilter = quick,
            viewMode = viewMode,
            sortOption = sort,
            selectedBookId = selectedId,
            isBusy = trans.isBusy,
            metadataCandidates = trans.metadataCandidates,
            isSearchingMetadata = trans.isSearchingMetadata,
            statusMessage = trans.statusMessage
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = LibraryUiState()
    )

    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
    }

    fun onQuickFilterSelected(filter: String) {
        _quickFilter.value = filter
    }

    fun toggleViewMode() {
        _viewMode.value = if (_viewMode.value == LibraryViewMode.GRID) LibraryViewMode.LIST else LibraryViewMode.GRID
    }

    fun setSortOption(option: LibrarySortOption) {
        _sortOption.value = option
    }

    fun selectBook(bookId: String?) {
        _selectedBookId.value = bookId
        _transient.update { it.copy(metadataCandidates = emptyList()) }
    }

    fun clearStatusMessage() {
        _transient.update { it.copy(statusMessage = null) }
    }

    fun importEpub(uri: Uri, linkToBookId: String? = null) {
        viewModelScope.launch {
            _transient.update { it.copy(isBusy = true) }
            val result = repository.importLocalEpub(uri, linkToBookId)
            _transient.update {
                it.copy(
                    isBusy = false,
                    statusMessage = result.fold(
                        onSuccess = { b ->
                            _selectedBookId.value = b.id
                            if (linkToBookId != null) "Linked local EPUB to '${b.title}'."
                            else "Imported '${b.title}' (${b.chapterCount} chapters)."
                        },
                        onFailure = { e -> "Import failed: ${e.localizedMessage}" }
                    )
                )
            }
        }
    }

    fun createStarterEpub(title: String, author: String, series: String, tagsRaw: String) {
        viewModelScope.launch {
            _transient.update { it.copy(isBusy = true) }
            val tags = tagsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val res = repository.createNewStarterBook(
                title = title,
                author = author,
                series = series,
                tags = tags.ifEmpty { listOf("editorial", "epub3") }
            )
            _transient.update {
                it.copy(
                    isBusy = false,
                    statusMessage = res.fold(
                        onSuccess = { b ->
                            _selectedBookId.value = b.id
                            "Created editable EPUB '${b.title}'."
                        },
                        onFailure = { e -> "Could not create EPUB: ${e.localizedMessage}" }
                    )
                )
            }
        }
    }

    fun saveBookMetadata(updated: BookItem) {
        viewModelScope.launch {
            _transient.update { it.copy(isBusy = true) }
            val res = repository.updateBookMetadataAndOpf(updated)
            _transient.update {
                it.copy(
                    isBusy = false,
                    statusMessage = res.fold(
                        onSuccess = { "Saved metadata & OPF for '${it.title}'." },
                        onFailure = { e -> "Metadata update failed: ${e.localizedMessage}" }
                    )
                )
            }
        }
    }

    fun replaceCoverFromPhotoPicker(book: BookItem, uri: Uri) {
        viewModelScope.launch {
            val res = repository.replaceBookCoverFromPhotoPicker(book, uri)
            _transient.update {
                it.copy(
                    statusMessage = res.fold(
                        onSuccess = { "Cover thumbnail updated (downsampled safely)." },
                        onFailure = { e -> "Cover update failed: ${e.localizedMessage}" }
                    )
                )
            }
        }
    }

    fun fetchOnlineMetadata(book: BookItem) {
        viewModelScope.launch {
            _transient.update { it.copy(isSearchingMetadata = true, metadataCandidates = emptyList()) }
            val res = repository.searchOnlineMetadata(book)
            _transient.update {
                it.copy(
                    isSearchingMetadata = false,
                    metadataCandidates = res.getOrDefault(emptyList()),
                    statusMessage = res.fold(
                        onSuccess = { list ->
                            if (list.isEmpty()) "No online matches found on Open Library or Google Books."
                            else "Found ${list.size} online metadata matches."
                        },
                        onFailure = { e -> "Online lookup error: ${e.localizedMessage}" }
                    )
                )
            }
        }
    }

    fun applyMetadataCandidate(
        book: BookItem,
        candidate: MetadataCandidate,
        applyTitle: Boolean,
        applyAuthors: Boolean,
        applyDescription: Boolean,
        applyTags: Boolean,
        applyCoverUrl: Boolean
    ) {
        val merged = book.copy(
            title = if (applyTitle) candidate.title else book.title,
            authors = if (applyAuthors && candidate.authors.isNotEmpty()) candidate.authors else book.authors,
            publisher = candidate.publisher ?: book.publisher,
            isbn = candidate.isbn ?: book.isbn,
            language = candidate.language ?: book.language,
            description = if (applyDescription && !candidate.description.isNullOrBlank()) candidate.description else book.description,
            tags = if (applyTags) (book.tags + candidate.tags).distinct().take(30) else book.tags,
            coverUrl = if (applyCoverUrl && !candidate.coverUrl.isNullOrBlank()) candidate.coverUrl else book.coverUrl
        )
        _transient.update { it.copy(metadataCandidates = emptyList()) }
        saveBookMetadata(merged)
    }

    fun clearMetadataCandidates() {
        _transient.update { it.copy(metadataCandidates = emptyList()) }
    }

    fun downloadCloudRecordFromOpds(book: BookItem) {
        val url = book.opdsSourceUrl ?: return
        viewModelScope.launch {
            _transient.update { it.copy(isBusy = true) }
            val entry = OpdsFeedEntry(
                title = book.title,
                author = book.authorsDisplay,
                summary = book.description,
                epubDownloadUrl = url,
                coverUrl = book.coverUrl,
                categories = book.tags,
                language = book.language
            )
            val res = repository.downloadBookFromOpds(null, entry, targetBookId = book.id)
            _transient.update {
                it.copy(
                    isBusy = false,
                    statusMessage = res.fold(
                        onSuccess = { "Downloaded local EPUB for '${it.title}'." },
                        onFailure = { e -> "OPDS download failed: ${e.localizedMessage}" }
                    )
                )
            }
        }
    }

    fun rollbackLastPlugin(book: BookItem) {
        viewModelScope.launch {
            _transient.update { it.copy(isBusy = true) }
            val res = repository.rollbackBookSnapshot(book)
            _transient.update {
                it.copy(
                    isBusy = false,
                    statusMessage = res.fold(
                        onSuccess = { "Restored '${it.title}' from pre-plugin snapshot." },
                        onFailure = { e -> e.localizedMessage ?: "Rollback failed" }
                    )
                )
            }
        }
    }

    fun exportBookToUri(bookId: String, uri: Uri) {
        viewModelScope.launch {
            val ok = repository.epubEngine.exportBookFileToUri(bookId, uri)
            _transient.update {
                it.copy(statusMessage = if (ok) "Exported EPUB to device storage." else "Export failed.")
            }
        }
    }

    fun deleteBook(bookId: String) {
        viewModelScope.launch {
            repository.deleteBook(bookId)
            if (_selectedBookId.value == bookId) _selectedBookId.value = null
            _transient.update { it.copy(statusMessage = "Book removed from library.") }
        }
    }
}
