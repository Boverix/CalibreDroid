package net.calibredroid

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import net.calibredroid.platform.importSources
import net.calibredroid.platform.incomingBookUris
import net.calibredroid.ui.book.BookRoute
import net.calibredroid.ui.book.BookViewModel
import net.calibredroid.ui.browse.BrowseRoute
import net.calibredroid.ui.editbook.EditBookRoute
import net.calibredroid.ui.editbook.EditBookViewModel
import net.calibredroid.ui.browse.BrowseViewModel
import net.calibredroid.ui.fts.FullTextRoute
import net.calibredroid.ui.fts.FullTextViewModel
import net.calibredroid.ui.library.LibraryAction
import net.calibredroid.ui.library.LibraryRoute
import net.calibredroid.ui.library.LibraryViewModel
import net.calibredroid.ui.settings.SettingsScreen
import net.calibredroid.ui.share.ShareRoute
import net.calibredroid.ui.theme.CalibredroidTheme

class MainActivity : ComponentActivity() {

    /** Books opened with or shared to the app, waiting to be added to the library. */
    private var incoming by mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as CalibredroidApplication).container
        // Not again after a configuration change: the books were already added.
        if (savedInstanceState == null) incoming = intent.incomingBookUris(this)

        setContent {
            CalibredroidTheme {
                val nav = rememberNavController()

                // The app works standalone: it opens on the library stored on this phone.
                NavHost(navController = nav, startDestination = LibraryDestination) {
                    composable<LibraryDestination> { entry ->
                        val vm: LibraryViewModel = viewModel {
                            LibraryViewModel(container.settingsStore, container::repository, container.importer, container.calibreImporter)
                        }
                        // Observed so that switching source (phone / calibre server) recomposes with the new repository.
                        val settings by container.settingsStore.settings.collectAsStateWithLifecycle()
                        val repo = remember(settings) { container.repository() }

                        // An author, series or tag picked in the browser.
                        val picked by entry.savedStateHandle.getStateFlow<String?>(BrowseDestination.RESULT_KEY, null)
                            .collectAsStateWithLifecycle()
                        LaunchedEffect(picked) {
                            picked?.let {
                                vm.onAction(LibraryAction.ApplyQuery(it))
                                entry.savedStateHandle[BrowseDestination.RESULT_KEY] = null
                            }
                        }
                        // "Open with" / "Share": add the books.
                        val context = LocalContext.current
                        LaunchedEffect(incoming) {
                            if (incoming.isNotEmpty()) {
                                val uris = incoming
                                vm.onAction(LibraryAction.Import { context.importSources(uris) })
                                incoming = emptyList()
                            }
                        }

                        LibraryRoute(
                            viewModel = vm,
                            imageLoader = remember(settings) { container.imageLoader() },
                            coverModel = { lib, id -> repo?.coverModel(lib, id, thumbnail = true) },
                            remoteConfigured = settings.isConfigured,
                            onOpenBook = { lib, id -> nav.navigate(BookDestination(lib, id)) },
                            onOpenServerSettings = { nav.navigate(SettingsDestination) },
                            onOpenSharing = { nav.navigate(ShareDestination) },
                            onOpenBrowse = { lib, vl -> nav.navigate(BrowseDestination(lib, vl)) },
                            onSearchText = container.fullTextIndex?.let { { vl -> nav.navigate(FullTextDestination(vl)) } },
                        )
                    }
                    composable<BrowseDestination> { entry ->
                        val dest = entry.toRoute<BrowseDestination>()
                        val vm: BrowseViewModel = viewModel { BrowseViewModel(container::repository, dest.libraryId, dest.virtualLibrary) }
                        BrowseRoute(
                            viewModel = vm,
                            onBack = { nav.popBackStack() },
                            onPick = { query ->
                                nav.previousBackStackEntry?.savedStateHandle?.set(BrowseDestination.RESULT_KEY, query)
                                nav.popBackStack()
                            },
                        )
                    }
                    composable<FullTextDestination> { entry ->
                        val dest = entry.toRoute<FullTextDestination>()
                        val index = container.fullTextIndex
                        if (index != null) {
                            val vm: FullTextViewModel = viewModel { FullTextViewModel(container.localLibrary, index, dest.virtualLibrary) }
                            FullTextRoute(
                                viewModel = vm,
                                onBack = { nav.popBackStack() },
                                onOpenBook = { id -> nav.navigate(BookDestination(container.localLibrary.libraryId, id)) },
                            )
                        }
                    }
                    composable<SettingsDestination> {
                        SettingsScreen(
                            container = container,
                            canGoBack = true,
                            onBack = { nav.popBackStack() },
                            onSaved = { nav.popBackStack() },
                        )
                    }
                    composable<ShareDestination> {
                        ShareRoute(controller = container.server, onBack = { nav.popBackStack() })
                    }
                    composable<BookDestination> { entry ->
                        val dest = entry.toRoute<BookDestination>()
                        val vm: BookViewModel = viewModel {
                            BookViewModel(container::repository, container.downloads, dest.libraryId, dest.bookId)
                        }
                        val repo = container.repository()
                        // Back from the book editor: reload sizes and the "Restore original" entry.
                        val edited by entry.savedStateHandle.getStateFlow(EditBookDestination.EDITED_KEY, false)
                            .collectAsStateWithLifecycle()
                        LaunchedEffect(edited) {
                            if (edited) {
                                vm.refreshAfterEditing()
                                entry.savedStateHandle[EditBookDestination.EDITED_KEY] = false
                            }
                        }
                        BookRoute(
                            viewModel = vm,
                            imageLoader = container.imageLoader(),
                            coverModel = repo?.coverModel(dest.libraryId, dest.bookId, thumbnail = false),
                            onBack = { nav.popBackStack() },
                            onEditBook = { format -> nav.navigate(EditBookDestination(dest.bookId, format)) },
                        )
                    }
                    composable<EditBookDestination> { entry ->
                        val dest = entry.toRoute<EditBookDestination>()
                        val vm: EditBookViewModel = viewModel {
                            EditBookViewModel(container.localLibrary, dest.bookId, dest.format)
                        }
                        EditBookRoute(viewModel = vm, onBack = {
                            nav.previousBackStackEntry?.savedStateHandle?.set(EditBookDestination.EDITED_KEY, true)
                            nav.popBackStack()
                        })
                    }
                }

                // A book shared while the app was open on another screen: show the library.
                LaunchedEffect(incoming) {
                    if (incoming.isNotEmpty()) nav.popBackStack(LibraryDestination, inclusive = false)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val uris = intent.incomingBookUris(this)
        if (uris.isNotEmpty()) incoming = uris
    }
}
