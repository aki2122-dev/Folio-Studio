package com.example.ui.screens

import android.annotation.SuppressLint
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.FontDownload
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Style
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.engine.epub.BookDiagnostic
import com.example.engine.epub.DiagnosticSeverity
import com.example.engine.epub.EpubArchiveFile
import com.example.engine.epub.EpubFileGroup
import com.example.engine.epub.FindMode
import com.example.engine.epub.FindScope
import com.example.engine.epub.QuickFixKind
import com.example.engine.epub.SearchMatchSnippet
import com.example.engine.epub.WorkspaceWebViewHelper
import com.example.ui.theme.JetBrainsMonoFontFamily
import java.io.File

/**
 * Windowed/lazy monospace editor built to handle >50 KB XHTML chapters smoothly:
 * Splits large chapters into 120-line editable pages with instant line numbers and page jumps,
 * while smaller chapters edit inline directly with cursor tracking.
 */
@Composable
fun WindowedMonospaceCodeEditor(
    content: String,
    cursorOffset: Int,
    jumpToLine: Int?,
    onJumpConsumed: () -> Unit,
    onContentChanged: (newText: String, newCursorOffset: Int) -> Unit,
    onCursorMoved: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val lines = remember(content) { content.split("\n") }
    val linesPerWindow = 140
    val totalPages = ((lines.size - 1).coerceAtLeast(0) / linesPerWindow) + 1
    var activePage by remember { mutableIntStateOf(0) }

    LaunchedEffect(jumpToLine, totalPages) {
        if (jumpToLine != null && jumpToLine > 0) {
            activePage = ((jumpToLine - 1) / linesPerWindow).coerceIn(0, totalPages - 1)
            onJumpConsumed()
        }
    }

    val safePage = activePage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
    val startLineIdx = safePage * linesPerWindow
    val endLineIdx = ((safePage + 1) * linesPerWindow).coerceAtMost(lines.size)

    val windowPrefixCharCount = remember(lines, startLineIdx) {
        if (startLineIdx == 0) 0
        else lines.subList(0, startLineIdx).sumOf { it.length + 1 }
    }
    val windowText = remember(lines, startLineIdx, endLineIdx) {
        lines.subList(startLineIdx, endLineIdx).joinToString("\n")
    }

    var tfv by remember(safePage, windowText) {
        val localCursor = (cursorOffset - windowPrefixCharCount).coerceIn(0, windowText.length)
        mutableStateOf(TextFieldValue(text = windowText, selection = TextRange(localCursor)))
    }

    val listState = rememberLazyListState()

    Column(modifier = modifier.fillMaxSize()) {
        if (totalPages > 1) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Lines ${startLineIdx + 1}–$endLineIdx / ${lines.size} (${(content.length / 1024).coerceAtLeast(1)} KB)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        IconButton(
                            onClick = { if (safePage > 0) activePage = safePage - 1 },
                            enabled = safePage > 0,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                contentDescription = "Previous page"
                            )
                        }
                        Text(
                            text = "${safePage + 1}/$totalPages",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false
                        )
                        IconButton(
                            onClick = { if (safePage < totalPages - 1) activePage = safePage + 1 },
                            enabled = safePage < totalPages - 1,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = "Next page"
                            )
                        }
                    }
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceContainerLowest),
            contentPadding = PaddingValues(vertical = 10.dp)
        ) {
            item(key = "code_window_$safePage") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                ) {
                    // Line number gutter
                    Column(
                        modifier = Modifier
                            .width(42.dp)
                            .padding(end = 8.dp),
                        horizontalAlignment = Alignment.End
                    ) {
                        val visibleLineCount = tfv.text.count { it == '\n' } + 1
                        for (i in 0 until visibleLineCount) {
                            Text(
                                text = "${startLineIdx + i + 1}",
                                style = TextStyle(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 12.sp,
                                    lineHeight = 20.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                )
                            )
                        }
                    }

                    BasicTextField(
                        value = tfv,
                        onValueChange = { updated ->
                            tfv = updated
                            val absCursor = windowPrefixCharCount + updated.selection.start
                            if (updated.text != windowText) {
                                val rebuilt = buildString {
                                    if (startLineIdx > 0) {
                                        append(lines.subList(0, startLineIdx).joinToString("\n"))
                                        append("\n")
                                    }
                                    append(updated.text)
                                    if (endLineIdx < lines.size) {
                                        append("\n")
                                        append(lines.subList(endLineIdx, lines.size).joinToString("\n"))
                                    }
                                }
                                onContentChanged(rebuilt, absCursor)
                            } else {
                                onCursorMoved(absCursor)
                            }
                        },
                        textStyle = TextStyle(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("epub_code_editor_input")
                    )
                }
            }
        }
    }
}

