package net.calibredroid.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.platform.LocalContext
import net.calibredroid.data.LibrarySource
import net.calibredroid.platform.TreeCalibreLibrary
import net.calibredroid.platform.importSources
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.ImageLoader
import net.calibredroid.data.Book
import net.calibredroid.data.BookMetadata
import net.calibredroid.data.SortField
import net.calibredroid.ui.theme.CalibredroidTheme
import androidx.compose.ui.tooling.preview.Preview

@Composable
fun LibraryRoute(
    viewModel: LibraryViewModel,
    imageLoader: ImageLoader?,
    coverModel: (libraryId: String, bookId: Int) -> Any?,
    /** A calibre server has been configured, so the library can switch to it. */
    remoteConfigured: Boolean,
    onOpenBook: (libraryId: String, bookId: Int) -> Unit,
    onOpenServerSettings: () -> Unit,
    onOpenSharing: () -> Unit,
    onOpenBrowse: (libraryId: String, virtualLibrary: String?) -> Unit,
    /** Opens the full-text search (in the chosen virtual library); null when it is not available. */
    onSearchText: ((virtualLibrary: String?) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // Runs again when returning from the settings screen.
    LaunchedEffect(Unit) { viewModel.refreshIfServerChanged() }

    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.onAction(LibraryAction.Import { context.importSources(uris) })
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val app = context.applicationContext
            viewModel.onAction(LibraryAction.ImportCalibreLibrary { TreeCalibreLibrary.open(app, uri) })
        }
    }

    LibraryScreen(
        uiState = uiState,
        onAction = viewModel::onAction,
        onOpenBook = onOpenBook,
        onAddBooks = { picker.launch(arrayOf("*/*")) },
        onImportCalibreLibrary = { folderPicker.launch(null) },
        onBrowse = { uiState.libraryId?.let { onOpenBrowse(it, uiState.virtualLibrary) } },
        onOpenSharing = onOpenSharing,
        onSearchText = onSearchText?.let { open -> { open(uiState.virtualLibrary) } },
        onUseServer = {
            if (remoteConfigured) viewModel.onAction(LibraryAction.SwitchSource(LibrarySource.REMOTE))
            else onOpenServerSettings()
        },
        onOpenServerSettings = onOpenServerSettings,
        modifier = modifier,
        thumbnail = { bookId, thumbModifier ->
            val model = uiState.libraryId?.let { coverModel(it, bookId) }
            if (imageLoader != null && model != null) {
                AsyncImage(
                    model = model,
                    imageLoader = imageLoader,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = thumbModifier,
                )
            } else Box(thumbModifier)
        },
    )
}

