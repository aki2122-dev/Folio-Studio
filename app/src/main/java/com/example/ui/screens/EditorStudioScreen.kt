package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material.icons.filled.Style
import androidx.compose.material.icons.filled.Toc
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.engine.epub.EpubFileGroup
import com.example.ui.theme.FolioStudioTheme
import com.example.ui.viewmodel.EditorPaneTab
import com.example.ui.viewmodel.EditorStudioViewModel
import kotlinx.coroutines.launch

/**
 * Standalone Full-Screen EPUB Editor Studio ("Mini-App in the App").
 * Completely decoupled from the main 3-tab navigation bar, with its own TopAppBar,
 * File Drawer/Tree, Contextual Action Toolbar, Unsaved-Changes Exit Guard,
 * Calibre-Grade Find & Replace, Sandboxed Live Preview, Check Book, and Save / Save As.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorStudioScreen(
    bookId: String,
    viewModel: EditorStudioViewModel,
    onOpenReader: (String) -> Unit,
    onExitEditor: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    LaunchedEffect(bookId) {
        viewModel.openBook(bookId)
    }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    // Intercept system back button with unsaved-changes guard
    BackHandler {
        viewModel.requestExit(onAllowExit = onExitEditor)
    }

    // External File Injection (OpenMultipleDocuments for fonts, images, CSS, XHTML)
    val importAssetsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importExternalAssets(uris)
        }
    }

    // Save As -> Export to device storage via SAF CreateDocument
    val exportSaveAsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/epub+zip")
    ) { uri ->
        if (uri != null) {
            viewModel.exportSaveAsToUri(uri)
        }
    }

    FolioStudioTheme(darkTheme = state.darkEditorTheme) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isWideStudio = maxWidth >= 860.dp

            val studioScaffold: @Composable () -> Unit = {
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    topBar = {
                        TopAppBar(
                            navigationIcon = {
                                IconButton(
                                    onClick = { viewModel.requestExit(onAllowExit = onExitEditor) },
                                    modifier = Modifier.testTag("editor_exit_button")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Exit EPUB Editor")
                                }
                            },
                            title = {
                                Column {
                                    Text(
                                        text = if (state.hasUnsavedChanges) "${state.bookTitle} •" else state.bookTitle.ifBlank { "EPUB Editor Studio" },
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = state.activeFile?.relativePath ?: "Archive Workspace",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            },
                            actions = {
                                if (!isWideStudio) {
                                    IconButton(
                                        onClick = { scope.launch { drawerState.open() } },
                                        modifier = Modifier.testTag("editor_open_drawer_button")
                                    ) {
                                        Icon(Icons.Default.FolderOpen, contentDescription = "Archive file tree")
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        viewModel.saveBook { onOpenReader(bookId) }
                                    },
                                    enabled = !state.isSaving,
                                    modifier = Modifier.testTag("editor_open_reader_button")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = "Read book in Reader")
                                }
                                IconButton(
                                    onClick = { viewModel.toggleFindBar() },
                                    modifier = Modifier.testTag("editor_toggle_find_button")
                                ) {
                                    Icon(Icons.Default.FindReplace, contentDescription = "Find and Replace")
                                }
                                IconButton(
                                    onClick = { viewModel.toggleEditorTheme() },
                                    modifier = Modifier.testTag("editor_toggle_theme_button")
                                ) {
                                    Icon(
                                        imageVector = if (state.darkEditorTheme) Icons.Default.LightMode else Icons.Default.DarkMode,
                                        contentDescription = "Toggle editor light or dark theme"
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.saveBook() },
                                    enabled = !state.isSaving,
                                    modifier = Modifier.testTag("editor_save_button")
                                ) {
                                    Icon(Icons.Default.Save, contentDescription = "Save and repack EPUB")
                                }
                                IconButton(
                                    onClick = { viewModel.setSaveAsDialogVisible(true) },
                                    enabled = !state.isSaving,
                                    modifier = Modifier.testTag("editor_save_as_button")
                                ) {
                                    Icon(Icons.Default.SaveAs, contentDescription = "Save As or Clone EPUB")
                                }
                            }
                        )
                    }
                ) { innerPadding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (state.isLoading || state.isSaving) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }

                        // Collapsible Calibre-Grade Find & Replace Bar
                        AnimatedVisibility(visible = state.isFindBarOpen) {
                            CalibreFindReplaceBar(
                                findQuery = state.findQuery,
                                replaceQuery = state.replaceQuery,
                                mode = state.findMode,
                                scope = state.findScope,
                                caseSensitive = state.caseSensitive,
                                matches = state.findMatches,
                                onUpdateParams = viewModel::updateFindParams,
                                onReplaceAll = viewModel::runReplaceAll,
                                onJumpToMatch = { match ->
                                    val target = state.files.firstOrNull { it.relativePath == match.relativePath }
                                    if (target != null) {
                                        viewModel.selectFile(target, jumpToLine = match.lineNumber)
                                    }
                                },
                                onClose = { viewModel.toggleFindBar(false) }
                            )
                        }

                        // Contextual Authoring Action Toolbar
                        EditorActionToolbar(
                            activeFileGroup = state.activeFile?.group,
                            canUndo = state.undoStack.isNotEmpty() || state.multiFileReplaceUndo.isNotEmpty(),
                            onUndo = viewModel::undoLastEdit,
                            onApplyCssToAll = viewModel::applyActiveCssToAllChapters,
                            onInsertInlineToc = viewModel::insertInlineTocAtCursor,
                            onInsertTag = viewModel::insertSnippetAtCursor,
                            onCheckBook = { viewModel.setActivePane(EditorPaneTab.CHECK) }
                        )
                        HorizontalDivider()

                        if (state.isLoading) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        } else if (isWideStudio) {
                            // Tablet / Foldable 3-pane studio: Docked File Tree | Code Editor | Live Preview / Check
                            Row(modifier = Modifier.fillMaxSize()) {
                                ArchiveFileTreePanel(
                                    files = state.files,
                                    opfRelativePath = state.opfRelativePath,
                                    activeFileRel = state.activeFile?.relativePath,
                                    dirtyFiles = state.dirtyFiles,
                                    onSelectFile = { viewModel.selectFile(it) },
                                    onImportAssets = { importAssetsLauncher.launch(arrayOf("*/*")) },
                                    onSetAsCover = viewModel::setFileAsCover,
                                    onRevokeCover = viewModel::revokeCoverRole,
                                    onSetAsToc = viewModel::setFileAsToc,
                                    onRevokeToc = viewModel::revokeTocRole,
                                    onDeleteFile = viewModel::requestDeleteFile,
                                    modifier = Modifier.width(240.dp)
                                )
                                VerticalDivider()
                                Column(modifier = Modifier.weight(0.55f).fillMaxHeight()) {
                                    if (state.activeFile?.isEditableText == true) {
                                        WindowedMonospaceCodeEditor(
                                            content = state.activeContent,
                                            cursorOffset = state.cursorOffset,
                                            jumpToLine = state.jumpToLineRequest,
                                            onJumpConsumed = viewModel::consumeJumpRequest,
                                            onContentChanged = viewModel::onCodeEdited,
                                            onCursorMoved = viewModel::updateCursorOffset
                                        )
                                    } else {
                                        BinaryAssetPlaceholder(state.activeFile?.displayName.orEmpty())
                                    }
                                }
                                VerticalDivider()
                                Column(modifier = Modifier.weight(0.45f).fillMaxHeight()) {
                                    TabRow(selectedTabIndex = if (state.activePane == EditorPaneTab.CHECK) 1 else 0) {
                                        Tab(
                                            selected = state.activePane != EditorPaneTab.CHECK,
                                            onClick = { viewModel.setActivePane(EditorPaneTab.PREVIEW) },
                                            text = { Text("Live Preview") }
                                        )
                                        Tab(
                                            selected = state.activePane == EditorPaneTab.CHECK,
                                            onClick = { viewModel.setActivePane(EditorPaneTab.CHECK) },
                                            text = { Text("Check Book (${state.diagnostics.size})") }
                                        )
                                    }
                                    if (state.activePane == EditorPaneTab.CHECK) {
                                        CheckBookDiagnosticsPane(
                                            diagnostics = state.diagnostics,
                                            isBusy = state.isCheckingBook,
                                            onRunCheck = viewModel::runCheckBook,
                                            onJumpToDiagnostic = { diag ->
                                                state.files.firstOrNull { it.relativePath == diag.relativePath }?.let {
                                                    viewModel.selectFile(it, jumpToLine = diag.lineNumber)
                                                }
                                            },
                                            onApplyQuickFix = viewModel::applyQuickFix
                                        )
                                    } else {
                                        SandboxedEpubPreview(
                                            workspacePath = state.workspacePath,
                                            activeFileRel = state.activeFile?.relativePath,
                                            previewRevision = state.previewRevision
                                        )
                                    }
                                }
                            }
                        } else {
                            // Compact Phone Studio: Code / Live Preview / Check Book tabs
                            TabRow(selectedTabIndex = state.activePane.ordinal) {
                                EditorPaneTab.entries.forEach { tab ->
                                    Tab(
                                        selected = state.activePane == tab,
                                        onClick = { viewModel.setActivePane(tab) },
                                        text = {
                                            Text(
                                                if (tab == EditorPaneTab.CHECK && state.diagnostics.isNotEmpty()) {
                                                    "Check (${state.diagnostics.size})"
                                                } else tab.label
                                            )
                                        },
                                        modifier = Modifier.testTag("editor_tab_${tab.name.lowercase()}")
                                    )
                                }
                            }

                            when (state.activePane) {
                                EditorPaneTab.CODE -> {
                                    if (state.activeFile?.isEditableText == true) {
                                        WindowedMonospaceCodeEditor(
                                            content = state.activeContent,
                                            cursorOffset = state.cursorOffset,
                                            jumpToLine = state.jumpToLineRequest,
                                            onJumpConsumed = viewModel::consumeJumpRequest,
                                            onContentChanged = viewModel::onCodeEdited,
                                            onCursorMoved = viewModel::updateCursorOffset
                                        )
                                    } else {
                                        BinaryAssetPlaceholder(state.activeFile?.displayName.orEmpty())
                                    }
                                }

                                EditorPaneTab.PREVIEW -> {
                                    SandboxedEpubPreview(
                                        workspacePath = state.workspacePath,
                                        activeFileRel = state.activeFile?.relativePath,
                                        previewRevision = state.previewRevision
                                    )
                                }

                                EditorPaneTab.CHECK -> {
                                    CheckBookDiagnosticsPane(
                                        diagnostics = state.diagnostics,
                                        isBusy = state.isCheckingBook,
                                        onRunCheck = viewModel::runCheckBook,
                                        onJumpToDiagnostic = { diag ->
                                            state.files.firstOrNull { it.relativePath == diag.relativePath }?.let {
                                                viewModel.selectFile(it, jumpToLine = diag.lineNumber)
                                            }
                                        },
                                        onApplyQuickFix = viewModel::applyQuickFix
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (isWideStudio) {
                studioScaffold()
            } else {
                ModalNavigationDrawer(
                    drawerState = drawerState,
                    gesturesEnabled = drawerState.isOpen,
                    drawerContent = {
                        ModalDrawerSheet(modifier = Modifier.width(300.dp)) {
                            ArchiveFileTreePanel(
                                files = state.files,
                                opfRelativePath = state.opfRelativePath,
                                activeFileRel = state.activeFile?.relativePath,
                                dirtyFiles = state.dirtyFiles,
                                onSelectFile = { file ->
                                    viewModel.selectFile(file)
                                    scope.launch { drawerState.close() }
                                },
                                onImportAssets = { importAssetsLauncher.launch(arrayOf("*/*")) },
                                onSetAsCover = viewModel::setFileAsCover,
                                onRevokeCover = viewModel::revokeCoverRole,
                                onSetAsToc = viewModel::setFileAsToc,
                                onRevokeToc = viewModel::revokeTocRole,
                                onDeleteFile = viewModel::requestDeleteFile
                            )
                        }
                    },
                    content = studioScaffold
                )
            }
        }

        // Unsaved Changes Exit Guard Dialog
        if (state.showUnsavedExitDialog) {
            AlertDialog(
                onDismissRequest = viewModel::dismissExitDialog,
                title = { Text("Unsaved EPUB Changes") },
                text = {
                    Text("You have modified ${state.dirtyFiles.size} archive file(s). Save and repack before leaving the Editor Studio?")
                },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.dismissExitDialog()
                            viewModel.saveBook(onSaved = onExitEditor)
                        }
                    ) { Text("Save & Exit") }
                },
                dismissButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = viewModel::dismissExitDialog) { Text("Cancel") }
                        TextButton(
                            onClick = {
                                viewModel.dismissExitDialog()
                                onExitEditor()
                            }
                        ) { Text("Discard", color = MaterialTheme.colorScheme.error) }
                    }
                }
            )
        }

        // Save As Dialog: SAF Device Export OR Clone to New Library Book
        if (state.showSaveAsDialog) {
            SaveAsStudioDialog(
                defaultTitle = "${state.bookTitle} (Edited)",
                onDismiss = { viewModel.setSaveAsDialogVisible(false) },
                onExportToDevice = { customFilename ->
                    val safe = customFilename.trim().ifBlank { "edited_book" }
                        .let { if (it.endsWith(".epub", true)) it else "$it.epub" }
                    viewModel.setSaveAsDialogVisible(false)
                    exportSaveAsLauncher.launch(safe)
                },
                onCloneToLibrary = { cloneTitle ->
                    viewModel.cloneAsNewLibraryBook(cloneTitle)
                }
            )
        }

        // Duplicate Inline ToC confirmation dialog
        if (state.showReplaceInlineTocDialog) {
            AlertDialog(
                onDismissRequest = viewModel::dismissReplaceInlineTocDialog,
                title = { Text("Inline ToC Already Exists") },
                text = {
                    Text("This document already contains an inline Table of Contents (<nav class=\"inline-toc\">). Replace it with an updated chapter list?")
                },
                confirmButton = {
                    Button(onClick = { viewModel.insertInlineTocAtCursor(forceReplaceExisting = true) }) {
                        Text("Replace Existing ToC")
                    }
                },
                dismissButton = {
                    TextButton(onClick = viewModel::dismissReplaceInlineTocDialog) {
                        Text("Keep Existing")
                    }
                }
            )
        }

        // Delete Archive File confirmation dialog
        state.pendingDeleteFile?.let { fileToDelete ->
            AlertDialog(
                onDismissRequest = viewModel::dismissDeleteFileDialog,
                title = { Text("Delete File from EPUB?") },
                text = {
                    Text("Remove '${fileToDelete.displayName}' from the archive and strip its <manifest> and <spine> references in content.opf?")
                },
                confirmButton = {
                    Button(onClick = viewModel::confirmDeleteFile) {
                        Text("Delete File")
                    }
                },
                dismissButton = {
                    TextButton(onClick = viewModel::dismissDeleteFileDialog) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

@Composable
private fun EditorActionToolbar(
    activeFileGroup: EpubFileGroup?,
    canUndo: Boolean,
    onUndo: () -> Unit,
    onApplyCssToAll: () -> Unit,
    onInsertInlineToc: () -> Unit,
    onInsertTag: (String) -> Unit,
    onCheckBook: () -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            item {
                AssistChip(
                    onClick = onUndo,
                    enabled = canUndo,
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Undo") },
                    modifier = Modifier.testTag("editor_undo_chip")
                )
            }
            if (activeFileGroup == EpubFileGroup.STYLES) {
                item {
                    AssistChip(
                        onClick = onApplyCssToAll,
                        leadingIcon = { Icon(Icons.Default.Style, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text("Apply CSS to All Chapters") },
                        modifier = Modifier.testTag("apply_css_all_chapters_chip")
                    )
                }
                item {
                    AssistChip(onClick = { onInsertTag("\n.custom-note {\n  margin: 1em 0;\n  font-style: italic;\n}\n") }, label = { Text("+ .class") })
                }
            } else if (activeFileGroup == EpubFileGroup.TEXT || activeFileGroup == EpubFileGroup.NAVIGATION) {
                item {
                    AssistChip(
                        onClick = onInsertInlineToc,
                        leadingIcon = { Icon(Icons.Default.Toc, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text("Insert Inline ToC") },
                        modifier = Modifier.testTag("insert_inline_toc_chip")
                    )
                }
                item { AssistChip(onClick = { onInsertTag("<p></p>") }, label = { Text("<p>") }) }
                item { AssistChip(onClick = { onInsertTag("<h2></h2>") }, label = { Text("<h2>") }) }
                item { AssistChip(onClick = { onInsertTag("<em></em>") }, label = { Text("<em>") }) }
                item { AssistChip(onClick = { onInsertTag("<blockquote><p></p></blockquote>") }, label = { Text("<blockquote>") }) }
            }
            item {
                AssistChip(
                    onClick = onCheckBook,
                    leadingIcon = { Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Check Book") },
                    modifier = Modifier.testTag("editor_check_book_chip")
                )
            }
        }
    }
}

@Composable
private fun BinaryAssetPlaceholder(fileName: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "Binary asset '$fileName' is managed inside the EPUB archive. Use the File Tree menu (⋮) to set images as Cover or import additional assets.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SaveAsStudioDialog(
    defaultTitle: String,
    onDismiss: () -> Unit,
    onExportToDevice: (String) -> Unit,
    onCloneToLibrary: (String) -> Unit
) {
    var nameInput by remember { mutableStateOf(defaultTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save As") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Export a spec-compliant .epub to device storage via Android Storage Access Framework, or clone this workspace into a new book in your library.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("Filename or Cloned Book Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { onExportToDevice(nameInput) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("save_as_export_button")
                ) {
                    Text("Export .epub to Device Storage")
                }
                OutlinedButton(
                    onClick = { onCloneToLibrary(nameInput) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("save_as_clone_button")
                ) {
                    Text("Clone as New Library Book")
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
