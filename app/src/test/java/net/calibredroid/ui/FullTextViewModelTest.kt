package net.calibredroid.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.calibredroid.local.LocalLibrary
import net.calibredroid.local.fts.FullTextIndex
import net.calibredroid.local.fts.FullTextIndexer
import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.JdbcFtsDatabase
import net.calibredroid.testing.TestBooks
import net.calibredroid.ui.fts.FullTextAction
import net.calibredroid.ui.fts.FullTextViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class FullTextViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val main = UnconfinedTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(main)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun searchesTheIndex() = runTest(main) {
        val library = LocalLibrary(tmp.root.resolve("lib"), FakeImageTools())
        library.add("f.epub", TestBooks.epub().inputStream())
        library.add("p.fb2", TestBooks.fb2().inputStream())
        val index = FullTextIndex(library, JdbcFtsDatabase(tmp.root.resolve("fts.db")))
        val vm = FullTextViewModel(library, index, io = main)
        assertNull(vm.uiState.value.results)

        index.update()
        assertEquals(2, vm.uiState.value.status.total)
        assertTrue(vm.uiState.value.status.complete)
        vm.onAction(FullTextAction.QueryChanged("text"))
        vm.onAction(FullTextAction.Search)
        val r = vm.uiState.value.results!!.single()
        assertEquals("Roadside Picnic", r.title)
        assertTrue(r.snippet.contains("${FullTextIndex.MATCH_START}Text${FullTextIndex.MATCH_END}"))

        val inVl = FullTextViewModel(library, index, virtualLibrary = "Nope", io = main)
        inVl.onAction(FullTextAction.QueryChanged("text"))
        inVl.onAction(FullTextAction.Search)
        assertTrue(inVl.uiState.value.error!!.contains("Nope"))
        index.close()
    }

    @Test fun indexerFollowsLibraryChanges() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val library = LocalLibrary(tmp.root.resolve("lib"), FakeImageTools())
        library.add("f.epub", TestBooks.epub().inputStream())
        val index = FullTextIndex(library, JdbcFtsDatabase(tmp.root.resolve("fts.db")))
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        val job = FullTextIndexer(index, changes, io = dispatcher, delayMs = 1_000).start(scope)
        scope.advanceUntilIdle()
        assertEquals(1, index.status.value.indexed)

        library.add("p.fb2", TestBooks.fb2().inputStream())
        changes.tryEmit(Unit)
        scope.advanceTimeBy(500)
        scope.runCurrent()
        assertEquals(1, index.status.value.indexed) // waits for the library to settle
        scope.advanceTimeBy(1_000)
        scope.runCurrent()
        assertEquals(2, index.status.value.indexed)
        job.cancel()
        index.close()
    }
}
