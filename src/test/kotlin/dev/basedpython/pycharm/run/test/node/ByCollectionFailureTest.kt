package dev.basedpython.pycharm.run.test.node

import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.HyperlinkLabel
import dev.basedpython.pycharm.lsp.ext.ByTestCollectionOutput
import dev.basedpython.pycharm.lsp.ext.ByTestCollectionOutputParams
import dev.basedpython.pycharm.lsp.ext.ByTestItemsParams
import dev.basedpython.pycharm.lsp.ext.ByTestItemsResponse
import dev.basedpython.pycharm.run.model.ByCollectionOutputAnswer
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByReplies
import dev.basedpython.pycharm.run.model.ByTestCollectionFacts
import dev.basedpython.pycharm.run.model.ByTestFileError
import dev.basedpython.pycharm.run.model.ByTestItemsSyncTest
import dev.basedpython.pycharm.run.model.ByTestTopError
import dev.basedpython.pycharm.run.test.ByTestCollection
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import kotlinx.coroutines.delay
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Container
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The *basedpython Tests* window over what a real `by` answered (`by-replies/test-collection-output.json`
 * and `test-items-errors.json`): the banner saying a collection failed because of an error, its link and
 * the toolbar's *View Collection Output* showing what `by/testCollectionOutput` answered, always asked with
 * a uri, and *Refresh* having `by` collect again.
 *
 * Each recorded project is written out for real, and its answer given with its files' uris, so the
 * answer goes the way a live one does: through the program model to the tree.
 */
@TestFixtures
class ByCollectionFailureTest {

    private val fixture by codeInsightFixture()

    private val model get() = ByProgramModel.getInstance(fixture.project)
    private val service get() = ByTestNodeService.getInstance(fixture.project)
    private val settings get() = BasedPythonSettings.getInstance(fixture.project)

    @TempDir
    lateinit var dir: Path

    @AfterEach
    fun reset() = onEdt {
        FileEditorManager.getInstance(fixture.project).openFiles.forEach { FileEditorManager.getInstance(fixture.project).closeFile(it) }
        model.forgetAll()
        settings.testCollection = ByTestCollection.PYTEST
    }

