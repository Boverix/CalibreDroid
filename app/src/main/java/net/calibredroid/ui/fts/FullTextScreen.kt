package net.calibredroid.ui.fts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.calibredroid.local.fts.FtsStatus
import net.calibredroid.local.fts.FullTextIndex
import net.calibredroid.ui.theme.CalibredroidTheme

@Composable
fun FullTextRoute(viewModel: FullTextViewModel, onBack: () -> Unit, onOpenBook: (Int) -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    FullTextScreen(state, viewModel::onAction, onBack, onOpenBook)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullTextScreen(
    state: FullTextUiState,
    onAction: (FullTextAction) -> Unit,
    onBack: () -> Unit,
    onOpenBook: (Int) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.virtualLibrary?.let { "Search text in $it" } ?: "Search the text of books") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = state.query,
                onValueChange = { onAction(FullTextAction.QueryChanged(it)) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                singleLine = true,
                label = { Text("Words or a \"quoted phrase\"") },
                trailingIcon = {
                    IconButton(onClick = { onAction(FullTextAction.Search) }) { Icon(Icons.Default.Search, contentDescription = "Search") }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onAction(FullTextAction.Search) }),
            )
            IndexStatus(state.status)
            if (state.searching) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
            val results = state.results
            when {
                results == null -> Text(
                    "Finds books that contain the words, in any order. Accents and case are ignored; " +
                        "end a word with * to find words starting with it. EPUB, AZW3, MOBI, FB2, TXT and HTML books are searched.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
                results.isEmpty() && !state.searching -> Text("No book contains this text.", modifier = Modifier.padding(16.dp))
                else -> LazyColumn {
                    items(results, key = { it.bookId }) { m ->
                        Column(
                            Modifier.fillMaxWidth().clickable { onOpenBook(m.bookId) }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(m.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (m.authors.isNotEmpty()) {
                                Text(m.authors.joinToString(" & "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (m.snippet.isNotEmpty()) Text(highlight(m.snippet), style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun IndexStatus(st: FtsStatus) {
    if (!st.unavailable && st.complete && st.failed == 0) return
    val text = when {
        st.unavailable -> "Full-text search is not available on this device."
        !st.complete -> "Indexing the books' text: ${st.indexed + st.failed} of ${st.total}. Books not yet indexed are not found."
        else -> "${st.failed} book${if (st.failed == 1) "" else "s"} could not be indexed (for example DRM-protected or HUFF/CDIC-compressed MOBI files)."
    }
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
}

/** Makes the matched words (between the index's markers) bold. */
private fun highlight(snippet: String): AnnotatedString = buildAnnotatedString {
    var bold = false
    val chunk = StringBuilder()
    fun flush() {
        if (chunk.isEmpty()) return
        if (bold) pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
        append(chunk.toString())
        if (bold) pop()
        chunk.clear()
    }
    for (c in snippet) {
        when (c.toString()) {
            FullTextIndex.MATCH_START -> { flush(); bold = true }
            FullTextIndex.MATCH_END -> { flush(); bold = false }
            else -> chunk.append(c)
        }
    }
    flush()
}

@Preview
@Composable
private fun FullTextScreenPreview() {
    CalibredroidTheme {
        FullTextScreen(
            state = FullTextUiState(
                query = "empire",
                status = FtsStatus(indexed = 40, total = 52, running = true),
                results = listOf(TextMatch(1, "Foundation", listOf("Isaac Asimov"), "epub", "…the fall of the Galactic \u0002Empire\u0003 was…")),
            ),
            onAction = {}, onBack = {}, onOpenBook = {},
        )
    }
}
