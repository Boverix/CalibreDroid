package net.calibredroid.ui

import net.calibredroid.local.CategoryField
import net.calibredroid.local.CategoryItem
import net.calibredroid.testing.FakeLibraryRepository
import net.calibredroid.testing.MainDispatcherRule
import net.calibredroid.testing.testBook
import net.calibredroid.ui.browse.BrowseAction
import net.calibredroid.ui.browse.BrowseItems
import net.calibredroid.ui.browse.BrowseViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BrowseViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val repo = FakeLibraryRepository(books = mapOf("Main" to listOf(testBook(1), testBook(2), testBook(3).let {
        it.copy(meta = it.meta.copy(authors = listOf("Élodie Dupré")))
    })))

    @Test
    fun loadsAuthorsAndFilters() {
        val vm = BrowseViewModel({ repo }, "Main")
        val s = vm.uiState.value
        assertEquals(CategoryField.AUTHORS, s.field)
        assertEquals(listOf("Author 1", "Author 2", "Élodie Dupré"), s.visible.map { it.name })

        vm.onAction(BrowseAction.SetFilter("elodie")) // accents ignored
        assertEquals(listOf("Élodie Dupré"), vm.uiState.value.visible.map { it.name })

        vm.onAction(BrowseAction.SelectField(CategoryField.TAGS))
        assertEquals("", vm.uiState.value.filter)
        assertEquals(BrowseItems.Success(emptyList()), vm.uiState.value.items)
        assertEquals("authors:\"=Élodie Dupré\"", BrowseViewModel.queryFor(CategoryField.AUTHORS, CategoryItem("Élodie Dupré", 1, 0.0)))
    }

    @Test
    fun errorsCanBeRetried() {
        repo.failWith = "Server unreachable"
        val vm = BrowseViewModel({ repo }, "Main")
        assertEquals(BrowseItems.Error("Server unreachable"), vm.uiState.value.items)
        repo.failWith = null
        vm.onAction(BrowseAction.Retry)
        assertTrue(vm.uiState.value.items is BrowseItems.Success)
    }
}
