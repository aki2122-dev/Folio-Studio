package com.example.ui.screens

import android.annotation.SuppressLint
import android.view.GestureDetector
import android.view.MotionEvent
import android.webkit.WebView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.ReaderBookmark
import com.example.data.local.ReaderFontFamily
import com.example.data.local.ReaderTextAlign
import com.example.data.local.ReaderTheme
import com.example.data.local.ReaderTypographySettings
import com.example.engine.epub.ReaderChapter
import com.example.engine.epub.WorkspaceWebViewHelper
import com.example.ui.viewmodel.EpubReaderViewModel
import com.example.ui.viewmodel.ReaderSearchHit
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * BookFlow-inspired Distraction-Free EPUB Reader:
 * - 5 curated reading themes (Paper, Sepia, Forest, Slate, Midnight)
 * - Live typography controls (font family, size, line height, margins, alignment)
 * - Sandboxed offline WebView rendering EPUB images, SVG covers, and stylesheets cleanly
 * - Table of Contents, Bookmarks, Full-Book Search, and 1-tap transition to Editor Studio
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EpubReaderScreen(
    bookId: String,
    viewModel: EpubReaderViewModel,
    onExitReader: () -> Unit,
    onOpenInEditor: (String) -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var showChrome by remember { mutableStateOf(true) }
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var showContentsSheet by remember { mutableStateOf(false) }

    LaunchedEffect(bookId) {
        viewModel.openBook(bookId)
    }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    val theme = state.settings.theme
    val pageBgColor = Color(theme.surfaceColorValue)
    val pageFgColor = Color(theme.onSurfaceColorValue)
    val accentColor = Color(theme.accentColorValue)

    Scaffold(
        containerColor = pageBgColor,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(pageBgColor)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                AnimatedVisibility(
                    visible = showChrome,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = pageBgColor.copy(alpha = 0.96f),
                            titleContentColor = pageFgColor,
                            navigationIconContentColor = pageFgColor,
                            actionIconContentColor = pageFgColor
                        ),
                        navigationIcon = {
                            IconButton(
                                onClick = onExitReader,
                                modifier = Modifier.testTag("reader_back_button")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close reader")
                            }
                        },
                        title = {
                            Column {
                                Text(
                                    text = state.bookTitle.ifBlank { "Reader" },
                                    style = MaterialTheme.typography.titleMedium,
                                    color = pageFgColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = state.currentChapter?.title ?: state.authorsDisplay,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = pageFgColor.copy(alpha = 0.72f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        actions = {
                            IconButton(
                                onClick = { viewModel.toggleCurrentBookmark() },
                                enabled = state.currentChapter != null,
                                modifier = Modifier.testTag("reader_bookmark_button")
                            ) {
                                Icon(
                                    imageVector = if (state.isCurrentChapterBookmarked) {
                                        Icons.Filled.Bookmark
                                    } else {
                                        Icons.Outlined.BookmarkBorder
                                    },
                                    contentDescription = "Toggle bookmark",
                                    tint = if (state.isCurrentChapterBookmarked) accentColor else pageFgColor
                                )
                            }
                            IconButton(
                                onClick = { showContentsSheet = true },
                                enabled = state.chapters.isNotEmpty(),
                                modifier = Modifier.testTag("reader_contents_button")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Chapters, bookmarks, and search")
                            }
                            IconButton(
                                onClick = { showAppearanceSheet = true },
                                modifier = Modifier.testTag("reader_appearance_button")
                            ) {
                                Icon(Icons.Default.FormatSize, contentDescription = "Theme and typography settings")
                            }
                            IconButton(
                                onClick = { showChrome = false },
                                modifier = Modifier.testTag("reader_immerse_button")
                            ) {
                                Icon(Icons.Default.Fullscreen, contentDescription = "Hide reader controls")
                            }
                            IconButton(
                                onClick = { onOpenInEditor(bookId) },
                                modifier = Modifier.testTag("reader_open_editor_button")
                            ) {
                                Icon(Icons.Default.Code, contentDescription = "Open in EPUB Editor Studio")
                            }
                        }
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(
                            if (!showChrome) {
                                Modifier
                                    .statusBarsPadding()
                                    .navigationBarsPadding()
                            } else {
                                Modifier
                            }
                        )
                ) {
                    when {
                        state.isLoading -> {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = accentColor)
                            }
                        }

                        state.errorMessage != null -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(28.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = state.errorMessage.orEmpty(),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = pageFgColor
                                )
                                Spacer(Modifier.height(16.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    OutlinedButton(onClick = onExitReader) { Text("Back") }
                                    Button(onClick = { onOpenInEditor(bookId) }) { Text("Open in Editor") }
                                }
                            }
                        }

                        state.currentChapter != null && state.workspacePath.isNotBlank() -> {
                            val currentChapter = state.currentChapter!!
                            val injectedCss = remember(state.settings) {
                                viewModel.buildInjectedReaderCss(state.settings)
                            }
                            ReaderWebViewPane(
                                workspacePath = state.workspacePath,
                                chapterRelativePath = currentChapter.relativePath,
                                revision = state.previewRevision,
                                backgroundHex = theme.bgHex,
                                injectedCss = injectedCss,
                                onToggleChrome = { showChrome = !showChrome },
                                onInternalLinkClicked = viewModel::goToRelativePath,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("reader_webview")
                            )
                        }
                    }

                    if (!showChrome) {
                        SmallFloatingActionButton(
                            onClick = { showChrome = true },
                            containerColor = pageBgColor.copy(alpha = 0.88f),
                            contentColor = pageFgColor,
                            shape = CircleShape,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(16.dp)
                                .testTag("reader_show_controls_fab")
                        ) {
                            Icon(
                                imageVector = Icons.Default.FullscreenExit,
                                contentDescription = "Show reader controls"
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = showChrome && state.chapters.isNotEmpty(),
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Surface(
                        color = pageBgColor.copy(alpha = 0.96f),
                        tonalElevation = 2.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            HorizontalDivider(color = pageFgColor.copy(alpha = 0.12f))
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                IconButton(
                                    onClick = { viewModel.previousChapter() },
                                    enabled = state.currentChapterIndex > 0,
                                    modifier = Modifier.testTag("reader_prev_chapter_button")
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                        contentDescription = "Previous chapter",
                                        tint = if (state.currentChapterIndex > 0) pageFgColor else pageFgColor.copy(alpha = 0.3f)
                                    )
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    if (state.chapters.size > 1) {
                                        Slider(
                                            value = state.currentChapterIndex.toFloat(),
                                            onValueChange = { viewModel.goToChapter(it.roundToInt()) },
                                            valueRange = 0f..state.chapters.lastIndex.toFloat(),
                                            steps = (state.chapters.size - 2).coerceAtLeast(0),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    } else {
                                        LinearProgressIndicator(
                                            progress = { 1f },
                                            color = accentColor,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 10.dp)
                                        )
                                    }
                                    val words = state.currentChapter?.wordCount ?: 0
                                    val minutes = (words / 220).coerceAtLeast(1)
                                    val pct = (state.progressFraction * 100f).roundToInt()
                                    Text(
                                        text = "Ch ${state.currentChapterIndex + 1} / ${state.chapters.size} · $pct% · ~$minutes min",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = pageFgColor.copy(alpha = 0.78f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                IconButton(
                                    onClick = { viewModel.nextChapter() },
                                    enabled = state.currentChapterIndex < state.chapters.lastIndex,
                                    modifier = Modifier.testTag("reader_next_chapter_button")
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = "Next chapter",
                                        tint = if (state.currentChapterIndex < state.chapters.lastIndex) pageFgColor else pageFgColor.copy(alpha = 0.3f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAppearanceSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showAppearanceSheet = false },
            sheetState = sheetState
        ) {
            ReaderAppearanceSheetContent(
                settings = state.settings,
                onSelectTheme = viewModel::setTheme,
                onSelectFont = viewModel::setFontFamily,
                onFontSizeChanged = viewModel::setFontSizeSp,
                onLineHeightChanged = viewModel::setLineHeight,
                onMarginChanged = viewModel::setHorizontalMarginDp,
                onAlignChanged = viewModel::setTextAlign
            )
        }
    }

    if (showContentsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showContentsSheet = false },
            sheetState = sheetState
        ) {
            ReaderContentsSheetContent(
                chapters = state.chapters,
                currentChapterIndex = state.currentChapterIndex,
                bookmarks = state.bookmarks,
                searchQuery = state.searchQuery,
                searchResults = state.searchResults,
                isSearching = state.isSearching,
                onSelectChapter = { idx ->
                    viewModel.goToChapter(idx)
                    showContentsSheet = false
                },
                onRemoveBookmark = viewModel::removeBookmark,
                onSearchQueryChanged = viewModel::searchInBook
            )
        }
    }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun ReaderWebViewPane(
    workspacePath: String,
    chapterRelativePath: String,
    revision: Int,
    backgroundHex: String,
    injectedCss: String,
    onToggleChrome: () -> Unit,
    onInternalLinkClicked: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val cssRef = remember { AtomicReference(injectedCss) }
    cssRef.set(injectedCss)

    val latestToggle by rememberUpdatedState(onToggleChrome)
    val latestLinkClick by rememberUpdatedState(onInternalLinkClicked)

    key(workspacePath) {
        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                val workspaceDir = File(workspacePath)
                WebView(ctx).apply {
                    isVerticalScrollBarEnabled = true
                    isHorizontalScrollBarEnabled = false
                    setBackgroundColor(android.graphics.Color.parseColor(backgroundHex))
                    WorkspaceWebViewHelper.configureAndAttachClient(
                        webView = this,
                        workspaceDir = workspaceDir,
                        injectedCssProvider = { cssRef.get() },
                        onInternalLinkClicked = { rel -> latestLinkClick(rel) }
                    )

                    val detector = GestureDetector(
                        ctx,
                        object : GestureDetector.SimpleOnGestureListener() {
                            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                                latestToggle()
                                return false
                            }
                        }
                    )
                    setOnTouchListener { _, event ->
                        detector.onTouchEvent(event)
                        false
                    }
                }
            },
            update = { webView ->
                webView.setBackgroundColor(android.graphics.Color.parseColor(backgroundHex))
                val targetUrl = WorkspaceWebViewHelper.buildVirtualUrl(chapterRelativePath, revision)
                if (webView.tag != targetUrl) {
                    webView.tag = targetUrl
                    webView.loadUrl(targetUrl)
                }
            }
        )
    }
}

@Composable
private fun ReaderAppearanceSheetContent(
    settings: ReaderTypographySettings,
    onSelectTheme: (ReaderTheme) -> Unit,
    onSelectFont: (ReaderFontFamily) -> Unit,
    onFontSizeChanged: (Int) -> Unit,
    onLineHeightChanged: (Float) -> Unit,
    onMarginChanged: (Int) -> Unit,
    onAlignChanged: (ReaderTextAlign) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Reading Appearance", style = MaterialTheme.typography.titleLarge)

        Text("Theme", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(ReaderTheme.entries) { theme ->
                val selected = theme == settings.theme
                Surface(
                    onClick = { onSelectTheme(theme) },
                    shape = RoundedCornerShape(14.dp),
                    color = Color(theme.surfaceColorValue),
                    border = BorderStroke(
                        width = if (selected) 2.5.dp else 1.dp,
                        color = if (selected) Color(theme.accentColorValue) else MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier
                        .width(74.dp)
                        .testTag("reader_theme_${theme.name.lowercase()}")
                ) {
                    Column(
                        modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Aa",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color(theme.onSurfaceColorValue)
                        )
                        Text(
                            text = theme.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(theme.onSurfaceColorValue).copy(alpha = 0.85f),
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Text("Typeface", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(ReaderFontFamily.entries) { font ->
                FilterChip(
                    selected = font == settings.fontFamily,
                    onClick = { onSelectFont(font) },
                    label = { Text(font.label) },
                    modifier = Modifier.testTag("reader_font_${font.name.lowercase()}")
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Font Size (${settings.fontSizeSp} pt)", style = MaterialTheme.typography.labelLarge)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconButton(
                    onClick = { onFontSizeChanged(settings.fontSizeSp - 1) },
                    enabled = settings.fontSizeSp > 13
                ) {
                    Icon(Icons.Default.Remove, contentDescription = "Decrease font size")
                }
                IconButton(
                    onClick = { onFontSizeChanged(settings.fontSizeSp + 1) },
                    enabled = settings.fontSizeSp < 30
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Increase font size")
                }
            }
        }
        Slider(
            value = settings.fontSizeSp.toFloat(),
            onValueChange = { onFontSizeChanged(it.roundToInt()) },
            valueRange = 13f..30f
        )

        Text(
            text = "Line Spacing (${String.format("%.1f", settings.lineHeight)}×)",
            style = MaterialTheme.typography.labelLarge
        )
        Slider(
            value = settings.lineHeight,
            onValueChange = { onLineHeightChanged((it * 10f).roundToInt() / 10f) },
            valueRange = 1.2f..2.2f
        )

        Text(
            text = "Page Margins (${settings.horizontalMarginDp} px)",
            style = MaterialTheme.typography.labelLarge
        )
        Slider(
            value = settings.horizontalMarginDp.toFloat(),
            onValueChange = { onMarginChanged(it.roundToInt()) },
            valueRange = 8f..44f
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Alignment", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            ReaderTextAlign.entries.forEach { align ->
                FilterChip(
                    selected = align == settings.textAlign,
                    onClick = { onAlignChanged(align) },
                    label = { Text(align.label) }
                )
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ReaderContentsSheetContent(
    chapters: List<ReaderChapter>,
    currentChapterIndex: Int,
    bookmarks: List<ReaderBookmark>,
    searchQuery: String,
    searchResults: List<ReaderSearchHit>,
    isSearching: Boolean,
    onSelectChapter: (Int) -> Unit,
    onRemoveBookmark: (Int) -> Unit,
    onSearchQueryChanged: (String) -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.82f)
    ) {
        TabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text("Chapters (${chapters.size})") }
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text("Bookmarks (${bookmarks.size})") }
            )
            Tab(
                selected = selectedTab == 2,
                onClick = { selectedTab = 2 },
                text = { Text("Search") }
            )
        }

        when (selectedTab) {
            0 -> {
                val listState = rememberLazyListState(
                    initialFirstVisibleItemIndex = (currentChapterIndex - 2).coerceAtLeast(0)
                )
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(chapters, key = { it.relativePath }) { chapter ->
                        val isCurrent = chapter.index == currentChapterIndex
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isCurrent) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectChapter(chapter.index) }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = chapter.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${chapter.wordCount} words · ~${(chapter.wordCount / 220).coerceAtLeast(1)} min",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isCurrent) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "Reading",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            1 -> {
                if (bookmarks.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No bookmarks yet. Tap the bookmark icon in the reader bar to save your spot.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(bookmarks, key = { it.chapterIndex }) { bm ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectChapter(bm.chapterIndex) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Filled.Bookmark,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = bm.chapterTitle,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            text = "Chapter ${bm.chapterIndex + 1}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { onRemoveBookmark(bm.chapterIndex) }) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = "Remove bookmark",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = onSearchQueryChanged,
                        placeholder = { Text("Search inside book text (min 2 chars)…") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { onSearchQueryChanged("") }) {
                                    Icon(Icons.Default.Clear, contentDescription = "Clear search")
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (isSearching) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    if (searchResults.isEmpty() && searchQuery.trim().length >= 2 && !isSearching) {
                        Text(
                            text = "No matches found in spine chapters.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(searchResults, key = { "${it.chapterIndex}_${it.snippet.hashCode()}" }) { hit ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectChapter(hit.chapterIndex) }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "Ch ${hit.chapterIndex + 1} · ${hit.chapterTitle}",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = hit.snippet,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
