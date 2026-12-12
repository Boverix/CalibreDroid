package net.calibredroid.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.calibredroid.data.Book
import net.calibredroid.data.LibraryRepository
import net.calibredroid.data.LibrarySource
import net.calibredroid.data.SettingsRepository
import net.calibredroid.data.SortField
import net.calibredroid.local.BookImporter
import net.calibredroid.local.ImportSource
import net.calibredroid.local.calibre.CalibreLibraryFolder
import net.calibredroid.local.calibre.CalibreLibraryImporter

data class LibraryUiState(
    val libraries: Map<String, String> = emptyMap(),
    val libraryId: String? = null,
    val query: String = "",
    val sort: SortField = SortField.DATE_ADDED,
    val ascending: Boolean = false,
    val books: List<Book> = emptyList(),
    val total: Int = 0,
    /** Offset of the next page; books hidden from this user can make it differ from books.size. */
    val nextOffset: Int = 0,
    val loading: Boolean = false,
    val endReached: Boolean = false,
    val error: String? = null,
    /** The on-device library (books can be added, edited and shared). */
    val isLocal: Boolean = false,
    val importing: Boolean = false,
    /** Books done and total while importing a calibre library. */
    val importProgress: Pair<Int, Int>? = null,
    /** calibre's virtual libraries (name -> search) and the one shown, if any. */
    val virtualLibraries: Map<String, String> = emptyMap(),
    val virtualLibrary: String? = null,
    /** One-shot message for a snackbar, e.g. the result of an import. */
    val message: String? = null,
) {
    val libraryName: String get() = libraryId?.let { libraries[it] ?: it } ?: "Calibredroid"

    /** Virtual libraries can be created and edited for the phone library only. */
    val canEditVirtualLibraries: Boolean get() = isLocal
}

sealed interface LibraryAction {
    data class SelectLibrary(val id: String) : LibraryAction
    data class SetQuery(val query: String) : LibraryAction
    data class SetSort(val field: SortField) : LibraryAction
    data object LoadMore : LibraryAction
    data object Retry : LibraryAction
    /**
     * Add e-book files to the on-device library. [sources] is called off the main thread:
     * finding the files' names asks their apps (content providers), which can be slow.
     */
    class Import(val sources: () -> List<ImportSource>) : LibraryAction {
        constructor(sources: List<ImportSource>) : this({ sources })
    }
    /** Copy all books of a calibre library folder (with its metadata.db) into the on-device library. */
    data class ImportCalibreLibrary(val open: () -> CalibreLibraryFolder) : LibraryAction
    /** Search right away, e.g. for an author picked in the browser. */
    data class ApplyQuery(val query: String) : LibraryAction
    /** Show this phone's library, or the configured calibre server's. */
    data class SwitchSource(val source: LibrarySource) : LibraryAction
    data object MessageShown : LibraryAction
    /** Show only the books of a virtual library (null: the whole library). */
    data class SelectVirtualLibrary(val name: String?) : LibraryAction
    /** Create or change a virtual library; [previousName] when renaming or editing one. */
    data class SaveVirtualLibrary(val name: String, val search: String, val previousName: String? = null) : LibraryAction
    data class DeleteVirtualLibrary(val name: String) : LibraryAction
}

/**
 * Library list: one flat state rather than a sealed Loading/Success/Error,
 * because paging keeps showing loaded books while the next page loads or fails.
 */
