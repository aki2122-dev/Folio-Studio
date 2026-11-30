package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.BookItem
import com.example.data.model.PluginCategory
import com.example.data.model.PluginItem
import com.example.engine.plugin.PluginEngine
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.viewmodel.PluginSyncViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsScreen(
    viewModel: PluginSyncViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var selectedCategory by remember { mutableStateOf<PluginCategory?>(null) }
    var showCreateCustomDialog by remember { mutableStateOf(false) }
    var pluginToRunOnSingleBook by remember { mutableStateOf<PluginItem?>(null) }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    val visiblePlugins = remember(state.plugins, selectedCategory) {
        if (selectedCategory == null) state.plugins
        else state.plugins.filter { it.category == selectedCategory }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Plugins & Automation", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "${state.plugins.count { it.enabled }} active · Rollback snapshot before every run",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showCreateCustomDialog = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.testTag("create_custom_plugin_fab")
            ) {
                Icon(Icons.Default.Add, contentDescription = "Create custom JSON plugin")
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (state.isRunningPlugin) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                state.batchProgressLabel?.let { label ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            // Safeguard info banner
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        text = "DOM-safe execution & WorkManager batching: a temporary .epub rollback snapshot is saved automatically before any plugin modifies a book.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            // Category filter strip
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    FilterChip(
                        selected = selectedCategory == null,
                        onClick = { selectedCategory = null },
                        label = { Text("All (${state.plugins.size})") }
                    )
                }
                items(PluginCategory.entries) { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = if (selectedCategory == cat) null else cat },
                        label = { Text(cat.label()) }
                    )
                }
            }

            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 92.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(visiblePlugins, key = { it.id }) { plugin ->
                    PluginCard(
                        plugin = plugin,
                        canRunOnBooks = state.books.isNotEmpty() && !state.isRunningPlugin,
                        onToggle = { enabled -> viewModel.togglePlugin(plugin, enabled) },
                        onRunSingle = { pluginToRunOnSingleBook = plugin },
                        onRunBatch = { viewModel.runPluginBatchViaWorkManager(plugin) },
                        onDeleteCustom = if (plugin.customRecipe) {
                            { viewModel.deleteCustomPlugin(plugin.id) }
                        } else null
                    )
                }
            }
        }
    }

    pluginToRunOnSingleBook?.let { plugin ->
        PickBookForPluginDialog(
            plugin = plugin,
            books = state.books,
            onDismiss = { pluginToRunOnSingleBook = null },
            onSelectBook = { book ->
                pluginToRunOnSingleBook = null
                viewModel.runPluginOnSingleBook(plugin, book)
            }
        )
    }

    if (showCreateCustomDialog) {
        CreateJsonPluginDialog(
            onDismiss = { showCreateCustomDialog = false },
            onSave = { name, cat, desc, json ->
                showCreateCustomDialog = false
                viewModel.saveCustomJsonPlugin(name, cat, desc, json)
            }
        )
    }
}

@Composable
private fun PluginCard(
    plugin: PluginItem,
    canRunOnBooks: Boolean,
    onToggle: (Boolean) -> Unit,
    onRunSingle: () -> Unit,
    onRunBatch: () -> Unit,
    onDeleteCustom: (() -> Unit)?
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("plugin_card_${plugin.pluginKey}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (plugin.customRecipe) Icons.Default.AutoFixHigh else Icons.Default.Extension,
                    contentDescription = null,
                    tint = if (plugin.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(plugin.name, style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusBadgeChip(
                            text = plugin.category.label(),
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        )
                        if (plugin.customRecipe) {
                            StatusBadgeChip(
                                text = "JSON Recipe",
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer
                            )
                        }
                    }
                }
                Switch(
                    checked = plugin.enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.testTag("plugin_switch_${plugin.pluginKey}")
                )
            }

            Text(
                text = plugin.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onRunSingle,
                    enabled = plugin.enabled && canRunOnBooks,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("run_single_${plugin.pluginKey}")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Run on Book")
                }
                Button(
                    onClick = onRunBatch,
                    enabled = plugin.enabled && canRunOnBooks,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("run_batch_${plugin.pluginKey}")
                ) {
                    Icon(Icons.Default.PlaylistPlay, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Batch Run")
                }
                Spacer(Modifier.weight(1f))
                if (onDeleteCustom != null) {
                    IconButton(onClick = onDeleteCustom) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "Delete custom plugin",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PickBookForPluginDialog(
    plugin: PluginItem,
    books: List<BookItem>,
    onDismiss: () -> Unit,
    onSelectBook: (BookItem) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Run '${plugin.name}'") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    "Choose a book (a rollback snapshot will be saved automatically):",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                books.forEach { book ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectBook(book) }
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                book.title,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${book.authorsDisplay} · ${if (book.hasLocalFile) "Local EPUB" else "Cloud Record"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun CreateJsonPluginDialog(
    onDismiss: () -> Unit,
    onSave: (String, PluginCategory, String, String) -> Unit
) {
    var name by remember { mutableStateOf("Clean Whitespace & Tag") }
    var description by remember { mutableStateOf("Collapses double spaces in DOM text nodes and tags books as Polished.") }
    var category by remember { mutableStateOf(PluginCategory.EDITOR_POLISH) }
    var json by remember { mutableStateOf(PluginEngine.SAMPLE_CUSTOM_RECIPE_JSON) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create JSON Automation Plugin") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Declarative steps: text_node_regex (DOM-safe), normalize_tags, add_tag, set_shelf. Syncs across devices when signed in.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Plugin Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description") },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(PluginCategory.entries) { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            label = { Text(cat.label()) }
                        )
                    }
                }
                OutlinedTextField(
                    value = json,
                    onValueChange = { json = it },
                    label = { Text("Recipe JSON") },
                    textStyle = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 12.sp),
                    minLines = 6,
                    maxLines = 10,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_plugin_json_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name, category, description, json) },
                modifier = Modifier.testTag("save_custom_plugin_button")
            ) {
                Text("Save Plugin")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun PluginCategory.label(): String = when (this) {
    PluginCategory.METADATA -> "Metadata"
    PluginCategory.EDITOR_POLISH -> "Editor Polish"
    PluginCategory.MAINTENANCE -> "Maintenance"
    PluginCategory.OPDS -> "OPDS"
}
