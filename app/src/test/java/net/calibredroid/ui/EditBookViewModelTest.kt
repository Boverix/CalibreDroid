package net.calibredroid.ui

import net.calibredroid.local.AddResult
import net.calibredroid.local.LocalLibrary
import net.calibredroid.local.epub.EpubBook
import net.calibredroid.local.epub.EpubToc
import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.MainDispatcherRule
import net.calibredroid.testing.TestEpubs
import net.calibredroid.ui.editbook.EditBookAction
import net.calibredroid.ui.editbook.EditBookEvent
import net.calibredroid.ui.editbook.EditBookUiState
import net.calibredroid.ui.editbook.EditBookViewModel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EditBookViewModelTest {
    @get:Rule val main = MainDispatcherRule()
    @get:Rule val tmp = TemporaryFolder()
    private val library by lazy { LocalLibrary(tmp.root.resolve("lib"), FakeImageTools()) }

    private fun setUp(): Pair<Int, EditBookViewModel> {
        val id = (library.add("t.epub", TestEpubs.epub3().inputStream()) as AddResult.Added).id
        return id to EditBookViewModel(library, id, "epub", io = main.dispatcher)
    }

    private val EditBookViewModel.ready get() = uiState.value as EditBookUiState.Ready
    private fun EditBookViewModel.message() = (event.value as? EditBookEvent.Message)?.text.also { eventHandled() }

    @Test fun opensTheBookAndListsItsFiles() {
        val (_, vm) = setUp()
        val files = vm.ready.files.map { it.path }
        assertTrue("OEBPS/text/ch2.xhtml" in files)
        assertTrue(vm.ready.files.first { it.path == "OEBPS/content.opf" }.protected)
        assertFalse(vm.ready.unsaved)
    }

    @Test fun badXmlIsNotAppliedAndGoodXmlIsSaved() {
        val (id, vm) = setUp()
        val path = "OEBPS/text/ch2.xhtml"
        vm.onAction(EditBookAction.Open(path))
        val text = vm.ready.open!!.text
        vm.onAction(EditBookAction.ChangeText(text.replace("</body>", "<p>unclosed</body>")))
        vm.onAction(EditBookAction.ApplyText)
        assertNotNull(vm.ready.open!!.error)
        assertFalse(vm.ready.unsaved)

        val edited = text.replace("</body>", "<p>An added line</p></body>")
        vm.onAction(EditBookAction.ChangeText(edited))
        // The preview sees the text being edited before it is applied.
        assertEquals(edited, vm.resource(path)!!.first.decodeToString())
        vm.onAction(EditBookAction.ApplyText)
        assertNull(vm.ready.open!!.error)
        assertTrue(vm.ready.unsaved)

        vm.onAction(EditBookAction.Save)
        assertFalse(vm.ready.unsaved)
        assertTrue(vm.message()!!.startsWith("Saved"))
        val saved = EpubBook.open(library.formatFile(id, "epub")!!)
        assertTrue(saved.text(path)!!.contains("An added line"))
        assertArrayEquals(TestEpubs.epub3(), library.originalFile(id, "epub")!!.readBytes())
    }

    @Test fun renameUpdatesLinksAndDeleteWarnsAboutReferrers() {
        val (id, vm) = setUp()
        assertEquals(listOf("OEBPS/text/chapter 1.xhtml"), vm.referrers("OEBPS/images/map.png"))
        vm.onAction(EditBookAction.Rename("OEBPS/images/map.png", "OEBPS/images/world.png"))
        assertTrue(vm.message()!!.startsWith("Renamed"))
        vm.onAction(EditBookAction.Delete("OEBPS/images/stray.png"))
        vm.onAction(EditBookAction.Save)
        val saved = EpubBook.open(library.formatFile(id, "epub")!!)
        assertTrue(saved.text("OEBPS/text/chapter 1.xhtml")!!.contains("../images/world.png"))
        assertFalse(saved.contains("OEBPS/images/stray.png"))
        assertFalse(saved.contains("OEBPS/images/map.png"))
    }

    @Test fun renameToAnExistingFileIsRefused() {
        val (_, vm) = setUp()
        vm.onAction(EditBookAction.Rename("OEBPS/images/map.png", "OEBPS/images/stray.png"))
        assertTrue(vm.message()!!.startsWith("Could not rename"))
        assertFalse(vm.ready.unsaved)
    }

    @Test fun tableOfContentsIsEditedAndWritten() {
        val (id, vm) = setUp()
        vm.onAction(EditBookAction.OpenToc)
        val toc = vm.ready.toc!!
        assertTrue(toc.isNotEmpty())
        vm.onAction(EditBookAction.ChangeToc(toc.mapIndexed { i, e -> e.copy(title = "Part ${i + 1}") }))
        vm.onAction(EditBookAction.ApplyToc)
        assertNull(vm.ready.toc)
        vm.onAction(EditBookAction.Save)
        val saved = EpubToc.read(EpubBook.open(library.formatFile(id, "epub")!!))
        assertEquals(toc.indices.map { "Part ${it + 1}" }, saved.map { it.title })
    }

    @Test fun missingFormatShowsAnError() {
        val (id, _) = setUp()
        val vm = EditBookViewModel(library, id, "azw3", io = main.dispatcher)
        assertTrue(vm.uiState.value is EditBookUiState.Error)
    }
}
