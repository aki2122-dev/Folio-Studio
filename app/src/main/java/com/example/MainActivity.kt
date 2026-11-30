package com.example

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.data.FolioRepository
import com.example.data.local.OpdsCredentialStore
import com.example.data.remote.AuthHelper
import com.example.data.remote.CloudSyncRepository
import com.example.data.remote.MetadataNetworkService
import com.example.engine.epub.EpubEditorService
import com.example.engine.epub.EpubEngine
import com.example.engine.plugin.PluginEngine
import com.example.ui.screens.EditorStudioScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.PluginsScreen
import com.example.ui.screens.SyncOpdsScreen
import com.example.ui.theme.FolioStudioTheme
import com.example.ui.viewmodel.EditorStudioViewModel
import com.example.ui.viewmodel.LibraryViewModel
import com.example.ui.viewmodel.PluginSyncViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth

const val ROUTE_MAIN_SHELL = "main_shell"
const val ROUTE_EDITOR_STUDIO = "editor_studio/{bookId}"

class FolioAppContainer(context: Context) {
    private val appContext = context.applicationContext
    val epubEngine = EpubEngine(appContext)
    val editorService = EpubEditorService(appContext, epubEngine)
    val credentialStore = OpdsCredentialStore(appContext)
    val metadataService = MetadataNetworkService(credentialStore)
    val pluginEngine = PluginEngine(epubEngine, editorService, metadataService)
    val cloudSync = CloudSyncRepository(appContext)
    val repository = FolioRepository(
        context = appContext,
        epubEngine = epubEngine,
        editorService = editorService,
        credentialStore = credentialStore,
        metadataService = metadataService,
        pluginEngine = pluginEngine,
        cloudSync = cloudSync
    )

    fun createViewModelFactory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return when {
                modelClass.isAssignableFrom(LibraryViewModel::class.java) -> LibraryViewModel(repository) as T
                modelClass.isAssignableFrom(EditorStudioViewModel::class.java) -> EditorStudioViewModel(repository) as T
                modelClass.isAssignableFrom(PluginSyncViewModel::class.java) -> PluginSyncViewModel(appContext, repository) as T
                else -> throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = FolioAppContainer(applicationContext)
        setContent {
            FolioStudioTheme {
                FolioStudioRoot(container = container)
            }
        }
    }
}

private data class MainTabDestination(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

@Composable
private fun FolioStudioRoot(container: FolioAppContainer) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val navController = rememberNavController()
    val vmFactory = remember(container) { container.createViewModelFactory() }

    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    // Keep repository's optional Firestore stream strictly gated on FirebaseAuth state
    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
            container.repository.setSignedInUid(auth.currentUser?.uid)
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    // Attempt silent Google sign-in on startup if previously authorized; never blocks local mode
    LaunchedEffect(Unit) {
        AuthHelper.attemptAutoSignIn(
            context = context,
            credentialManager = credentialManager,
            onAuthSuccess = {
                currentUser = Firebase.auth.currentUser
                container.repository.setSignedInUid(Firebase.auth.currentUser?.uid)
            },
            onUnauthenticated = {
                // Local-first mode works seamlessly without sign-in
                container.repository.setSignedInUid(null)
            },
            scope = scope
        )
    }

    val libraryViewModel: LibraryViewModel = viewModel(factory = vmFactory)
    val pluginSyncViewModel: PluginSyncViewModel = viewModel(factory = vmFactory)

    NavHost(
        navController = navController,
        startDestination = ROUTE_MAIN_SHELL
    ) {
        // Main 3-Tab Shell (Library, Plugins, Sync & OPDS)
        composable(ROUTE_MAIN_SHELL) {
            MainThreeTabShell(
                libraryViewModel = libraryViewModel,
                pluginSyncViewModel = pluginSyncViewModel,
                currentUser = currentUser,
                onAuthChanged = { user ->
                    currentUser = user
                    container.repository.setSignedInUid(user?.uid)
                },
                onOpenStandaloneEditor = { bookId ->
                    navController.navigate("editor_studio/$bookId")
                }
            )
        }

        // Standalone Full-Screen EPUB Editor Studio ("Mini-App in the App")
        composable(
            route = ROUTE_EDITOR_STUDIO,
            arguments = listOf(navArgument("bookId") { type = NavType.StringType })
        ) { backStackEntry ->
            val bookId = backStackEntry.arguments?.getString("bookId").orEmpty()
            val editorViewModel: EditorStudioViewModel = viewModel(
                key = "editor_$bookId",
                factory = vmFactory
            )
            EditorStudioScreen(
                bookId = bookId,
                viewModel = editorViewModel,
                onExitEditor = { navController.popBackStack() }
            )
        }
    }
}

