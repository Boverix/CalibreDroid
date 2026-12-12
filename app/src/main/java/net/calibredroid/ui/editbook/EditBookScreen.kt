package net.calibredroid.ui.editbook

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.filled.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import net.calibredroid.local.epub.BookFile
import net.calibredroid.local.epub.TocEntry
import java.io.ByteArrayInputStream

@Composable
fun EditBookRoute(viewModel: EditBookViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val event by viewModel.event.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // System back goes through onBack too (so the book page refreshes); the screen's own
    // handler, composed later, takes over while a file or unsaved changes are open.
    BackHandler { onBack() }
    LaunchedEffect(event) {
        (event as? EditBookEvent.Message)?.let { e ->
            viewModel.eventHandled()
            scope.launch { snackbar.showSnackbar(e.text) }
        }
    }
    EditBookScreen(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        snackbar = snackbar,
        referrers = viewModel::referrers,
        preview = { path, version -> BookPreview(path, version, viewModel::resource) },
    )
}

/** Stateless editor: everything comes in as parameters, so it can be UI-tested. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditBookScreen(
    state: EditBookUiState,
    onAction: (EditBookAction) -> Unit,
    onBack: () -> Unit,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    referrers: (String) -> List<String> = { emptyList() },
    preview: @Composable (path: String, version: String) -> Unit = { _, _ -> },
) {
    val ready = state as? EditBookUiState.Ready
    val openFile = ready?.open
    val tocEntries = ready?.toc
    var confirmLeave by remember { mutableStateOf(false) }
    var confirmCloseFile by remember { mutableStateOf(false) }
    var showPreview by rememberSaveable { mutableStateOf(false) }

    // Back: close the TOC editor or the open file first; leaving with unsaved changes asks.
    BackHandler(enabled = openFile != null || tocEntries != null || ready?.unsaved == true) {
        when {
            tocEntries != null -> onAction(EditBookAction.CloseToc)
            openFile != null -> if (openFile.changed) confirmCloseFile = true else { showPreview = false; onAction(EditBookAction.CloseFile) }
            else -> confirmLeave = true
        }
    }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Leave without saving?") },
            text = { Text("Your changes to the book have not been saved to the library.") },
            confirmButton = { TextButton(onClick = { confirmLeave = false; onBack() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Keep editing") } },
        )
    }
    if (confirmCloseFile) {
        AlertDialog(
            onDismissRequest = { confirmCloseFile = false },
            title = { Text("Close without applying?") },
            text = { Text("Your edits to this file will be lost.") },
            confirmButton = { TextButton(onClick = { confirmCloseFile = false; showPreview = false; onAction(EditBookAction.CloseFile) }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmCloseFile = false }) { Text("Keep editing") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            when {
                                tocEntries != null -> "Table of contents"
                                openFile != null -> openFile.name
                                else -> "Edit book"
                            },
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (ready != null) {
                            Text(
                                ready.title + if (ready.unsaved) " · unsaved" else "",
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    when {
                        tocEntries != null -> IconButton(onClick = { onAction(EditBookAction.CloseToc) }) { Icon(Icons.Default.Close, contentDescription = "Close the table of contents") }
                        openFile != null -> IconButton(onClick = {
                            if (openFile.changed) confirmCloseFile = true else { showPreview = false; onAction(EditBookAction.CloseFile) }
                        }) { Icon(Icons.Default.Close, contentDescription = "Close the file") }
                        else -> IconButton(onClick = { if (ready?.unsaved == true) confirmLeave = true else onBack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                actions = {
                    when {
                        ready == null -> {}
                        tocEntries != null -> TextButton(onClick = { onAction(EditBookAction.ApplyToc) }) { Text("Apply") }
                        openFile != null -> {
                            IconButton(onClick = { showPreview = !showPreview }) {
                                Icon(if (showPreview) Icons.Default.Edit else Icons.Default.Visibility, contentDescription = if (showPreview) "Edit" else "Preview")
                            }
                            IconButton(onClick = { onAction(EditBookAction.ApplyText) }, enabled = openFile.changed) {
                                Icon(Icons.Default.Check, contentDescription = "Apply")
                            }
                        }
                        else -> {
                            IconButton(onClick = { onAction(EditBookAction.OpenToc) }) {
                                Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Table of contents")
                            }
                            IconButton(onClick = { onAction(EditBookAction.Save) }, enabled = ready.unsaved && !ready.saving) {
                                Icon(Icons.Default.Save, contentDescription = "Save")
                            }
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (state) {
                EditBookUiState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                is EditBookUiState.Error -> Text(state.message, color = MaterialTheme.colorScheme.error, modifier = Modifier.align(Alignment.Center).padding(24.dp))
                is EditBookUiState.Ready -> Column(Modifier.fillMaxSize()) {
                    if (state.saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                    when {
                        state.toc != null -> TocEditor(state.toc, onAction)
                        state.open != null -> FileEditor(state.open, showPreview, onAction, preview)
                        else -> FileList(state.files, onAction, referrers)
                    }
                }
            }
        }
    }
}

private fun sizeText(bytes: Int) = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1048576.0)
}

@Composable
private fun FileList(files: List<BookFile>, onAction: (EditBookAction) -> Unit, referrers: (String) -> List<String>) {
    var renaming by remember { mutableStateOf<BookFile?>(null) }
    var deleting by remember { mutableStateOf<Pair<BookFile, List<String>>?>(null) }
    renaming?.let { f ->
        var newPath by rememberSaveable(f.path) { mutableStateOf(f.path) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename ${f.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        newPath, { newPath = it }, label = { Text("Path in the book") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                    )
                    Text("Links to this file in the text, styles and table of contents are updated.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(enabled = newPath.isNotBlank() && newPath != f.path, onClick = {
                    renaming = null
                    onAction(EditBookAction.Rename(f.path, newPath.trim()))
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { (f, refs) ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${f.name}?") },
            text = {
                Text(
                    if (refs.isEmpty()) "Nothing in the book refers to this file."
                    else "Still used by: ${refs.joinToString(", ") { it.substringAfterLast('/') }}. Those links will no longer work.",
                )
            },
            confirmButton = { TextButton(onClick = { deleting = null; onAction(EditBookAction.Delete(f.path)) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }

    LazyColumn(Modifier.fillMaxSize()) {
        var group: BookFile.Group? = null
        files.forEachIndexed { i, f ->
            if (f.group != group) {
                group = f.group
                item(key = "group-${f.group}") {
                    Text(
                        f.group.label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                    )
                }
            }
            item(key = f.path) {
                var menu by remember { mutableStateOf(false) }
                ListItem(
                    headlineContent = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Text(
                            listOfNotNull(f.path.substringBeforeLast('/', "").ifEmpty { null }, sizeText(f.size), f.spineIndex?.let { "reading order ${it + 1}" })
                                .joinToString(" · "),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    },
                    trailingContent = {
                        if (f.protected) Icon(Icons.Default.Lock, contentDescription = "Cannot be renamed or deleted")
                        else Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Actions for ${f.name}") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("Rename…") }, onClick = { menu = false; renaming = f })
                                DropdownMenuItem(text = { Text("Delete…") }, onClick = { menu = false; deleting = f to referrers(f.path) })
                            }
                        }
                    },
                    modifier = Modifier.clickable(enabled = f.editable) { onAction(EditBookAction.Open(f.path)) },
                )
                if (i < files.lastIndex && files[i + 1].group == f.group) HorizontalDivider()
            }
        }
    }
}

@Composable
private fun FileEditor(
    file: OpenFile,
    showPreview: Boolean,
    onAction: (EditBookAction) -> Unit,
    preview: @Composable (String, String) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        file.error?.let {
            Text(
                "Not saved: $it", color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(8.dp),
            )
        }
        if (showPreview && file.path.substringAfterLast('.').lowercase() in setOf("xhtml", "html", "htm", "svg")) {
            preview(file.path, file.text)
        } else {
            if (showPreview) Text("No preview for this kind of file.", modifier = Modifier.padding(16.dp))
            TextField(
                value = file.text,
                onValueChange = { onAction(EditBookAction.ChangeText(it)) },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun TocEditor(entries: List<TocEntry>, onAction: (EditBookAction) -> Unit) {
    fun change(list: List<TocEntry>) = onAction(EditBookAction.ChangeToc(list))
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onAction(EditBookAction.TocFromHeadings) }) { Text("From headings") }
        }
        if (entries.isEmpty()) Text("No entries. “From headings” builds them from the chapters.", modifier = Modifier.padding(16.dp))
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(entries) { i, e ->
                Row(Modifier.fillMaxWidth().padding(start = (8 + 20 * (e.level - 1)).dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        OutlinedTextField(
                            e.title, { t -> change(entries.toMutableList().also { it[i] = e.copy(title = t) }) },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                        Text(e.target.substringAfterLast('/'), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(enabled = e.level > 1, onClick = { change(entries.toMutableList().also { it[i] = e.copy(level = e.level - 1) }) }) {
                        Icon(Icons.AutoMirrored.Filled.FormatIndentDecrease, contentDescription = "Less indented")
                    }
                    IconButton(enabled = i > 0 && e.level <= entries[i - 1].level, onClick = { change(entries.toMutableList().also { it[i] = e.copy(level = e.level + 1) }) }) {
                        Icon(Icons.AutoMirrored.Filled.FormatIndentIncrease, contentDescription = "More indented")
                    }
                    Column {
                        IconButton(enabled = i > 0, onClick = { change(entries.toMutableList().also { it.add(i - 1, it.removeAt(i)) }) }) {
                            Icon(Icons.Default.ArrowUpward, contentDescription = "Move up")
                        }
                        IconButton(enabled = i < entries.lastIndex, onClick = { change(entries.toMutableList().also { it.add(i + 1, it.removeAt(i)) }) }) {
                            Icon(Icons.Default.ArrowDownward, contentDescription = "Move down")
                        }
                    }
                    IconButton(onClick = { change(entries.toMutableList().also { it.removeAt(i) }) }) {
                        Icon(Icons.Default.Delete, contentDescription = "Remove entry")
                    }
                }
                Spacer(Modifier.width(4.dp))
            }
        }
    }
}

private const val PREVIEW_HOST = "book.invalid"

/**
 * Shows a chapter as a reader would: the WebView loads it from a made-up address and every
 * file it asks for (styles, images, fonts) is served from the book in memory. Scripts are off
 * and nothing outside the book is loaded.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun BookPreview(path: String, version: String, resource: (String) -> Pair<ByteArray, String>?) {
    AndroidView(
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                        val url = request.url
                        val found = if (url.host == PREVIEW_HOST) url.path?.removePrefix("/")?.let(resource) else null
                        return if (found == null) {
                            WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                        } else {
                            WebResourceResponse(found.second, "utf-8", ByteArrayInputStream(found.first))
                        }
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.host != PREVIEW_HOST
                }
            }
        },
        update = { web ->
            val url = Uri.Builder().scheme("https").authority(PREVIEW_HOST).path(path).build().toString()
            if (web.tag != version || web.url != url) {
                web.tag = version
                web.loadUrl(url)
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}