    /** A recorded project written under [dir], and the answer about it with its files' real uris. */
    private class Written(val root: Path, val items: ByTestItemsResponse) {
        fun file(path: String): VirtualFile = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(path)))
    }

    private fun write(name: String, files: Map<String, String>, items: ByTestItemsResponse): Written {
        val root = dir.resolve(name)
        for ((path, text) in files) {
            Files.createDirectories(root.resolve(path).parent)
            Files.writeString(root.resolve(path), text)
        }
        val gson = MessageJsonHandler(emptyMap()).gson
        val uri = root.toUri().toString().removeSuffix("/") + "/"
        val answer = gson.fromJson(gson.toJson(items).replace("file:///probe/", uri), ByTestItemsResponse::class.java)
        return Written(root, answer)
    }

    private fun outputProbe(name: String): Written = ByReplies.outputProbe(name).let { write(name, it.files, it.items) }

    private fun errorProbe(name: String): Written = ByReplies.errorProbe(name).let { write(name, it.files, it.answer) }

    /** A `by` answering `by/testItems` with [items] and `by/testCollectionOutput` with [output]. */
    private fun by(
        items: ByTestItemsResponse,
        notifies: Boolean = true,
        output: ((ByTestCollectionOutputParams) -> CompletableFuture<ByTestCollectionOutput?>)? = null,
    ) = ByTestItemsSyncTest.FakeTestItemsBy(fixture.project, notifies, output) { CompletableFuture.completedFuture(items) }

    /** Has the model take [written]'s answer from a `by` as it would a live one's, and the tree show it. */
    private suspend fun show(written: Written, output: ((ByTestCollectionOutputParams) -> CompletableFuture<ByTestCollectionOutput?>)? = null) =
        by(written.items, output = output).also {
            model.forgetAll()
            model.answerTestsWith(it)
            model.refreshTestsNow()
            service.showStatic()
        }

    private fun <T> withPanel(body: (ByTestNodePanel) -> T): T {
        val panel = ByTestNodePanel(fixture.project)
        try {
            return body(panel)
        } finally {
            Disposer.dispose(panel)
        }
    }

    private fun <T> find(root: Container, type: Class<T>): T? {
        for (component in root.components) {
            if (type.isInstance(component)) return type.cast(component)
            if (component is Container) find(component, type)?.let { return it }
        }
        return null
    }

    private fun banner(panel: ByTestNodePanel): EditorNotificationPanel = checkNotNull(find(panel, EditorNotificationPanel::class.java))

    /** What the banner says, or null when it is hidden. */
    private suspend fun bannerOf(written: Written): String? {
        show(written)
        return withPanel { panel -> banner(panel).takeIf { it.isVisible }?.text }
    }

    private suspend fun until(timeout: Duration = 10.seconds, condition: () -> Boolean) {
        val start = TimeSource.Monotonic.markNow()
        while (!condition()) {
            check(start.elapsedNow() < timeout) { "not within $timeout" }
            delay(10.milliseconds)
        }
    }

    /** The text of the open *View Collection Output* tab, once there is one. */
    private suspend fun outputTab(): String {
        var text: String? = null
        until {
            val file = FileEditorManager.getInstance(fixture.project).openFiles.firstOrNull { it.name == ByCollectionOutput.FILE_NAME }
            text = file?.let { FileDocumentManager.getInstance().getDocument(it)?.text }
            text != null
        }
        return checkNotNull(text)
    }

    // ---- the banner -------------------------------------------------------------------------------

    @Test
    fun `the banner says a collection failed because of an error, of each recorded answer that did, and nothing of one that did not`() = onEdt {
        // Its first line; the recorded path is the probe's, as only the answer's uris are this project's.
        assertEquals(
            "Collection failed, so these tests are read from the text: pytest stopped before it collected anything: " +
                "ImportError while loading conftest '/probe/tests/conftest.by'.",
            bannerOf(outputProbe("broken-conftest")),
        )
        assertEquals("Collection failed due to an error", bannerOf(outputProbe("broken-import")))
        // pytest refused a file, and what is no file's: a -k it cannot read.
        assertEquals("Collection failed due to an error", bannerOf(errorProbe("bad-k")))
        // A collection that went well, one of a project by check reports an error in, and one whose output by cut.
        assertEquals(null, bannerOf(outputProbe("clean")))
        assertEquals(null, bannerOf(outputProbe("check-error")))
        assertEquals(null, bannerOf(outputProbe("cut")))
        // An error by read from the text is no collection's: there is nothing collected to show.
        assertEquals(null, bannerOf(errorProbe("errors-static")))
    }

    /** What fails a collection, each alone: never `by collect-tests`' exit status, which is 0 for all of them. */
    @Test
    fun `a collection failed when pytest could not collect, refused what is no file's, or refused a file it collected`() {
        val file = LightVirtualFile("test_x.py")
        assertFalse(ByTestCollectionFacts().failed)
        assertTrue(ByTestCollectionFacts(unavailable = "pytest stopped before it collected anything: boom").failed)
        assertTrue(ByTestCollectionFacts(errors = listOf(ByTestTopError(null, "Unknown config option: no_such_key"))).failed)
        assertTrue(ByTestCollectionFacts(fileErrors = mapOf(file to listOf(ByTestFileError("ImportError")))).failed)
        assertEquals(file, ByTestCollectionFacts(fileErrors = mapOf(file to listOf(ByTestFileError("ImportError")))).failedAt)
        // Read from the text: by check proves pytest would refuse it, and nothing was collected.
        assertFalse(ByTestCollectionFacts(fileErrors = mapOf(file to listOf(ByTestFileError("invalid-parametrize", collected = false)))).failed)
        assertTrue(ByTestCollectionFacts(collecting = true, unsaved = setOf(file)).let { !it.failed && it.failedAt == null })
    }

    @Test
    fun `a conftest that fails to load has the banner's tooltip say all of why`() = onEdt {
        show(outputProbe("broken-conftest"))
        withPanel { panel ->
            val tooltip = banner(panel).toolTipText.orEmpty()
            assertTrue("SyntaxError: Expected a parameter or the end of the parameter list" in tooltip, tooltip)
        }
    }

    @Test
    fun `the banner's link opens what the collection of the failing file's project wrote`() = onEdt {
        val written = outputProbe("broken-import")
        val recorded = ByReplies.outputProbe("broken-import").output
        val by = show(written) { CompletableFuture.completedFuture(recorded) }
        withPanel { panel ->
            val link = checkNotNull(find(banner(panel), HyperlinkLabel::class.java))
            assertEquals("Show collection output", link.text)
            link.doClick()
        }
        val text = outputTab()

        // The file pytest refused, so by answers for its project, whatever the workspace holds.
        assertEquals(listOf(by.descriptor.getFileUri(written.file("tests/test_uses.by"))), by.askedOutput.map { it.uri })
        assertEquals(ByCollectionOutput.render(ByCollectionOutputAnswer.Wrote(recorded), static = false), text)
        assertTrue("ERROR tests/test_uses.by" in text, text)
    }

    // ---- View Collection Output -------------------------------------------------------------------

    @Test
    fun `View Collection Output is on the toolbar and shows a collection that went well, asked about the first test file`() = onEdt {
        val written = outputProbe("clean")
        val recorded = ByReplies.outputProbe("clean").output
        val by = show(written) { CompletableFuture.completedFuture(recorded) }
        withPanel { panel ->
            val toolbar = panel.toolbar as ActionToolbarImpl
            PlatformTestUtil.waitForFuture(toolbar.updateActionsAsync())
            val action = toolbar.actions.single { it is ByShowCollectionOutputAction }
            val event = AnActionEvent.createEvent(
                SimpleDataContext.getProjectContext(fixture.project), action.templatePresentation.clone(), "test", ActionUiKind.TOOLBAR, null,
            )
            action.update(event)
            assertTrue(event.presentation.isEnabledAndVisible)
            action.actionPerformed(event)
        }
        val text = outputTab()

        assertEquals(listOf(by.descriptor.getFileUri(written.file("tests/test_calc.by"))), by.askedOutput.map { it.uri })
        assertTrue(Regex("""\n2 tests collected in \d\.\d\ds\n$""").containsMatchIn(text), text)
    }

    @Test
    fun `View Collection Output says when no collection has finished, and when by has no such request`() = onEdt {
        val written = outputProbe("clean")
        show(written) { CompletableFuture.completedFuture(null) }
        assertTrue(service.collectionOutputText().startsWith("No collection of this project has finished yet."))

        show(written)
        assertEquals(ByCollectionOutput.render(ByCollectionOutputAnswer.Unsupported, static = false), service.collectionOutputText())

        settings.testCollection = ByTestCollection.STATIC
        show(written) { CompletableFuture.completedFuture(null) }
        assertTrue("by collects nothing" in service.collectionOutputText())
    }

    @Test
    fun `View Collection Output asks about the file it is given, and with no by running says so`() = onEdt {
        val written = outputProbe("cut")
        val recorded = ByReplies.outputProbe("cut").output
        val by = show(written) { CompletableFuture.completedFuture(recorded) }
        val noise = written.file("tests/noise.by")

        val text = service.collectionOutputText(noise)

        assertEquals(by.descriptor.getFileUri(noise), by.askedOutput.single().uri)
        assertTrue("a line \"… N bytes cut …\" marks where the rest was" in text, text)

        model.answerTestsWith(null)
        assertEquals("by is not running, so there is no collection to show.", service.collectionOutputText(noise))
    }

    @Test
    fun `the request is its uri and nothing else, as by refuses a field it does not know`() {
        assertEquals("""{"uri":"file:///p/tests"}""", MessageJsonHandler(emptyMap()).gson.toJson(ByTestCollectionOutputParams("file:///p/tests")))
    }

    // ---- Refresh ----------------------------------------------------------------------------------

    @Test
    fun `Refresh has by collect again by taking the tests to the text and back, and an ordinary refresh does not`() = onEdt {
        val by = by(outputProbe("clean").items)
        model.answerTestsWith(by)

        model.refreshTestsNow()
        assertEquals(listOf<String?>("pytest"), by.asked.map { it.testCollection })

        service.refresh()
        until { by.asked.size == 3 }
        assertEquals(listOf<String?>("pytest", "static", "pytest"), by.asked.map { it.testCollection })
        assertTrue(by.asked.all { it.uri == null }, "${by.asked}")
        until { !model.askingForTests }
        // The second answer, not the first, is the tree's.
        assertFalse(model.projectTests()?.byFile.isNullOrEmpty())

        model.refreshTestsNow()
        assertEquals(listOf<String?>("pytest", "static", "pytest", "pytest"), by.asked.map { it.testCollection })
    }

    @Test
    fun `Refresh reads the text again where the tests are the text's, collecting nothing`() = onEdt {
        val static = by(outputProbe("clean").items)
        model.answerTestsWith(static)
        settings.testCollection = ByTestCollection.STATIC
        service.refresh()
        until { static.asked.isNotEmpty() && !model.askingForTests }
        assertEquals(listOf<ByTestItemsParams>(ByTestItemsParams(testCollection = "static")), static.asked)

        settings.testCollection = ByTestCollection.PYTEST
        val untrusted = by(outputProbe("clean").items)
        model.answerTestsWith(untrusted)
        model.trustForTests(false)
        service.refresh()
        until { untrusted.asked.isNotEmpty() && !model.askingForTests }
        assertEquals(listOf<ByTestItemsParams>(ByTestItemsParams(testCollection = "static")), untrusted.asked)

        model.trustForTests(null)
        // A by from before testCollection takes none, and reads the text.
        val old = by(outputProbe("clean").items, notifies = false)
        model.answerTestsWith(old)
        service.refresh()
        until { old.asked.isNotEmpty() && !model.askingForTests }
        assertEquals(listOf(ByTestItemsParams()), old.asked)
    }
}