class LibraryViewModel(
    private val settings: SettingsRepository,
    /** Repository for the current source; changes identity when the source or server settings change. */
    private val repository: () -> LibraryRepository?,
    private val importer: BookImporter? = null,
    private val calibreImporter: CalibreLibraryImporter? = null,
    /** Where slow lookups run (Dispatchers.IO; the test dispatcher in tests). */
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(LibraryUiState())
    val uiState: StateFlow<LibraryUiState> = _state.asStateFlow()

    fun onAction(action: LibraryAction) = when (action) {
        is LibraryAction.SelectLibrary -> selectLibrary(action.id)
        is LibraryAction.SetQuery -> setQuery(action.query)
        is LibraryAction.SetSort -> setSort(action.field)
        LibraryAction.LoadMore -> loadMore()
        LibraryAction.Retry -> retry()
        is LibraryAction.Import -> import(action)
        is LibraryAction.ImportCalibreLibrary -> importCalibreLibrary(action)
        is LibraryAction.ApplyQuery -> {
            searchDebounce?.cancel()
            _state.update { it.copy(query = action.query) }
            reload()
        }
        is LibraryAction.SwitchSource -> switchSource(action.source)
        LibraryAction.MessageShown -> _state.update { it.copy(message = null) }
        is LibraryAction.SelectVirtualLibrary -> {
            _state.update { it.copy(virtualLibrary = action.name?.takeIf { n -> n in it.virtualLibraries }) }
            reload()
        }
        is LibraryAction.SaveVirtualLibrary -> saveVirtualLibrary(action)
        is LibraryAction.DeleteVirtualLibrary -> deleteVirtualLibrary(action.name)
    }

    private var loadJob: Job? = null
    private var searchDebounce: Job? = null
    private var changesJob: Job? = null
    /** Repository the current list came from; a change means reload everything. */
    private var loadedFor: LibraryRepository? = null

    /** Call when the screen becomes visible; reloads if the source or server settings changed. */
    fun refreshIfServerChanged() {
        val repo = repository() ?: return
        if (repo !== loadedFor) {
            loadedFor = repo
            _state.value = LibraryUiState(isLocal = repo.isLocal)
            loadLibraries()
            // Books added, edited or deleted (here, on the book page or by an import): reload.
            changesJob?.cancel()
            changesJob = viewModelScope.launch {
                repo.changes.collect { if (!_state.value.importing) reload() }
            }
        }
    }

    private fun switchSource(source: LibrarySource) {
        settings.update { it.copy(source = source) }
        refreshIfServerChanged()
    }

    private fun import(action: LibraryAction.Import) {
        val importer = importer ?: return
        viewModelScope.launch {
            val sources = try {
                withContext(io) { action.sources() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = e.message ?: "Could not open the files") }
                return@launch
            }
            if (sources.isEmpty()) return@launch
            // Books opened with or shared to the app go to the phone library, whatever is shown.
            if (!_state.value.isLocal) switchSource(LibrarySource.LOCAL)
            if (!_state.value.isLocal) return@launch
            _state.update { it.copy(importing = true, message = null) }
            val summary = importer.import(sources)
            _state.update { it.copy(importing = false, message = summary.message()) }
            reload() // once, rather than after every single book
        }
    }

    private fun importCalibreLibrary(action: LibraryAction.ImportCalibreLibrary) {
        val importer = calibreImporter ?: return
        if (!_state.value.isLocal || _state.value.importing) return
        viewModelScope.launch {
            _state.update { it.copy(importing = true, importProgress = null, message = null) }
            val message = try {
                val summary = importer.import(action.open) { done, total ->
                    _state.update { it.copy(importProgress = done to total) }
                }
                "calibre library: " + summary.message().replaceFirstChar { it.lowercase() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: "Could not import the calibre library"
            }
            _state.update { it.copy(importing = false, importProgress = null, message = message) }
            reload()
        }
    }

    private suspend fun refreshVirtualLibraries(repo: LibraryRepository, libraryId: String) {
        val vls = try {
            repo.virtualLibraries(libraryId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyMap() // Not essential: the library still works without them.
        }
        _state.update { s -> s.copy(virtualLibraries = vls, virtualLibrary = s.virtualLibrary?.takeIf { it in vls }) }
    }

    private fun saveVirtualLibrary(action: LibraryAction.SaveVirtualLibrary) {
        val repo = repository() ?: return
        val lib = _state.value.libraryId ?: return
        viewModelScope.launch {
            try {
                repo.saveVirtualLibrary(lib, action.name.trim(), action.search.trim(), action.previousName)
                refreshVirtualLibraries(repo, lib)
                _state.update { it.copy(virtualLibrary = action.name.trim(), message = "Saved the virtual library \"${action.name.trim()}\"") }
                reload()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = e.message ?: "Could not save the virtual library") }
            }
        }
    }

    private fun deleteVirtualLibrary(name: String) {
        val repo = repository() ?: return
        val lib = _state.value.libraryId ?: return
        viewModelScope.launch {
            try {
                repo.deleteVirtualLibrary(lib, name)
                refreshVirtualLibraries(repo, lib)
                reload()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = e.message ?: "Could not delete the virtual library") }
            }
        }
    }

    private fun retry() {
        _state.update { it.copy(error = null) }
        if (_state.value.libraryId == null) loadLibraries() else reload()
    }

    private fun loadLibraries() {
        val repo = repository() ?: return
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val info = repo.libraryInfo()
                val saved = settings.settings.value.libraryId
                val chosen = saved?.takeIf { it in info.libraryMap }
                    ?: info.defaultLibrary?.takeIf { it in info.libraryMap }
                    ?: info.libraryMap.keys.firstOrNull()
                _state.update { it.copy(libraries = info.libraryMap, libraryId = chosen, loading = false) }
                if (chosen != null) refreshVirtualLibraries(repo, chosen)
                reload()
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message ?: "Could not reach the server") }
            }
        }
    }

    private fun selectLibrary(id: String) {
        settings.update { it.copy(libraryId = id) }
        _state.update { it.copy(libraryId = id, query = "", virtualLibrary = null, virtualLibraries = emptyMap()) }
        reload()
        repository()?.let { repo -> viewModelScope.launch { refreshVirtualLibraries(repo, id) } }
    }

    private fun setQuery(q: String) {
        _state.update { it.copy(query = q) }
        searchDebounce?.cancel()
        searchDebounce = viewModelScope.launch {
            delay(400)
            reload()
        }
    }

    private fun setSort(field: SortField) {
        _state.update {
            if (it.sort == field) it.copy(ascending = !it.ascending)
            else it.copy(sort = field, ascending = field.defaultOrder == "asc")
        }
        reload()
    }

    private fun reload() {
        loadJob?.cancel()
        _state.update { it.copy(books = emptyList(), total = 0, nextOffset = 0, endReached = false, error = null) }
        loadMore(force = true)
    }

    private fun loadMore(force: Boolean = false) {
        val s = _state.value
        val repo = repository() ?: return
        val lib = s.libraryId ?: return
        if (!force && (s.loading || s.endReached || s.error != null)) return
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            try {
                val (result, books) = repo.searchPage(lib, s.query, s.sort, s.ascending, s.nextOffset, vl = s.virtualLibrary)
                _state.update {
                    val all = it.books + books
                    it.copy(
                        books = all,
                        total = result.totalNum,
                        nextOffset = result.offset + result.num,
                        loading = false,
                        endReached = result.num == 0 || result.offset + result.num >= result.totalNum,
                        error = result.badRestriction,
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message ?: "Could not load books") }
            }
        }
    }
}