/** Stateless library list: everything comes in as parameters, so it can be previewed and UI-tested. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    uiState: LibraryUiState,
    onAction: (LibraryAction) -> Unit,
    onOpenBook: (libraryId: String, bookId: Int) -> Unit,
    onAddBooks: () -> Unit,
    onOpenSharing: () -> Unit,
    onUseServer: () -> Unit,
    onOpenServerSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onImportCalibreLibrary: () -> Unit = {},
    onSearchText: (() -> Unit)? = null,
    onBrowse: () -> Unit = {},
    thumbnail: @Composable (bookId: Int, Modifier) -> Unit = { _, m -> Box(m) },
) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(uiState.message) {
        uiState.message?.let {
            snackbar.showSnackbar(it, withDismissAction = true)
            onAction(LibraryAction.MessageShown)
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { LibraryTitle(uiState) { onAction(LibraryAction.SelectLibrary(it)) } },
                actions = {
                    if (uiState.libraryId != null) {
                        IconButton(onClick = onBrowse) {
                            Icon(Icons.Default.Category, contentDescription = "Browse authors, series and tags")
                        }
                    }
                    SortMenu(uiState.sort, uiState.ascending) { onAction(LibraryAction.SetSort(it)) }
                    OverflowMenu(uiState.isLocal, uiState.importing, onOpenSharing, onImportCalibreLibrary, onUseServer, onOpenServerSettings, onSearchText) {
                        onAction(LibraryAction.SwitchSource(LibrarySource.LOCAL))
                    }
                },
            )
        },
        floatingActionButton = {
            if (uiState.isLocal) {
                ExtendedFloatingActionButton(
                    onClick = { if (!uiState.importing) onAddBooks() },
                    icon = {
                        if (uiState.importing) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.Add, contentDescription = null)
                    },
                    text = {
                        val progress = uiState.importProgress
                        Text(
                            when {
                                progress != null -> "Importing ${progress.first} of ${progress.second}"
                                uiState.importing -> "Adding…"
                                else -> "Add books"
                            },
                        )
                    },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = uiState.query,
                onValueChange = { onAction(LibraryAction.SetQuery(it)) },
                placeholder = { Text("Search (calibre syntax, e.g. author:asimov)") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (uiState.query.isNotEmpty()) IconButton(onClick = { onAction(LibraryAction.SetQuery("")) }) {
                        Icon(Icons.Default.Clear, contentDescription = "Clear search")
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                if (uiState.libraryId != null && !uiState.loading || uiState.books.isNotEmpty()) {
                    Text(
                        "${uiState.total} book${if (uiState.total == 1) "" else "s"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (uiState.libraryId != null) VirtualLibraryChip(uiState, onAction)
            }
            BookList(uiState, thumbnail, onAction, onOpenBook, onAddBooks, onImportCalibreLibrary)
        }
    }
}

@Composable
private fun OverflowMenu(
    isLocal: Boolean,
    importing: Boolean,
    onOpenSharing: () -> Unit,
    onImportCalibreLibrary: () -> Unit,
    onUseServer: () -> Unit,
    onOpenServerSettings: () -> Unit,
    onSearchText: (() -> Unit)?,
    onUseLocal: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (isLocal) {
                if (onSearchText != null) DropdownMenuItem(
                    text = { Text("Search the text of books") },
                    leadingIcon = { Icon(Icons.Default.FindInPage, contentDescription = null) },
                    onClick = { open = false; onSearchText() },
                )
                DropdownMenuItem(
                    text = { Text("Share library on Wi-Fi") },
                    leadingIcon = { Icon(Icons.Default.Wifi, contentDescription = null) },
                    onClick = { open = false; onOpenSharing() },
                )
                DropdownMenuItem(
                    text = { Text("Import a calibre library folder") },
                    leadingIcon = { Icon(Icons.Default.LibraryAdd, contentDescription = null) },
                    enabled = !importing,
                    onClick = { open = false; onImportCalibreLibrary() },
                )
                DropdownMenuItem(
                    text = { Text("Browse a calibre server") },
                    leadingIcon = { Icon(Icons.Default.Cloud, contentDescription = null) },
                    onClick = { open = false; onUseServer() },
                )
            } else {
                DropdownMenuItem(
                    text = { Text("Library on this phone") },
                    leadingIcon = { Icon(Icons.Default.PhoneAndroid, contentDescription = null) },
                    onClick = { open = false; onUseLocal() },
                )
            }
            DropdownMenuItem(
                text = { Text("Calibre server settings") },
                leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null) },
                onClick = { open = false; onOpenServerSettings() },
            )
        }
    }
}

@Composable
private fun LibraryTitle(state: LibraryUiState, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val switchable = state.libraries.size > 1
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = if (switchable) Modifier.clickable { open = true } else Modifier,
        ) {
            Text(state.libraryName, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (switchable) Icon(Icons.Default.ArrowDropDown, contentDescription = "Switch library")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            state.libraries.forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onSelect(id) })
            }
        }
    }
}

@Composable
private fun SortMenu(sort: SortField, ascending: Boolean, onSelect: (SortField) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SortField.entries.forEach { field ->
                val arrow = if (field == sort) (if (ascending) "  ↑" else "  ↓") else ""
                DropdownMenuItem(
                    text = { Text(field.label + arrow) },
                    onClick = { open = false; onSelect(field) },
                )
            }
        }
    }
}

@Composable
private fun BookList(
    state: LibraryUiState,
    thumbnail: @Composable (Int, Modifier) -> Unit,
    onAction: (LibraryAction) -> Unit,
    onOpenBook: (String, Int) -> Unit,
    onAddBooks: () -> Unit,
    onImportCalibreLibrary: () -> Unit,
) {
    val listState = rememberLazyListState()
    val nearEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 10
        }
    }
    LaunchedEffect(nearEnd, state.books.size) {
        if (nearEnd && state.books.isNotEmpty()) onAction(LibraryAction.LoadMore)
    }

    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        items(state.books, key = { it.id }) { book ->
            BookRow(book, thumbnail) {
                state.libraryId?.let { onOpenBook(it, book.id) }
            }
            HorizontalDivider()
        }
        item {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                when {
                    state.loading -> CircularProgressIndicator()
                    state.error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(state.error, color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { onAction(LibraryAction.Retry) }) { Text("Retry") }
                    }
                    state.books.isEmpty() && state.libraryId != null && state.query.isNotBlank() -> Text("No matches")
                    state.books.isEmpty() && state.libraryId != null && state.isLocal ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Your library is empty", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Add EPUB, MOBI, AZW3, PDF, FB2 or other e-book files from this phone.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            Button(onClick = onAddBooks) { Text("Add books") }
                            TextButton(onClick = onImportCalibreLibrary) { Text("Import a calibre library folder") }
                        }
                    state.books.isEmpty() && state.libraryId != null -> Text("This library is empty")
                }
            }
        }
    }
}

@Composable
private fun BookRow(book: Book, thumbnail: @Composable (Int, Modifier) -> Unit, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val cover = Modifier
            .size(width = 54.dp, height = 78.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
        thumbnail(book.id, cover)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(book.authorsText, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            book.seriesText?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            if (book.meta.formats.isNotEmpty()) {
                Text(
                    book.meta.formats.joinToString(" · ") { it.uppercase() },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

// ---- Previews ----------------------------------------------------------------

@Preview(name = "Library")
@Composable
private fun LibraryScreenPreview() {
    val books = listOf(
        Book(1, BookMetadata(title = "Foundation", authors = listOf("Isaac Asimov"), series = "Foundation", seriesIndex = 1.0, formats = listOf("epub", "pdf"))),
        Book(2, BookMetadata(title = "The Left Hand of Darkness", authors = listOf("Ursula K. Le Guin"), formats = listOf("epub"))),
        Book(3, BookMetadata(title = "Kindred", authors = listOf("Octavia E. Butler"), formats = listOf("azw3", "mobi"))),
    )
    CalibredroidTheme {
        LibraryScreen(
            uiState = LibraryUiState(
                libraries = mapOf("Calibre_Library" to "Calibre Library", "Comics" to "Comics"),
                libraryId = "Calibre_Library",
                books = books,
                total = 3,
                endReached = true,
            ),
            onAction = {},
            onOpenBook = { _, _ -> },
            onAddBooks = {},
            onOpenSharing = {},
            onUseServer = {},
            onOpenServerSettings = {},
        )
    }
}

@Preview(name = "Empty library on this phone")
@Composable
private fun LibraryScreenEmptyPreview() {
    CalibredroidTheme {
        LibraryScreen(
            uiState = LibraryUiState(libraryId = "Calibredroid_Library", isLocal = true),
            onAction = {},
            onOpenBook = { _, _ -> },
            onAddBooks = {},
            onOpenSharing = {},
            onUseServer = {},
            onOpenServerSettings = {},
        )
    }
}