/**
 * Sandboxed WebView live preview using WorkspaceWebViewHelper mapped strictly
 * to workspaces/{bookId}/. JavaScript and raw file:// access are explicitly disabled,
 * while local EPUB images, SVG wrappers, fonts, and CSS render reliably.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SandboxedEpubPreview(
    workspacePath: String,
    activeFileRel: String?,
    previewRevision: Int,
    modifier: Modifier = Modifier
) {
    val workspaceDir = remember(workspacePath) { File(workspacePath) }
    val previewTarget = remember(activeFileRel) {
        if (activeFileRel != null &&
            (activeFileRel.endsWith(".xhtml", true) || activeFileRel.endsWith(".html", true) || activeFileRel.endsWith(".htm", true))
        ) activeFileRel else null
    }

    if (previewTarget == null || !workspaceDir.exists()) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "Select an XHTML chapter or nav.xhtml file in the archive tree to render a sandboxed live preview.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    val virtualUrl = WorkspaceWebViewHelper.buildVirtualUrl(previewTarget, previewRevision)

    key(workspacePath) {
        AndroidView(
            modifier = modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    WorkspaceWebViewHelper.configureAndAttachClient(
                        webView = this,
                        workspaceDir = workspaceDir,
                        injectedCssProvider = {
                            "img, svg { max-width: 100%; height: auto; } body { padding: 14px; line-height: 1.55; }"
                        }
                    )
                    tag = virtualUrl
                    loadUrl(virtualUrl)
                }
            },
            update = { webView ->
                if (webView.tag != virtualUrl) {
                    webView.tag = virtualUrl
                    webView.loadUrl(virtualUrl)
                }
            }
        )
    }
}

@Composable
fun ArchiveFileTreePanel(
    files: List<EpubArchiveFile>,
    opfRelativePath: String,
    activeFileRel: String?,
    dirtyFiles: Set<String>,
    onSelectFile: (EpubArchiveFile) -> Unit,
    onImportAssets: () -> Unit,
    onSetAsCover: (EpubArchiveFile) -> Unit,
    onRevokeCover: () -> Unit,
    onSetAsToc: (EpubArchiveFile) -> Unit,
    onRevokeToc: (EpubArchiveFile) -> Unit,
    onDeleteFile: (EpubArchiveFile) -> Unit,
    modifier: Modifier = Modifier
) {
    val grouped = remember(files) { files.groupBy { it.group } }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Archive Files", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(
                onClick = onImportAssets,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.testTag("import_editor_assets_button")
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Import Asset")
            }
        }
        HorizontalDivider()

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            EpubFileGroup.entries.forEach { group ->
                val list = grouped[group].orEmpty()
                if (list.isNotEmpty()) {
                    item(key = "header_${group.name}") {
                        Text(
                            text = "${group.label} (${list.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                    items(list, key = { it.relativePath }) { file ->
                        ArchiveFileRow(
                            file = file,
                            isOpfPackage = file.relativePath.equals(opfRelativePath, ignoreCase = true),
                            isSelected = file.relativePath == activeFileRel,
                            isDirty = file.relativePath in dirtyFiles,
                            onSelect = { onSelectFile(file) },
                            onSetAsCover = { onSetAsCover(file) },
                            onRevokeCover = onRevokeCover,
                            onSetAsToc = { onSetAsToc(file) },
                            onRevokeToc = { onRevokeToc(file) },
                            onDelete = { onDeleteFile(file) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchiveFileRow(
    file: EpubArchiveFile,
    isOpfPackage: Boolean,
    isSelected: Boolean,
    isDirty: Boolean,
    onSelect: () -> Unit,
    onSetAsCover: () -> Unit,
    onRevokeCover: () -> Unit,
    onSetAsToc: () -> Unit,
    onRevokeToc: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val canSetCover = file.group == EpubFileGroup.IMAGES
    val canSetToc = file.relativePath.endsWith(".xhtml", true) ||
        file.relativePath.endsWith(".html", true) ||
        file.relativePath.endsWith(".ncx", true)
    val canDelete = !isOpfPackage

    val icon = when (file.group) {
        EpubFileGroup.TEXT -> Icons.Default.Description
        EpubFileGroup.STYLES -> Icons.Default.Style
        EpubFileGroup.FONTS -> Icons.Default.FontDownload
        EpubFileGroup.IMAGES -> Icons.Default.Image
        EpubFileGroup.NAVIGATION -> Icons.AutoMirrored.Filled.FormatListBulleted
        EpubFileGroup.METADATA -> Icons.Default.Code
        EpubFileGroup.OTHER -> Icons.Default.Description
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.surface
            )
            .clickable(onClick = onSelect)
            .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (isDirty) "${file.displayName} •" else file.displayName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isSelected || isDirty) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = (file.sizeBytes / 1024.0).let { if (it < 1) "${file.sizeBytes} B" else "%.1f KB".format(it) },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (file.isCoverImage) {
                    Text("COVER", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
                if (file.isActiveToc) {
                    Text("ACTIVE TOC", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                }
            }
        }
        if (canSetCover || canSetToc || canDelete) {
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "File context actions", modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    if (canSetCover) {
                        if (file.isCoverImage) {
                            DropdownMenuItem(
                                text = { Text("Revoke Cover Role") },
                                onClick = {
                                    menuExpanded = false
                                    onRevokeCover()
                                }
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("Set as Cover (EPUB 2 & 3)") },
                                onClick = {
                                    menuExpanded = false
                                    onSetAsCover()
                                }
                            )
                        }
                    }
                    if (canSetToc) {
                        if (file.isActiveToc) {
                            DropdownMenuItem(
                                text = { Text("Revoke Table of Contents Role") },
                                onClick = {
                                    menuExpanded = false
                                    onRevokeToc()
                                }
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("Set as Table of Contents") },
                                onClick = {
                                    menuExpanded = false
                                    onSetAsToc()
                                }
                            )
                        }
                    }
                    if (canDelete) {
                        DropdownMenuItem(
                            text = { Text("Delete File from EPUB", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun CalibreFindReplaceBar(
    findQuery: String,
    replaceQuery: String,
    mode: FindMode,
    scope: FindScope,
    caseSensitive: Boolean,
    matches: List<SearchMatchSnippet>,
    onUpdateParams: (String, String, FindMode, FindScope, Boolean) -> Unit,
    onReplaceAll: () -> Unit,
    onJumpToMatch: (SearchMatchSnippet) -> Unit,
    onClose: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = findQuery,
                    onValueChange = { onUpdateParams(it, replaceQuery, mode, scope, caseSensitive) },
                    placeholder = { Text("Find…") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_find_input")
                )
                OutlinedTextField(
                    value = replaceQuery,
                    onValueChange = { onUpdateParams(findQuery, it, mode, scope, caseSensitive) },
                    placeholder = { Text("Replace…") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_replace_input")
                )
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close Find and Replace")
                }
            }

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(FindMode.entries) { m ->
                    FilterChip(
                        selected = mode == m,
                        onClick = { onUpdateParams(findQuery, replaceQuery, m, scope, caseSensitive) },
                        label = { Text(m.label) }
                    )
                }
                item {
                    FilterChip(
                        selected = caseSensitive,
                        onClick = { onUpdateParams(findQuery, replaceQuery, mode, scope, !caseSensitive) },
                        label = { Text("Aa") }
                    )
                }
                items(FindScope.entries) { s ->
                    FilterChip(
                        selected = scope == s,
                        onClick = { onUpdateParams(findQuery, replaceQuery, mode, s, caseSensitive) },
                        label = { Text(s.label) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (findQuery.isBlank()) "Enter pattern to search"
                    else "${matches.size} match(es) in ${scope.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onReplaceAll,
                    enabled = findQuery.isNotEmpty() && matches.isNotEmpty(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("editor_replace_all_button")
                ) {
                    Icon(Icons.Default.FindReplace, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Replace All")
                }
            }

            if (matches.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(matches.take(15)) { m ->
                        Surface(
                            onClick = { onJumpToMatch(m) },
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                                Text(
                                    text = "${m.relativePath.substringAfterLast('/')} : L${m.lineNumber}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = m.snippet,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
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

@Composable
fun CheckBookDiagnosticsPane(
    diagnostics: List<BookDiagnostic>,
    isBusy: Boolean = false,
    onRunCheck: () -> Unit,
    onJumpToDiagnostic: (BookDiagnostic) -> Unit,
    onApplyQuickFix: (BookDiagnostic) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (isBusy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Check Book (${diagnostics.size})",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = onRunCheck,
                enabled = !isBusy,
                modifier = Modifier.testTag("run_check_book_button")
            ) {
                Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Run Check")
            }
        }

        if (diagnostics.isEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                    Column {
                        Text("All Checks Passed", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "XML well-formedness, OPF manifest/spine, internal links, alt attributes, and CSS selectors look clean.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(diagnostics, key = { it.id }) { diag ->
                    val icon = when (diag.severity) {
                        DiagnosticSeverity.ERROR -> Icons.Default.Error
                        DiagnosticSeverity.WARNING -> Icons.Default.Warning
                        DiagnosticSeverity.INFO -> Icons.Default.Info
                    }
                    val tint = when (diag.severity) {
                        DiagnosticSeverity.ERROR -> MaterialTheme.colorScheme.error
                        DiagnosticSeverity.WARNING -> MaterialTheme.colorScheme.tertiary
                        DiagnosticSeverity.INFO -> MaterialTheme.colorScheme.secondary
                    }
                    Card(
                        onClick = { onJumpToDiagnostic(diag) },
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(icon, contentDescription = diag.severity.name, tint = tint, modifier = Modifier.size(18.dp))
                                Text(diag.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                Text(
                                    text = buildString {
                                        append(diag.relativePath.substringAfterLast('/'))
                                        if (diag.lineNumber != null) append(":L${diag.lineNumber}")
                                        if (diag.columnNumber != null) append(":C${diag.columnNumber}")
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Text(diag.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (diag.quickFixKind != QuickFixKind.NONE) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    TextButton(
                                        onClick = { onApplyQuickFix(diag) },
                                        enabled = !isBusy
                                    ) {
                                        Text("Apply Quick Fix")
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
