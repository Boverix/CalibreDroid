package net.calibredroid.ui.book

import android.content.ActivityNotFoundException
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import net.calibredroid.local.MetadataEdit
import net.calibredroid.local.epub.PolishOptions
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import android.widget.TextView
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.text.HtmlCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import coil.compose.AsyncImage
import net.calibredroid.data.Book
import net.calibredroid.data.BookMetadata
import net.calibredroid.data.FormatMetadata
import net.calibredroid.ui.theme.CalibredroidTheme
import androidx.compose.ui.tooling.preview.Preview
import java.io.File

@Composable
fun BookRoute(
    viewModel: BookViewModel,
    imageLoader: ImageLoader?,
    /** URL or File for Coil, or null if there is no cover. */
    coverModel: Any?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Opens the book editor for a format (EPUB, KEPUB). */
    onEditBook: (String) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val event by viewModel.event.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    // Separate scope: clearing the event restarts the LaunchedEffect, which must not cancel the snackbar.
    val snackbarScope = rememberCoroutineScope()
    var polishReport by remember { mutableStateOf<List<String>?>(null) }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.onAction(BookAction.SetCover {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val bytes = input.readNBytesCompat(MAX_COVER_BYTES + 1)
                if (bytes.size > MAX_COVER_BYTES) throw java.io.IOException("The image is too large")
                bytes
            } ?: throw java.io.IOException("The image cannot be opened")
        })
    }

    LaunchedEffect(event) {
        when (val e = event) {
            is BookEvent.OpenFile -> {
                viewModel.eventHandled()
                if (!openInReader(context, e.file)) {
                    viewModel.showMessage("No app on this phone can open ${e.file.extension.uppercase()} files")
                }
            }
            is BookEvent.ShowMessage -> {
                viewModel.eventHandled()
                snackbarScope.launch { snackbar.showSnackbar(e.text) }
            }
            BookEvent.Closed -> {
                viewModel.eventHandled()
                onBack()
            }
            is BookEvent.Polished -> {
                viewModel.eventHandled()
                polishReport = e.lines
            }
            null -> Unit
        }
    }

    polishReport?.let { lines ->
        AlertDialog(
            onDismissRequest = { polishReport = null },
            title = { Text("Book polished") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    lines.forEach { Text(it) }
                    Text("The original file is kept: “Restore original” in the menu puts it back.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { polishReport = null }) { Text("OK") } },
        )
    }

    BookScreen(
        uiState = uiState,
        snackbar = snackbar,
        onBack = onBack,
        onAction = viewModel::onAction,
        modifier = modifier,
        onPickCover = { coverPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        onEditBook = onEditBook,
        cover = { coverModifier ->
            if (imageLoader != null && coverModel != null) {
                AsyncImage(
                    model = coverModel,
                    contentDescription = null,
                    imageLoader = imageLoader,
                    modifier = coverModifier,
                    contentScale = ContentScale.Crop,
                )
            } else Box(coverModifier)
        },
    )
}

/** Stateless book page: everything comes in as parameters, so it can be previewed and UI-tested. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookScreen(
    uiState: BookUiState,
    onBack: () -> Unit,
    onAction: (BookAction) -> Unit,
    modifier: Modifier = Modifier,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    onPickCover: () -> Unit = {},
    onEditBook: (String) -> Unit = {},
    cover: @Composable (Modifier) -> Unit = { Box(it) },
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var polishing by rememberSaveable { mutableStateOf<String?>(null) }
    var restoring by rememberSaveable { mutableStateOf<String?>(null) }
    val success = uiState as? BookUiState.Success
    polishing?.let { format ->
        PolishDialog(format, onDismiss = { polishing = null }) { options ->
            polishing = null
            onAction(BookAction.Polish(format, options))
        }
    }
    restoring?.let { format ->
        AlertDialog(
            onDismissRequest = { restoring = null },
            title = { Text("Restore the original ${format.uppercase()}?") },
            text = { Text("Changes made by polishing and editing are undone. The book's details stay as they are now.") },
            confirmButton = { TextButton(onClick = { restoring = null; onAction(BookAction.RestoreOriginal(format)) }) { Text("Restore") } },
            dismissButton = { TextButton(onClick = { restoring = null }) { Text("Cancel") } },
        )
    }
    if (editing && success != null) {
        EditMetadataDialog(success.book, onDismiss = { editing = false }) {
            editing = false
            onAction(BookAction.Edit(it))
        }
    }
    if (confirmDelete && success != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this book?") },
            text = { Text("“${success.book.title}” and all its files will be removed from this phone.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onAction(BookAction.DeleteBook) }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    val title = (uiState as? BookUiState.Success)?.book?.title ?: ""
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (uiState is BookUiState.Success && uiState.editable) {
                        IconButton(onClick = { editing = true }) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit metadata")
                        }
                        IconButton(onClick = { confirmDelete = true }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete book")
                        }
                        Box {
                            IconButton(onClick = { menu = true }, enabled = !uiState.working) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More")
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("Change cover") }, onClick = { menu = false; onPickCover() })
                                val many = uiState.epubFormats.size > 1
                                for (fmt in uiState.epubFormats) {
                                    val suffix = if (many) " (${fmt.uppercase()})" else ""
                                    HorizontalDivider()
                                    DropdownMenuItem(text = { Text("Polish book…$suffix") }, onClick = { menu = false; polishing = fmt })
                                    DropdownMenuItem(text = { Text("Edit book$suffix") }, onClick = { menu = false; onEditBook(fmt) })
                                    if (fmt in uiState.originals) {
                                        DropdownMenuItem(text = { Text("Restore original$suffix") }, onClick = { menu = false; restoring = fmt })
                                    }
                                }
                            }
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        when (uiState) {
            BookUiState.Loading -> Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) {
                CircularProgressIndicator()
            }
            is BookUiState.Error -> Column(
                Modifier.fillMaxSize().padding(padding).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(uiState.message, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { onAction(BookAction.Retry) }) { Text("Retry") }
            }
            is BookUiState.Success -> Column(Modifier.padding(padding)) {
                if (uiState.working) LinearProgressIndicator(Modifier.fillMaxWidth())
                BookDetails(uiState, cover, onAction, Modifier)
            }
        }
    }
}

@Composable
private fun BookDetails(
    state: BookUiState.Success,
    cover: @Composable (Modifier) -> Unit,
    onAction: (BookAction) -> Unit,
    modifier: Modifier,
) {
    val book = state.book
    val context = LocalContext.current
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row {
            cover(
                Modifier
                    .size(width = 120.dp, height = 176.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            )
            Spacer(Modifier.width(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(book.title, style = MaterialTheme.typography.titleLarge)
                Text(book.authorsText, style = MaterialTheme.typography.titleSmall)
                book.seriesText?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                book.meta.rating?.takeIf { it > 0 }?.let { r ->
                    val full = r.toInt()
                    Text("★".repeat(full) + (if (r - full >= 0.5) "½" else ""), color = MaterialTheme.colorScheme.secondary)
                }
                book.meta.publisher?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                book.meta.pubdate?.take(4)?.takeIf { it.all(Char::isDigit) && it > "0101" }?.let {
                    Text("Published $it", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        if (book.meta.formats.isEmpty()) {
            Text("This book has no e-book files in calibre.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val ordered = book.meta.formats.sortedBy { if (it == book.preferredFormat) "" else it }
        ordered.forEach { fmt ->
            val progress = state.downloading[fmt]
            val size = book.meta.formatMetadata[fmt]?.size?.let { Formatter.formatShortFileSize(context, it) }
            val isLocal = fmt in state.downloaded
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val label = buildString {
                        append(if (isLocal) "Read " else "Download ")
                        append(fmt.uppercase())
                        size?.let { append("  ·  ").append(it) }
                    }
                    val icon = if (isLocal) Icons.AutoMirrored.Filled.MenuBook else Icons.Default.Download
                    val content: @Composable () -> Unit = {
                        Icon(icon, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(label)
                    }
                    val open = { onAction(BookAction.OpenFormat(fmt)) }
                    if (fmt == book.preferredFormat) {
                        Button(onClick = open, enabled = progress == null, modifier = Modifier.weight(1f)) { content() }
                    } else {
                        OutlinedButton(onClick = open, enabled = progress == null, modifier = Modifier.weight(1f)) { content() }
                    }
                    if (progress != null) {
                        IconButton(onClick = { onAction(BookAction.CancelDownload(fmt)) }) {
                            Icon(Icons.Default.Close, contentDescription = "Cancel ${fmt.uppercase()} download")
                        }
                    } else if (isLocal && !state.editable) {
                        IconButton(onClick = { onAction(BookAction.DeleteFormat(fmt)) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Remove ${fmt.uppercase()} from this phone")
                        }
                    }
                }
                if (progress != null) {
                    if (progress < 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
            }
        }

        if (book.meta.tags.isNotEmpty()) {
            Text("Tags: " + book.meta.tags.joinToString(", "), style = MaterialTheme.typography.bodySmall)
        }
        if (book.meta.languages.isNotEmpty()) {
            Text("Languages: " + book.meta.languages.joinToString(", "), style = MaterialTheme.typography.bodySmall)
        }
        book.meta.comments?.takeIf { it.isNotBlank() }?.let { html -> HtmlText(html) }
    }
}

/** Edits the fields calibre users change most; others are kept. */
@Composable
private fun EditMetadataDialog(book: Book, onDismiss: () -> Unit, onSave: (MetadataEdit) -> Unit) {
    val m = book.meta
    var title by rememberSaveable { mutableStateOf(book.title) }
    var authors by rememberSaveable { mutableStateOf(m.authors.joinToString(" & ")) }
    var series by rememberSaveable { mutableStateOf(m.series.orEmpty()) }
    var seriesIndex by rememberSaveable {
        mutableStateOf(m.seriesIndex?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }.orEmpty())
    }
    var tags by rememberSaveable { mutableStateOf(m.tags.joinToString(", ")) }
    var publisher by rememberSaveable { mutableStateOf(m.publisher.orEmpty()) }
    var languages by rememberSaveable { mutableStateOf(m.languages.joinToString(", ")) }
    var rating by rememberSaveable { mutableStateOf(m.rating?.takeIf { it > 0 }?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }.orEmpty()) }

    val ratingValue = rating.trim().replace(',', '.').let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() }
    val indexValue = seriesIndex.trim().replace(',', '.').let { if (it.isEmpty()) null else it.toDoubleOrNull() }
    val valid = title.isNotBlank() && ratingValue != null && ratingValue in 0.0..5.0 &&
        (seriesIndex.isBlank() || indexValue != null)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit metadata") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true)
                OutlinedTextField(authors, { authors = it }, label = { Text("Authors (separate with &)") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(series, { series = it }, label = { Text("Series") }, singleLine = true, modifier = Modifier.weight(2f))
                    OutlinedTextField(
                        seriesIndex, { seriesIndex = it }, label = { Text("Number") }, singleLine = true,
                        isError = seriesIndex.isNotBlank() && indexValue == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(tags, { tags = it }, label = { Text("Tags (separate with commas)") })
                OutlinedTextField(publisher, { publisher = it }, label = { Text("Publisher") }, singleLine = true)
                OutlinedTextField(languages, { languages = it }, label = { Text("Languages (codes, e.g. en, it)") }, singleLine = true)
                OutlinedTextField(
                    rating, { rating = it }, label = { Text("Rating (0–5)") }, singleLine = true,
                    isError = ratingValue == null || ratingValue !in 0.0..5.0,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                onSave(
                    MetadataEdit(
                        title = title,
                        authors = authors.split("&").map { it.trim() },
                        series = series,
                        seriesIndex = indexValue,
                        tags = tags.split(",").map { it.trim() },
                        publisher = publisher,
                        rating = ratingValue ?: 0.0,
                        languages = languages.split(",").map { it.trim() },
                    )
                )
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private const val MAX_COVER_BYTES = 20 * 1024 * 1024

/** Reads at most [limit] bytes (InputStream.readNBytes needs Android 13). */
private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (out.size() < limit) {
        val n = read(buf, 0, minOf(buf.size, limit - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** The polish steps to run, like calibre's "Polish books" dialog. */
@Composable
private fun PolishDialog(format: String, onDismiss: () -> Unit, onPolish: (PolishOptions) -> Unit) {
    var punctuation by rememberSaveable { mutableStateOf(false) }
    var css by rememberSaveable { mutableStateOf(true) }
    var files by rememberSaveable { mutableStateOf(true) }
    var toc by rememberSaveable { mutableStateOf(false) }
    val options = PolishOptions(smartenPunctuation = punctuation, removeUnusedCss = css, removeUnusedFiles = files, rebuildToc = toc)
    @Composable
    fun Step(checked: Boolean, onChange: (Boolean) -> Unit, title: String, detail: String) {
        Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.Top) {
            Checkbox(checked = checked, onCheckedChange = onChange)
            Column(Modifier.padding(top = 12.dp)) {
                Text(title)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Polish ${format.uppercase()}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Step(css, { css = it }, "Remove unused CSS rules", "Style rules for classes, ids and elements the book never uses.")
                Step(files, { files = it }, "Remove unused files", "Images, fonts and stylesheets nothing in the book refers to.")
                Step(punctuation, { punctuation = it }, "Smarten punctuation", "Curly quotes and apostrophes, dashes and ellipses in the text.")
                Step(toc, { toc = it }, "Rebuild table of contents", "From the chapters' headings (h1–h3), replacing the current one.")
                Spacer(Modifier.height(8.dp))
                Text(
                    "The book's details and cover are written into the file on every save. The original file is kept the first time.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(enabled = options.any, onClick = { onPolish(options) }) { Text("Polish") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** calibre stores descriptions as HTML; render it with the platform TextView. */
@Composable
private fun HtmlText(html: String) {
    val color = MaterialTheme.colorScheme.onSurface.toArgb()
    AndroidView(
        factory = { TextView(it) },
        update = {
            it.setTextColor(color)
            it.textSize = 15f
            it.text = HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_COMPACT)
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

private val EBOOK_MIME_TYPES = mapOf(
    "epub" to "application/epub+zip",
    "kepub" to "application/epub+zip",
    "pdf" to "application/pdf",
    "mobi" to "application/x-mobipocket-ebook",
    "azw" to "application/vnd.amazon.ebook",
    "azw3" to "application/vnd.amazon.ebook",
    "fb2" to "application/x-fictionbook+xml",
    "djvu" to "image/vnd.djvu",
    "cbz" to "application/vnd.comicbook+zip",
    "cbr" to "application/vnd.comicbook-rar",
    "txt" to "text/plain",
    "rtf" to "application/rtf",
    "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "html" to "text/html",
    "htmlz" to "application/zip",
)

/** Hands the file to an installed reader app. Returns false if none can open it. */
private fun openInReader(context: Context, file: File): Boolean {
    val ext = file.extension.lowercase()
    val mime = EBOOK_MIME_TYPES[ext]
        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        ?: "application/octet-stream"
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return try {
        // Started directly (not via a chooser) so that "no reader installed" surfaces as
        // ActivityNotFoundException; Android shows its own picker when several apps match.
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

// ---- Previews ----------------------------------------------------------------

private val previewBook = Book(
    id = 1,
    meta = BookMetadata(
        title = "Foundation",
        authors = listOf("Isaac Asimov"),
        series = "Foundation",
        seriesIndex = 1.0,
        tags = listOf("Science Fiction", "Classic"),
        comments = "<p>The first novel of the <b>Foundation</b> series.</p>",
        rating = 4.5,
        pubdate = "1951-05-01T00:00:00+00:00",
        formats = listOf("epub", "pdf"),
        formatMetadata = mapOf("epub" to FormatMetadata(size = 412_000), "pdf" to FormatMetadata(size = 2_300_000)),
        mainFormat = mapOf("epub" to "/get/epub/1/Calibre_Library"),
    ),
)

@Preview(name = "Book")
@Composable
private fun BookScreenPreview() {
    CalibredroidTheme {
        BookScreen(
            uiState = BookUiState.Success(previewBook, downloaded = setOf("epub"), downloading = mapOf("pdf" to 0.4f)),
            onBack = {},
            onAction = {},
        )
    }
}

@Preview(name = "Book error")
@Composable
private fun BookScreenErrorPreview() {
    CalibredroidTheme {
        BookScreen(uiState = BookUiState.Error("Wrong username or password"), onBack = {}, onAction = {})
    }
}
