package net.calibredroid.ui.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.calibredroid.data.LibraryRepository
import net.calibredroid.local.CategoryField
import net.calibredroid.local.CategoryItem
import net.calibredroid.local.LibrarySearch

/** Categories shown in the browser, in calibre's Tag browser order. */
val BROWSE_FIELDS = listOf(CategoryField.AUTHORS, CategoryField.SERIES, CategoryField.TAGS, CategoryField.PUBLISHER, CategoryField.LANGUAGES)

sealed interface BrowseItems {
    data object Loading : BrowseItems
    data class Success(val items: List<CategoryItem>) : BrowseItems
    data class Error(val message: String) : BrowseItems
}

data class BrowseUiState(
    val field: CategoryField = CategoryField.AUTHORS,
    val filter: String = "",
    val items: BrowseItems = BrowseItems.Loading,
) {
    /** Items whose name contains the filter (case and accents ignored). */
    val visible: List<CategoryItem>
        get() {
            val all = (items as? BrowseItems.Success)?.items ?: return emptyList()
            if (filter.isBlank()) return all
            val f = LibrarySearch.fold(filter.trim())
            return all.filter { f in LibrarySearch.fold(it.name) }
        }
}

sealed interface BrowseAction {
    data class SelectField(val field: CategoryField) : BrowseAction
    data class SetFilter(val filter: String) : BrowseAction
    data object Retry : BrowseAction
}

/** Lists the authors, series, tags… of a library; picking one searches for its books. */
class BrowseViewModel(
    private val repository: () -> LibraryRepository?,
    private val libraryId: String,
    /** Only the books of this virtual library are counted. */
    private val virtualLibrary: String? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(BrowseUiState())
    val uiState: StateFlow<BrowseUiState> = _state.asStateFlow()

    private val cache = HashMap<CategoryField, List<CategoryItem>>()
    private var job: Job? = null

    init { load() }

    fun onAction(action: BrowseAction) = when (action) {
        is BrowseAction.SelectField -> {
            _state.update { it.copy(field = action.field, filter = "") }
            load()
        }
        is BrowseAction.SetFilter -> _state.update { it.copy(filter = action.filter) }
        BrowseAction.Retry -> load()
    }

    private fun load() {
        val field = _state.value.field
        cache[field]?.let { items -> _state.update { it.copy(items = BrowseItems.Success(items)) }; return }
        val repo = repository() ?: run {
            _state.update { it.copy(items = BrowseItems.Error("No library")) }
            return
        }
        job?.cancel()
        _state.update { it.copy(items = BrowseItems.Loading) }
        job = viewModelScope.launch {
            val result = try {
                BrowseItems.Success(repo.categoryItems(libraryId, field, virtualLibrary).also { cache[field] = it })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                BrowseItems.Error(e.message ?: "Could not load ${field.label.lowercase()}")
            }
            _state.update { if (it.field == field) it.copy(items = result) else it }
        }
    }

    companion object {
        /** The library search that shows the books of [item]. */
        fun queryFor(field: CategoryField, item: CategoryItem) = field.query(item.name)
    }
}
