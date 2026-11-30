package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.data.model.BookItem
import com.example.data.model.MetadataCandidate
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BookDetailPane(
    book: BookItem,
    isSearchingMetadata: Boolean,
    metadataCandidates: List<MetadataCandidate>,
    onClose: (() -> Unit)?,
    onOpenInReader: (String) -> Unit,
    onOpenInEditor: (String) -> Unit,
    onSaveMetadata: (BookItem) -> Unit,
    onFetchMetadata: (BookItem) -> Unit,
    onApplyCandidate: (BookItem, MetadataCandidate, Boolean, Boolean, Boolean, Boolean, Boolean) -> Unit,
    onDismissCandidates: () -> Unit,
    onReplaceCoverUri: (BookItem, android.net.Uri) -> Unit,
    onLinkLocalEpub: (String, android.net.Uri) -> Unit,
    onDownloadViaOpds: (BookItem) -> Unit,
    onRollbackSnapshot: (BookItem) -> Unit,
    onExportBook: (String, android.net.Uri) -> Unit,
    onDeleteBook: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var editingMetadata by remember(book.id) { mutableStateOf(false) }
    var titleInput by remember(book.id, book.title) { mutableStateOf(book.title) }
    var authorsInput by remember(book.id, book.authors) { mutableStateOf(book.authors.joinToString(", ")) }
    var seriesInput by remember(book.id, book.series) { mutableStateOf(book.series) }
    var isbnInput by remember(book.id, book.isbn) { mutableStateOf(book.isbn) }
    var publisherInput by remember(book.id, book.publisher) { mutableStateOf(book.publisher) }
    var shelfInput by remember(book.id, book.shelf) { mutableStateOf(book.shelf) }
    var tagsInput by remember(book.id, book.tags) { mutableStateOf(book.tags.joinToString(", ")) }
    var descInput by remember(book.id, book.description) { mutableStateOf(book.description) }
    var ratingInput by remember(book.id, book.rating) { mutableIntStateOf(book.rating) }
    var showDeleteConfirm by remember(book.id) { mutableStateOf(false) }

    // Zero-permission Android Photo Picker for cover replacement
    val coverPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onReplaceCoverUri(book, uri)
    }

    // Zero-permission SAF picker for linking a local .epub to a Cloud Record
    val linkEpubLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onLinkLocalEpub(book.id, uri)
    }

    // Zero-permission SAF export for repacked .epub
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/epub+zip")
    ) { uri ->
        if (uri != null) onExportBook(book.id, uri)
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Top bar of detail pane
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Book Inspector",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(
                        onClick = { editingMetadata = !editingMetadata },
                        modifier = Modifier.testTag("toggle_edit_metadata_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "Edit metadata"
                        )
                    }
                    IconButton(
                        onClick = { showDeleteConfirm = true },
                        modifier = Modifier.testTag("delete_book_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Delete book",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                    if (onClose != null) {
                        IconButton(onClick = onClose) {
                            Icon(Icons.Default.Close, contentDescription = "Close details")
                        }
                    }
                }
            }

            // Cover + core info header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .width(104.dp)
                        .height(152.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                        .clickable {
                            coverPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                        .testTag("book_detail_cover")
                ) {
                    BookCoverArtwork(book = book, modifier = Modifier.fillMaxSize())
                    Surface(
                        color = Color.Black.copy(alpha = 0.56f),
                        shape = RoundedCornerShape(topStart = 8.dp),
                        modifier = Modifier.align(Alignment.BottomEnd)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Image,
                            contentDescription = "Change cover image",
                            tint = Color.White,
                            modifier = Modifier
                                .padding(5.dp)
                                .size(16.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = book.title,
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = book.authorsDisplay,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (book.series.isNotBlank()) {
                        Text(
                            text = if (book.seriesIndex != null) "${book.series} #${book.seriesIndex}" else book.series,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // Interactive star rating
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        for (star in 1..5) {
                            IconButton(
                                onClick = {
                                    ratingInput = if (ratingInput == star) 0 else star
                                    onSaveMetadata(book.copy(rating = ratingInput))
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = if (star <= book.rating) Icons.Filled.Star else Icons.Outlined.StarBorder,
                                    contentDescription = "Rate $star stars",
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        StatusBadgeChip(
                            text = if (book.isCloudOnly) "Cloud Record" else "Local EPUB",
                            containerColor = if (book.isCloudOnly) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            }
                        )
                        StatusBadgeChip(
                            text = "${book.chapterCount} ch · ${book.wordCount} words",
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        )
                    }
                    if (book.readingProgress > 0.0) {
                        val pct = (book.readingProgress * 100).toInt().coerceIn(1, 100)
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = "Reading progress · $pct%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { book.readingProgress.toFloat().coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            // Cloud-Only Record banner with Link Local EPUB / Download via OPDS
            if (book.isCloudOnly) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f)
                    ),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Cloud,
                                contentDescription = "Cloud Record",
                                tint = MaterialTheme.colorScheme.tertiary
                            )
                            Text(
                                text = "Cloud Record — No local EPUB on this device",
                                style = MaterialTheme.typography.titleSmall
                            )
                        }
                        Text(
                            text = "Metadata is synced from Firestore. Link a local .epub file or pull it from OPDS to edit its chapters.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    linkEpubLauncher.launch(arrayOf("application/epub+zip", "application/octet-stream"))
                                },
                                modifier = Modifier.testTag("link_local_epub_button")
                            ) {
                                Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Link Local EPUB")
                            }
                            if (!book.opdsSourceUrl.isNullOrBlank()) {
                                OutlinedButton(
                                    onClick = { onDownloadViaOpds(book) },
                                    modifier = Modifier.testTag("download_cloud_opds_button")
                                ) {
                                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Pull via OPDS")
                                }
                            }
                        }
                    }
                }
            }

            // Primary Reader & Studio actions
            if (book.hasLocalFile) {
                Button(
                    onClick = { onOpenInReader(book.id) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("open_epub_reader_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (book.readingProgress > 0.0) "Continue Reading" else "Read Book")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = { onOpenInEditor(book.id) },
                    enabled = book.hasLocalFile,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("open_epub_editor_button")
                ) {
                    Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("EPUB Editor Studio")
                }
                FilledTonalButton(
                    onClick = { onFetchMetadata(book) },
                    enabled = !isSearchingMetadata,
                    modifier = Modifier.testTag("fetch_metadata_button")
                ) {
                    if (isSearchingMetadata) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Fetch Meta")
                }
            }

            // Secondary actions: Export & Rollback Snapshot
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val safeName = book.title.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(40)
                        exportLauncher.launch("$safeName.epub")
                    },
                    enabled = book.hasLocalFile,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("export_epub_button")
                ) {
                    Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Export EPUB")
                }
                if (book.hasRollbackSnapshot) {
                    FilledTonalButton(
                        onClick = { onRollbackSnapshot(book) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("rollback_plugin_button")
                    ) {
                        Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Undo Plugin")
                    }
                }
            }

            // Online Metadata Diff Candidates
            AnimatedVisibility(visible = metadataCandidates.isNotEmpty()) {
                MetadataCandidatesSection(
                    book = book,
                    candidates = metadataCandidates,
                    onApply = onApplyCandidate,
                    onDismiss = onDismissCandidates
                )
            }

            HorizontalDivider()

            // Inline Metadata Editor Form vs Read-Only Summary
            if (editingMetadata) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Edit Bibliographic Metadata (syncs to OPF + Cloud)", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = authorsInput,
                        onValueChange = { authorsInput = it },
                        label = { Text("Authors (comma-separated)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = seriesInput,
                            onValueChange = { seriesInput = it },
                            label = { Text("Series") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = shelfInput,
                            onValueChange = { shelfInput = it },
                            label = { Text("Shelf") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = publisherInput,
                            onValueChange = { publisherInput = it },
                            label = { Text("Publisher") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = isbnInput,
                            onValueChange = { isbnInput = it },
                            label = { Text("ISBN") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = tagsInput,
                        onValueChange = { tagsInput = it },
                        label = { Text("Tags (comma-separated)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = descInput,
                        onValueChange = { descInput = it },
                        label = { Text("Description") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = { editingMetadata = false }) { Text("Cancel") }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                val updated = book.copy(
                                    title = titleInput.trim().ifBlank { book.title },
                                    authors = authorsInput.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                                        .ifEmpty { listOf("Unknown Author") },
                                    series = seriesInput.trim(),
                                    publisher = publisherInput.trim(),
                                    isbn = isbnInput.trim(),
                                    shelf = shelfInput.trim().ifBlank { "All Books" },
                                    tags = tagsInput.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                                    description = descInput.trim(),
                                    rating = ratingInput
                                )
                                onSaveMetadata(updated)
                                editingMetadata = false
                            },
                            modifier = Modifier.testTag("save_metadata_button")
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Save Metadata")
                        }
                    }
                }
            } else {
                MetadataReadOnlyDetails(book)
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete '${book.title}'?") },
            text = { Text("This removes the local EPUB archive, cover thumbnail, and cloud catalog entry.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        onDeleteBook(book.id)
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetadataReadOnlyDetails(book: BookItem) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (book.tags.isNotEmpty()) {
            Text("Tags", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                book.tags.forEach { tag ->
                    AssistChip(onClick = {}, label = { Text(tag) })
                }
            }
        }

        val infoRows = listOfNotNull(
            "Shelf" to book.shelf,
            book.publisher.takeIf { it.isNotBlank() }?.let { "Publisher" to it },
            book.isbn.takeIf { it.isNotBlank() }?.let { "ISBN" to it },
            "Language" to book.language.uppercase(),
            book.lastEditedSummary?.takeIf { it.isNotBlank() }?.let { "Latest Activity" to it }
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                infoRows.forEach { (k, v) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(k, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            v,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (book.description.isNotBlank()) {
            Text("Synopsis", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = book.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun MetadataCandidatesSection(
    book: BookItem,
    candidates: List<MetadataCandidate>,
    onApply: (BookItem, MetadataCandidate, Boolean, Boolean, Boolean, Boolean, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedCandidate by remember(candidates) { mutableStateOf(candidates.firstOrNull()) }
    var applyTitle by remember { mutableStateOf(true) }
    var applyAuthors by remember { mutableStateOf(true) }
    var applyDescription by remember { mutableStateOf(true) }
    var applyTags by remember { mutableStateOf(true) }
    var applyCoverUrl by remember { mutableStateOf(true) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Online Metadata Matches (${candidates.size})", style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = onDismiss) { Text("Dismiss") }
            }

            candidates.take(4).forEach { candidate ->
                val isSelected = selectedCandidate == candidate
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { selectedCandidate = candidate }
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                candidate.title,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                candidate.source,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (candidate.authors.isNotEmpty()) {
                            Text(
                                candidate.authors.joinToString(", "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            selectedCandidate?.let { chosen ->
                HorizontalDivider()
                Text("Select fields to merge into OPF & Library:", style = MaterialTheme.typography.labelMedium)
                FieldCheckRow("Title: ${chosen.title}", applyTitle) { applyTitle = it }
                if (chosen.authors.isNotEmpty()) {
                    FieldCheckRow("Authors: ${chosen.authors.joinToString(", ")}", applyAuthors) { applyAuthors = it }
                }
                if (!chosen.description.isNullOrBlank()) {
                    FieldCheckRow("Synopsis (${chosen.description.take(48)}…)", applyDescription) { applyDescription = it }
                }
                if (chosen.tags.isNotEmpty()) {
                    FieldCheckRow("Tags (+${chosen.tags.size} subjects)", applyTags) { applyTags = it }
                }
                if (!chosen.coverUrl.isNullOrBlank()) {
                    FieldCheckRow("Cover URL", applyCoverUrl) { applyCoverUrl = it }
                }
                Button(
                    onClick = {
                        onApply(book, chosen, applyTitle, applyAuthors, applyDescription, applyTags, applyCoverUrl)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("apply_metadata_diff_button")
                ) {
                    Text("Merge Selected Metadata")
                }
            }
        }
    }
}

@Composable
private fun FieldCheckRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun BookCoverArtwork(
    book: BookItem,
    modifier: Modifier = Modifier
) {
    val localFile = remember(book.localCoverPath) {
        book.localCoverPath?.let { File(it) }?.takeIf { it.exists() }
    }
    val model: Any? = localFile ?: book.coverUrl

    if (model != null) {
        AsyncImage(
            model = model,
            contentDescription = "Cover for ${book.title}",
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    } else {
        // Editorial bookbinder fallback cover
        Box(
            modifier = modifier
                .background(
                    Brush.linearGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.colorScheme.secondary
                        )
                    )
                )
                .padding(10.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.MenuBook,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    Text(
                        text = book.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = book.authorsDisplay,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun StatusBadgeChip(
    text: String,
    containerColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(6.dp),
        modifier = modifier
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}
