package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.BookItem
import com.example.ui.viewmodel.LibrarySortOption
import com.example.ui.viewmodel.LibraryViewMode
import com.example.ui.viewmodel.LibraryViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    isSignedIn: Boolean,
    onOpenSyncTab: () -> Unit,
    onOpenInReader: (String) -> Unit,
    onOpenInEditor: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showSortMenu by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }

    val importEpubLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importEpub(uri)
    }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Folio Studio",
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = "${state.filteredBooks.size} of ${state.books.size} volumes",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    // Optional sync status pill (clickable -> Sync & OPDS tab)
                    Surface(
                        onClick = onOpenSyncTab,
                        shape = RoundedCornerShape(20.dp),
                        color = if (isSignedIn) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .testTag("sync_status_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (isSignedIn) Icons.Default.CloudDone else Icons.Default.CloudOff,
                                contentDescription = if (isSignedIn) "Cloud Sync active" else "Local mode",
                                modifier = Modifier.size(16.dp),
                                tint = if (isSignedIn) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = if (isSignedIn) "Synced" else "Local",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }

                    IconButton(
                        onClick = { viewModel.toggleViewMode() },
                        modifier = Modifier.testTag("toggle_view_mode_button")
                    ) {
                        Icon(
                            imageVector = if (state.viewMode == LibraryViewMode.GRID) {
                                Icons.AutoMirrored.Filled.ViewList
                            } else {
                                Icons.Default.GridView
                            },
                            contentDescription = "Switch library layout"
                        )
                    }

                    Box {
                        IconButton(
                            onClick = { showSortMenu = true },
                            modifier = Modifier.testTag("sort_library_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort books")
                        }
                        DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = { showSortMenu = false }
                        ) {
                            LibrarySortOption.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = option.label,
                                            fontWeight = if (state.sortOption == option) FontWeight.Bold else FontWeight.Normal
                                        )
                                    },
                                    onClick = {
                                        viewModel.setSortOption(option)
                                        showSortMenu = false
                                    }
                                )
                            }
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    importEpubLauncher.launch(arrayOf("application/epub+zip", "application/octet-stream"))
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.testTag("import_epub_fab")
            ) {
                Icon(Icons.Default.FileOpen, contentDescription = "Import EPUB file")
            }
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isWideScreen = maxWidth >= 840.dp

            Row(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .weight(if (isWideScreen && state.selectedBook != null) 0.56f else 1f)
                        .fillMaxHeight()
                ) {
                    if (state.isBusy) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    // Quoted Calibre Search Lexer Bar
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = viewModel::onSearchQueryChanged,
                        placeholder = {
                            Text(
                                text = """Search e.g. author:"Le Guin" rating:>=4 tag:fantasy""",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (state.searchQuery.isNotEmpty()) {
                                IconButton(onClick = { viewModel.onSearchQueryChanged("") }) {
                                    Icon(Icons.Default.Clear, contentDescription = "Clear search")
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .testTag("calibre_search_input")
                    )

                    // Quick filter chips + New EPUB action
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val filters = listOf(
                            "ALL" to "All",
                            "LOCAL" to "Local Ready",
                            "CLOUD" to "Cloud Records",
                            "RATED" to "4+ Stars",
                            "EDITED" to "Edited"
                        )
                        items(filters) { (key, label) ->
                            FilterChip(
                                selected = state.activeQuickFilter == key,
                                onClick = { viewModel.onQuickFilterSelected(key) },
                                label = { Text(label) },
                                modifier = Modifier.testTag("filter_chip_${key.lowercase()}")
                            )
                        }
                        item {
                            OutlinedButton(
                                onClick = { showCreateDialog = true },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("new_epub_button")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("New EPUB")
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    if (state.filteredBooks.isEmpty()) {
                        LibraryEmptyState(
                            hasBooksAtAll = state.books.isNotEmpty(),
                            onImportEpub = {
                                importEpubLauncher.launch(arrayOf("application/epub+zip", "application/octet-stream"))
                            },
                            onCreateStarter = { showCreateDialog = true },
                            onClearFilters = {
                                viewModel.onSearchQueryChanged("")
                                viewModel.onQuickFilterSelected("ALL")
                            }
                        )
                    } else if (state.viewMode == LibraryViewMode.GRID) {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 152.dp),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 92.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(state.filteredBooks, key = { it.id }) { book ->
                                BookGridCard(
                                    book = book,
                                    selected = book.id == state.selectedBookId,
                                    onClick = { viewModel.selectBook(book.id) },
                                    onQuickRead = { onOpenInReader(book.id) },
                                    onQuickEdit = { onOpenInEditor(book.id) }
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 92.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(state.filteredBooks, key = { it.id }) { book ->
                                BookListRowCard(
                                    book = book,
                                    selected = book.id == state.selectedBookId,
                                    onClick = { viewModel.selectBook(book.id) },
                                    onQuickRead = { onOpenInReader(book.id) },
                                    onQuickEdit = { onOpenInEditor(book.id) }
                                )
                            }
                        }
                    }
                }

                // Adaptive List-Detail split pane on tablets/foldables
                if (isWideScreen && state.selectedBook != null) {
                    VerticalDivider()
                    BookDetailPane(
                        book = state.selectedBook!!,
                        isSearchingMetadata = state.isSearchingMetadata,
                        metadataCandidates = state.metadataCandidates,
                        onClose = { viewModel.selectBook(null) },
                        onOpenInReader = onOpenInReader,
                        onOpenInEditor = onOpenInEditor,
                        onSaveMetadata = viewModel::saveBookMetadata,
                        onFetchMetadata = viewModel::fetchOnlineMetadata,
                        onApplyCandidate = viewModel::applyMetadataCandidate,
                        onDismissCandidates = viewModel::clearMetadataCandidates,
                        onReplaceCoverUri = viewModel::replaceCoverFromPhotoPicker,
                        onLinkLocalEpub = { bookId, uri -> viewModel.importEpub(uri, linkToBookId = bookId) },
                        onDownloadViaOpds = viewModel::downloadCloudRecordFromOpds,
                        onRollbackSnapshot = viewModel::rollbackLastPlugin,
                        onExportBook = viewModel::exportBookToUri,
                        onDeleteBook = viewModel::deleteBook,
                        modifier = Modifier.weight(0.44f)
                    )
                }
            }

            // Compact phone modal bottom sheet for Book Inspector
            if (!isWideScreen && state.selectedBook != null) {
                val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ModalBottomSheet(
                    onDismissRequest = { viewModel.selectBook(null) },
                    sheetState = sheetState
                ) {
                    BookDetailPane(
                        book = state.selectedBook!!,
                        isSearchingMetadata = state.isSearchingMetadata,
                        metadataCandidates = state.metadataCandidates,
                        onClose = { viewModel.selectBook(null) },
                        onOpenInReader = { id ->
                            viewModel.selectBook(null)
                            onOpenInReader(id)
                        },
                        onOpenInEditor = { id ->
                            viewModel.selectBook(null)
                            onOpenInEditor(id)
                        },
                        onSaveMetadata = viewModel::saveBookMetadata,
                        onFetchMetadata = viewModel::fetchOnlineMetadata,
                        onApplyCandidate = viewModel::applyMetadataCandidate,
                        onDismissCandidates = viewModel::clearMetadataCandidates,
                        onReplaceCoverUri = viewModel::replaceCoverFromPhotoPicker,
                        onLinkLocalEpub = { bookId, uri -> viewModel.importEpub(uri, linkToBookId = bookId) },
                        onDownloadViaOpds = viewModel::downloadCloudRecordFromOpds,
                        onRollbackSnapshot = viewModel::rollbackLastPlugin,
                        onExportBook = viewModel::exportBookToUri,
                        onDeleteBook = viewModel::deleteBook,
                        modifier = Modifier.fillMaxHeight(0.9f)
                    )
                }
            }
        }
    }

    if (showCreateDialog) {
        CreateStarterEpubDialog(
            onDismiss = { showCreateDialog = false },
            onCreate = { title, author, series, tags ->
                showCreateDialog = false
                viewModel.createStarterEpub(title, author, series, tags)
            }
        )
    }
}

@Composable
private fun BookGridCard(
    book: BookItem,
    selected: Boolean,
    onClick: () -> Unit,
    onQuickRead: () -> Unit,
    onQuickEdit: () -> Unit
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = if (selected) 4.dp else 1.dp),
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("book_card_${book.id}")
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.72f)
            ) {
                BookCoverArtwork(
                    book = book,
                    modifier = Modifier.fillMaxSize()
                )
                if (book.isCloudOnly) {
                    StatusBadgeChip(
                        text = "Cloud",
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                    )
                }
                if (book.hasLocalFile) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                    ) {
                        Surface(
                            onClick = onQuickRead,
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.94f)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.MenuBook,
                                contentDescription = "Read EPUB",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .padding(6.dp)
                                    .size(18.dp)
                            )
                        }
                        Surface(
                            onClick = onQuickEdit,
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Code,
                                contentDescription = "Open in EPUB Editor",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .padding(6.dp)
                                    .size(18.dp)
                            )
                        }
                    }
                }
            }
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = book.authorsDisplay,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${book.format} · ${book.chapterCount}ch",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    if (book.rating > 0) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.Star,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "${book.rating}",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BookListRowCard(
    book: BookItem,
    selected: Boolean,
    onClick: () -> Unit,
    onQuickRead: () -> Unit,
    onQuickEdit: () -> Unit
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("book_row_${book.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            BookCoverArtwork(
                book = book,
                modifier = Modifier
                    .width(50.dp)
                    .height(72.dp)
                    .clip(RoundedCornerShape(7.dp))
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = book.authorsDisplay,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (book.isCloudOnly) {
                        StatusBadgeChip("Cloud Record", MaterialTheme.colorScheme.tertiaryContainer)
                    } else {
                        StatusBadgeChip("${book.chapterCount} ch", MaterialTheme.colorScheme.secondaryContainer)
                    }
                    if (book.tags.isNotEmpty()) {
                        Text(
                            text = book.tags.take(3).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            if (book.hasLocalFile) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onQuickRead) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.MenuBook,
                            contentDescription = "Read EPUB",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = onQuickEdit) {
                        Icon(
                            imageVector = Icons.Default.Code,
                            contentDescription = "Edit EPUB",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Icon(
                    imageVector = Icons.Default.Cloud,
                    contentDescription = "Cloud only record",
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
    }
}

@Composable
private fun LibraryEmptyState(
    hasBooksAtAll: Boolean,
    onImportEpub: () -> Unit,
    onCreateStarter: () -> Unit,
    onClearFilters: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(76.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.LibraryBooks,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp)
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = if (hasBooksAtAll) "No matching books" else "Your Mobile Calibre Studio",
            style = MaterialTheme.typography.headlineSmall
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (hasBooksAtAll) {
                "Try clearing your Calibre search tokens or switching the active filter."
            } else {
                "Import a local .epub from device storage, browse an OPDS server, or scaffold a starter EPUB 3 to test the full standalone editor."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(20.dp))
        if (hasBooksAtAll) {
            Button(onClick = onClearFilters) { Text("Reset Search & Filters") }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onImportEpub,
                    modifier = Modifier.testTag("empty_import_epub_button")
                ) {
                    Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import EPUB")
                }
                OutlinedButton(
                    onClick = onCreateStarter,
                    modifier = Modifier.testTag("empty_create_epub_button")
                ) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New EPUB")
                }
            }
        }
    }
}

@Composable
private fun CreateStarterEpubDialog(
    onDismiss: () -> Unit,
    onCreate: (title: String, author: String, series: String, tags: String) -> Unit
) {
    var title by remember { mutableStateOf("The Archivist's Handbook") }
    var author by remember { mutableStateOf("Elena Vance") }
    var series by remember { mutableStateOf("Studio Monographs") }
    var tags by remember { mutableStateOf("typography, epub3, reference") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Editable EPUB 3") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Generates a real spec-compliant EPUB 3 archive with cover, stylesheet, nav.xhtml, and two chapters ready for the Editor Studio.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = author,
                    onValueChange = { author = it },
                    label = { Text("Author") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = series,
                    onValueChange = { series = it },
                    label = { Text("Series (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    label = { Text("Tags (comma-separated)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(title, author, series, tags) },
                modifier = Modifier.testTag("confirm_create_epub_button")
            ) {
                Text("Create EPUB")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