@Composable
private fun MainThreeTabShell(
    libraryViewModel: LibraryViewModel,
    pluginSyncViewModel: PluginSyncViewModel,
    currentUser: com.google.firebase.auth.FirebaseUser?,
    onAuthChanged: (com.google.firebase.auth.FirebaseUser?) -> Unit,
    onOpenStandaloneEditor: (String) -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = remember {
        listOf(
            MainTabDestination(
                label = "Library",
                selectedIcon = Icons.AutoMirrored.Filled.LibraryBooks,
                unselectedIcon = Icons.AutoMirrored.Outlined.LibraryBooks,
                testTag = "nav_tab_library"
            ),
            MainTabDestination(
                label = "Plugins",
                selectedIcon = Icons.Filled.Extension,
                unselectedIcon = Icons.Outlined.Extension,
                testTag = "nav_tab_plugins"
            ),
            MainTabDestination(
                label = "Sync & OPDS",
                selectedIcon = Icons.Filled.CloudSync,
                unselectedIcon = Icons.Outlined.CloudSync,
                testTag = "nav_tab_sync"
            )
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        if (useNavRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail {
                    tabs.forEachIndexed { index, tab ->
                        NavigationRailItem(
                            selected = selectedTab == index,
                            onClick = { selectedTab = index },
                            icon = {
                                Icon(
                                    imageVector = if (selectedTab == index) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = tab.label
                                )
                            },
                            label = { Text(tab.label) },
                            modifier = Modifier.testTag(tab.testTag)
                        )
                    }
                }
                Box(modifier = Modifier.weight(1f)) {
                    TabContentHost(
                        selectedTab = selectedTab,
                        libraryViewModel = libraryViewModel,
                        pluginSyncViewModel = pluginSyncViewModel,
                        currentUser = currentUser,
                        onOpenSyncTab = { selectedTab = 2 },
                        onAuthChanged = onAuthChanged,
                        onOpenStandaloneEditor = onOpenStandaloneEditor
                    )
                }
            }
        } else {
            Scaffold(
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    NavigationBar {
                        tabs.forEachIndexed { index, tab ->
                            NavigationBarItem(
                                selected = selectedTab == index,
                                onClick = { selectedTab = index },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == index) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    TabContentHost(
                        selectedTab = selectedTab,
                        libraryViewModel = libraryViewModel,
                        pluginSyncViewModel = pluginSyncViewModel,
                        currentUser = currentUser,
                        onOpenSyncTab = { selectedTab = 2 },
                        onAuthChanged = onAuthChanged,
                        onOpenStandaloneEditor = onOpenStandaloneEditor
                    )
                }
            }
        }
    }
}

@Composable
private fun TabContentHost(
    selectedTab: Int,
    libraryViewModel: LibraryViewModel,
    pluginSyncViewModel: PluginSyncViewModel,
    currentUser: com.google.firebase.auth.FirebaseUser?,
    onOpenSyncTab: () -> Unit,
    onAuthChanged: (com.google.firebase.auth.FirebaseUser?) -> Unit,
    onOpenStandaloneEditor: (String) -> Unit
) {
    when (selectedTab) {
        0 -> LibraryScreen(
            viewModel = libraryViewModel,
            isSignedIn = currentUser != null,
            onOpenSyncTab = onOpenSyncTab,
            onOpenInEditor = onOpenStandaloneEditor
        )
        1 -> PluginsScreen(viewModel = pluginSyncViewModel)
        else -> SyncOpdsScreen(
            viewModel = pluginSyncViewModel,
            currentUser = currentUser,
            onAuthChanged = onAuthChanged
        )
    }
}
