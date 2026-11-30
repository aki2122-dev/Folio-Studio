package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.OpdsConnectionItem
import com.example.data.model.OpdsFeedEntry
import com.example.data.remote.AuthHelper
import com.example.ui.viewmodel.PluginSyncViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncOpdsScreen(
    viewModel: PluginSyncViewModel,
    currentUser: FirebaseUser?,
    onAuthChanged: (FirebaseUser?) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val snackbarHostState = remember { SnackbarHostState() }

    var isSigningIn by remember { mutableStateOf(false) }
    var showAddOpdsDialog by remember { mutableStateOf(false) }
    var editingConnection by remember { mutableStateOf<OpdsConnectionItem?>(null) }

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
                        Text("Sync & OPDS Servers", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = if (currentUser != null) "Firestore Cloud Sync active" else "Optional Cloud Sync · Local-First Mode",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (state.isSyncingCloud || state.isBrowsingOpds) {
                item {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            // Optional Google Sign-In & Firestore Cross-Device Sync Card
            item {
                CloudSyncAccountCard(
                    currentUser = currentUser,
                    isSigningIn = isSigningIn,
                    isSyncingCloud = state.isSyncingCloud,
                    onSignInClick = {
                        isSigningIn = true
                        AuthHelper.onGoogleSignInClicked(
                            context = context,
                            credentialManager = credentialManager,
                            onAuthSuccess = {
                                isSigningIn = false
                                onAuthChanged(Firebase.auth.currentUser)
                            },
                            onAuthError = { err ->
                                isSigningIn = false
                                scope.launch { snackbarHostState.showSnackbar(err) }
                            },
                            scope = scope,
                            onAuthCancelled = { isSigningIn = false }
                        )
                    },
                    onSyncNow = viewModel::syncNowToCloud,
                    onSignOut = {
                        AuthHelper.signOut(
                            credentialManager = credentialManager,
                            scope = scope,
                            onSignOutComplete = { onAuthChanged(null) }
                        )
                    }
                )
            }

            // OPDS / Calibre Content Server Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("OPDS & Calibre Content Servers", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Server credentials stay strictly on-device in EncryptedSharedPreferences.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = {
                            editingConnection = null
                            showAddOpdsDialog = true
                        },
                        modifier = Modifier.testTag("add_opds_server_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add Server")
                    }
                }
            }

            // Saved OPDS connections
            items(state.opdsConnections, key = { it.id }) { conn ->
                OpdsServerCard(
                    connection = conn,
                    isActive = state.activeOpdsConnection?.id == conn.id,
                    onBrowse = { viewModel.browseOpdsConnection(conn) },
                    onEdit = {
                        editingConnection = conn
                        showAddOpdsDialog = true
                    },
                    onDelete = { viewModel.deleteOpdsConnection(conn.id) }
                )
            }

            // Browsed OPDS entries list
            if (state.activeOpdsConnection != null) {
                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text(
                        text = "Catalog: ${state.activeOpdsConnection!!.name} (${state.opdsEntries.size})",
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                if (state.opdsEntries.isEmpty() && !state.isBrowsingOpds) {
                    item {
                        Text(
                            text = "No downloadable EPUB entries found at this feed URL. Make sure it points to an OPDS Atom XML catalog (e.g. /opds on your Calibre Content Server).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    items(state.opdsEntries) { entry ->
                        OpdsEntryCard(
                            entry = entry,
                            onDownload = {
                                viewModel.downloadOpdsEntry(state.activeOpdsConnection!!.id, entry)
                            }
                        )
                    }
                }
            }
        }
    }

    if (showAddOpdsDialog) {
        OpdsConnectionDialog(
            existing = editingConnection,
            onDismiss = { showAddOpdsDialog = false },
            onSave = { name, url, user, pass ->
                showAddOpdsDialog = false
                viewModel.addOrUpdateOpdsConnection(
                    id = editingConnection?.id,
                    name = name,
                    serverUrl = url,
                    username = user,
                    password = pass
                )
            }
        )
    }
}

@Composable
private fun CloudSyncAccountCard(
    currentUser: FirebaseUser?,
    isSigningIn: Boolean,
    isSyncingCloud: Boolean,
    onSignInClick: () -> Unit,
    onSyncNow: () -> Unit,
    onSignOut: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (currentUser != null) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (currentUser != null) Icons.Default.CloudDone else Icons.Default.CloudOff,
                    contentDescription = null,
                    tint = if (currentUser != null) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (currentUser != null) {
                            currentUser.displayName?.takeIf { it.isNotBlank() } ?: "Google Account Connected"
                        } else {
                            "Local-Only Mode (Optional Cloud Sync)"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = if (currentUser != null) {
                            currentUser.email ?: "Signed in — syncing catalog, metadata, and JSON plugins"
                        } else {
                            "Folio Studio works fully offline on this device. Sign in with Google anytime to sync book metadata, tags, shelves, and plugins across devices via Firestore."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (currentUser == null) {
                Button(
                    onClick = onSignInClick,
                    enabled = !isSigningIn,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("google_sign_in_button")
                ) {
                    if (isSigningIn) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("Sign in with Google for Cloud Sync")
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onSyncNow,
                        enabled = !isSyncingCloud,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sync_now_button")
                    ) {
                        Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Push Local to Cloud")
                    }
                    OutlinedButton(
                        onClick = onSignOut,
                        modifier = Modifier.testTag("sign_out_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sign Out")
                    }
                }
            }
        }
    }
}

@Composable
private fun OpdsServerCard(
    connection: OpdsConnectionItem,
    isActive: Boolean,
    onBrowse: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = if (isActive) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (connection.requiresAuth) Icons.Default.Lock else Icons.Default.Public,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(connection.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        connection.serverUrl,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "Remove server", tint = MaterialTheme.colorScheme.error)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onBrowse,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("browse_opds_${connection.id}")
                ) {
                    Icon(Icons.Default.RssFeed, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Browse Feed")
                }
                OutlinedButton(
                    onClick = onEdit,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(if (connection.requiresAuth) "Credentials / Edit" else "Edit")
                }
            }
        }
    }
}

@Composable
private fun OpdsEntryCard(
    entry: OpdsFeedEntry,
    onDownload: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    entry.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    entry.author,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                if (entry.summary.isNotBlank()) {
                    Text(
                        entry.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            FilledTonalButton(
                onClick = onDownload,
                enabled = !entry.epubDownloadUrl.isNullOrBlank()
            ) {
                Icon(Icons.Default.CloudDownload, contentDescription = "Download EPUB", modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Get")
            }
        }
    }
}

@Composable
private fun OpdsConnectionDialog(
    existing: OpdsConnectionItem?,
    onDismiss: () -> Unit,
    onSave: (name: String, url: String, username: String, password: String) -> Unit
) {
    var name by remember { mutableStateOf(existing?.name ?: "My Calibre Server") }
    var url by remember { mutableStateOf(existing?.serverUrl ?: "http://192.168.1.100:8080/opds") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Add OPDS / Calibre Server" else "Edit OPDS Server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Server Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("OPDS Feed URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "Optional Private Auth (HTTP Basic / Digest — saved strictly in local EncryptedSharedPreferences, never uploaded to cloud):",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password (optional)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name, url, username, password) },
                modifier = Modifier.testTag("save_opds_server_button")
            ) {
                Text("Save Server")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
