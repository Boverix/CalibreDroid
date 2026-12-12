package net.calibredroid.ui.fts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.calibredroid.local.LocalLibrary
import net.calibredroid.local.SearchSyntaxException
import net.calibredroid.local.fts.FtsStatus
import net.calibredroid.local.fts.FullTextIndex

data class TextMatch(val bookId: Int, val title: String, val authors: List<String>, val format: String, val snippet: String)

data class FullTextUiState(
    val query: String = "",
    val virtualLibrary: String? = null,
    val searching: Boolean = false,
    /** null until the first search */
    val results: List<TextMatch>? = null,
    val status: FtsStatus = FtsStatus(),
    val error: String? = null,
)

sealed interface FullTextAction {
    data class QueryChanged(val query: String) : FullTextAction
    data object Search : FullTextAction
}

/** Searches the text of the books on this phone (the full-text index). */
class FullTextViewModel(
    private val library: LocalLibrary,
    private val index: FullTextIndex,
    virtualLibrary: String? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _state = MutableStateFlow(FullTextUiState(virtualLibrary = virtualLibrary, status = index.status.value))
    val uiState: StateFlow<FullTextUiState> = _state.asStateFlow()
    private var job: Job? = null

    init {
        viewModelScope.launch { index.status.collect { st -> _state.update { it.copy(status = st) } } }
    }

    fun onAction(action: FullTextAction) {
        when (action) {
            is FullTextAction.QueryChanged -> _state.update { it.copy(query = action.query) }
            FullTextAction.Search -> search()
        }
    }

    private fun search() {
        val s = _state.value
        if (s.query.isBlank()) return
        job?.cancel()
        _state.update { it.copy(searching = true, error = null) }
        job = viewModelScope.launch {
            try {
                val results = withContext(io) {
                    val restrict = s.virtualLibrary?.let { library.search("", "title", true, it).toSet() }
                    index.search(s.query, restrict).mapNotNull { m ->
                        val r = library.get(m.bookId) ?: return@mapNotNull null
                        TextMatch(m.bookId, r.title, r.authors, m.format, m.snippets.firstOrNull().orEmpty())
                    }
                }
                _state.update { it.copy(searching = false, results = results) }
            } catch (e: SearchSyntaxException) {
                _state.update { it.copy(searching = false, error = e.message) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update { it.copy(searching = false, error = "The search failed: ${e.message}") }
            }
        }
    }
}
