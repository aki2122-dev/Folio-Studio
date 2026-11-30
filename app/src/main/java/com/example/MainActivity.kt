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
import com.example.data.local.ReaderPreferencesStore
import com.example.data.remote.AuthHelper
import com.example.data.remote.CloudSyncRepository
import com.example.data.remote.MetadataNetworkService
import com.example.engine.epub.EpubEditorService
import com.example.engine.epub.EpubEngine
import com.example.engine.plugin.PluginEngine
import com.example.ui.screens.EditorStudioScreen
import com.example.ui.screens.EpubReaderScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.PluginsScreen
import com.example.ui.screens.SyncOpdsScreen
import com.example.ui.theme.FolioStudioTheme
import com.example.ui.viewmodel.EditorStudioViewModel
import com.example.ui.viewmodel.EpubReaderViewModel
import com.example.ui.viewmodel.LibraryViewModel
import com.example.ui.viewmodel.PluginSyncViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth

const val ROUTE_MAIN_SHELL = "main_shell"
const val ROUTE_EDITOR_STUDIO = "editor_studio/{bookId}"
const val ROUTE_READER = "reader/{bookId}"

class FolioAppContainer private constructor(context: Context) {
    private val appContext = context.applicationContext
    val epubEngine: EpubEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { EpubEngine(appContext) }
    val editorService: EpubEditorService by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { EpubEditorService(appContext, epubEngine) }
    val credentialStore: OpdsCredentialStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { OpdsCredentialStore(appContext) }
    val readerPreferencesStore: ReaderPreferencesStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { ReaderPreferencesStore(appContext) }
    val metadataService: MetadataNetworkService by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { MetadataNetworkService(credentialStore) }
    val pluginEngine: PluginEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { PluginEngine(epubEngine, editorService, metadataService) }
    val cloudSync: CloudSyncRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { CloudSyncRepository(appContext) }
    val repository: FolioRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        FolioRepository(
            context = appContext,
            epubEngine = epubEngine,
            editorService = editorService,
            credentialStore = credentialStore,
            metadataService = metadataService,
            pluginEngine = pluginEngine,
            cloudSync = cloudSync
        )
    }

    fun createViewModelFactory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return when {
                modelClass.isAssignableFrom(LibraryViewModel::class.java) -> LibraryViewModel(repository) as T
                modelClass.isAssignableFrom(EditorStudioViewModel::class.java) -> EditorStudioViewModel(repository) as T
                modelClass.isAssignableFrom(EpubReaderViewModel::class.java) -> EpubReaderViewModel(repository, readerPreferencesStore) as T
                modelClass.isAssignableFrom(PluginSyncViewModel::class.java) -> PluginSyncViewModel(appContext, repository) as T
                else -> throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: FolioAppContainer? = null

        fun getInstance(context: Context): FolioAppContainer {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: FolioAppContainer(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = FolioAppContainer.getInstance(applicationContext)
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
    val navController = rememberNavController()
    val vmFactory = remember(container) { container.createViewModelFactory() }

    var currentUser by remember { mutableStateOf<com.google.firebase.auth.FirebaseUser?>(null) }

    // Keep repository's optional Firestore stream strictly gated on FirebaseAuth state
    // (FirebaseAuth persists previously signed-in sessions without blocking cold start with CredentialManager IPC)
    DisposableEffect(Unit) {
        val auth = Firebase.auth
        currentUser = auth.currentUser
        container.repository.setSignedInUid(auth.currentUser?.uid)
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            currentUser = firebaseAuth.currentUser
            container.repository.setSignedInUid(firebaseAuth.currentUser?.uid)
        }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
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
                onOpenReader = { bookId ->
                    navController.navigate("reader/$bookId")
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
                onOpenReader = { id ->
                    navController.navigate("reader/$id") {
                        launchSingleTop = true
                    }
                },
                onExitEditor = { navController.popBackStack() }
            )
        }

        // BookFlow-inspired Distraction-Free EPUB Reader
        composable(
            route = ROUTE_READER,
            arguments = listOf(navArgument("bookId") { type = NavType.StringType })
        ) { backStackEntry ->
            val bookId = backStackEntry.arguments?.getString("bookId").orEmpty()
            val readerViewModel: EpubReaderViewModel = viewModel(
                key = "reader_$bookId",
                factory = vmFactory
            )
            EpubReaderScreen(
                bookId = bookId,
                viewModel = readerViewModel,
                onExitReader = { navController.popBackStack() },
                onOpenInEditor = { id ->
                    navController.navigate("editor_studio/$id") {
                        launchSingleTop = true
                    }
                }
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
    onOpenReader: (String) -> Unit,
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
                        onOpenReader = onOpenReader,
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
                        onOpenReader = onOpenReader,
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
    onOpenReader: (String) -> Unit,
    onOpenStandaloneEditor: (String) -> Unit
) {
    when (selectedTab) {
        0 -> LibraryScreen(
            viewModel = libraryViewModel,
            isSignedIn = currentUser != null,
            onOpenSyncTab = onOpenSyncTab,
            onOpenInReader = onOpenReader,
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
