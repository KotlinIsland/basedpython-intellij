package dev.basedpython.pycharm.run.test.node

import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.treeStructure.Tree
import dev.basedpython.pycharm.lsp.build.ByBuildOutputs
import dev.basedpython.pycharm.lsp.ext.ByBuildOutput
import dev.basedpython.pycharm.lsp.ext.ByCollectTestsParams
import dev.basedpython.pycharm.lsp.ext.ByTestItemsParams
import dev.basedpython.pycharm.lsp.ext.ByTestItemsResponse
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByReplies
import dev.basedpython.pycharm.run.model.ByTestItemsSyncTest
import dev.basedpython.pycharm.run.test.ByTestCollection
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import dev.basedpython.pycharm.testFramework.updateAndWait
import kotlinx.coroutines.delay
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Component
import java.awt.Container
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import javax.swing.tree.DefaultMutableTreeNode
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * *Collect Again* in the *basedpython Tests* window, over what a real `by` answered to `by/collectTests`
 * (`by-replies/collect-tests.json`): one request with no `uri`, `collecting` and the tree kept while it
 * waits, *Stop Collecting* cancelling it, pytest's tests standing in static mode until the text's change,
 * and the fallbacks for a `by` without it and one whose queue is full; and `collecting` from `by`'s own
 * word that a collection started and ended (`by-replies/collect-start.json`), as after a save.
 */
@TestFixtures
class ByCollectAgainTest {

    private val fixture by codeInsightFixture()

    private val model get() = ByProgramModel.getInstance(fixture.project)
    private val service get() = ByTestNodeService.getInstance(fixture.project)
    private val settings get() = BasedPythonSettings.getInstance(fixture.project)
    private val gson = MessageJsonHandler(emptyMap()).gson

    @TempDir
    lateinit var dir: Path

    @AfterEach
    fun reset() = onEdt {
        service.stopCollecting()
        until { !service.isCollectingAgain }
        model.forgetAll()
        settings.testCollection = ByTestCollection.PYTEST
    }

    /** A recorded project written under [dir], with its answers' uris its files' real ones. */
    private inner class Written(val probe: ByReplies.CollectProbe) {
        val root: Path = dir.resolve(probe.entry["name"].asString)
        private val uri = root.toUri().toString().removeSuffix("/") + "/"

        init {
            for ((path, text) in probe.files) {
                Files.createDirectories(root.resolve(path).parent)
                Files.writeString(root.resolve(path), text)
            }
            // Where `by run` stages each test module, as `by/buildOutput` would say, so the tree has its rows.
            val build = root.resolve("build")
            for (path in probe.files.keys.filter { it.startsWith("tests/test_") }) {
                val staged = build.resolve(path.removeSuffix(".by") + ".py")
                ByBuildOutputs.getInstance(fixture.project).remember(file(path), ByBuildOutput(buildDirectory = build.toString(), generated = staged.toString()))
            }
        }

        fun real(answer: ByTestItemsResponse?): ByTestItemsResponse? =
            answer?.let { gson.fromJson(gson.toJson(it).replace("file:///probe/", uri), ByTestItemsResponse::class.java) }

        val items: ByTestItemsResponse get() = checkNotNull(real(probe.items))
        val collected: ByTestItemsResponse get() = checkNotNull(real(probe.collected))

        fun file(path: String): VirtualFile = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(path)))
    }

    /**
     * A `by` answering `by/testItems` with what [items] holds at each request and `by/collectTests` with
     * what [collect] says, advertising it where there is one.
     */
    private fun by(
        items: () -> ByTestItemsResponse,
        collect: ((ByCollectTestsParams) -> CompletableFuture<ByTestItemsResponse?>)?,
    ) = ByTestItemsSyncTest.FakeTestItemsBy(fixture.project, notifies = true, collect = collect) { CompletableFuture.completedFuture(items()) }

    private suspend fun shown(by: ByTestItemsSyncTest.FakeTestItemsBy) {
        model.answerTestsWith(by)
        model.refreshTestsNow()
        service.showStatic()
    }

    private val collected get() = service.state as? ByTestNodeService.State.Collected

    private fun names(node: ByTestNode?): List<String> = node?.let { listOf(it.name) + it.children.flatMap(::names) }.orEmpty()

    private suspend fun until(timeout: Duration = 10.seconds, condition: () -> Boolean) {
        val start = TimeSource.Monotonic.markNow()
        while (!condition()) {
            check(start.elapsedNow() < timeout) { "not within $timeout" }
            delay(10.milliseconds)
        }
    }

    private fun <T> find(root: Container, type: Class<T>): T? {
        for (component in root.components) {
            if (type.isInstance(component)) return type.cast(component)
            if (component is Container) find(component, type)?.let { return it }
        }
        return null
    }

    /** What each row of the panel's tree reads, as its renderer paints it, expanded. */
    private fun rows(panel: ByTestNodePanel): List<String> {
        val tree = checkNotNull(find(panel, Tree::class.java))
        for (i in 0 until 50) if (i < tree.rowCount) tree.expandRow(i)
        return (0 until tree.rowCount).map { i ->
            val node = tree.getPathForRow(i).lastPathComponent
            val cell = tree.cellRenderer.getTreeCellRendererComponent(tree, node, false, true, false, i, false) as SimpleColoredComponent
            cell.getCharSequence(false).toString()
        }
    }

    /** What the panel's root row reads, as its renderer paints it. */
    private fun rootRow(panel: ByTestNodePanel): String {
        val tree = checkNotNull(find(panel, Tree::class.java))
        val root = tree.getPathForRow(0).lastPathComponent as DefaultMutableTreeNode
        val cell = tree.cellRenderer.getTreeCellRendererComponent(tree, root, false, true, false, 0, false) as SimpleColoredComponent
        return cell.getCharSequence(false).toString()
    }

    /**
     * What the toolbar's Collect Again button says as the toolbar last updated itself, which a toolbar
     * not showing, as in a window without focus, does only when the panel asks it to.
     */
    private fun collectAgainButton(panel: ByTestNodePanel): String? =
        all(checkNotNull(panel.toolbar)).filterIsInstance<ActionButton>()
            .firstOrNull { it.action.templatePresentation.text == "Collect Again" }?.presentation?.text

    private fun all(c: Component): Sequence<Component> = sequence {
        yield(c)
        if (c is Container) for (k in c.components) yieldAll(all(k))
    }

    /** The toolbar's Collect Again, updated: what it says now, and it to perform. */
    private fun collectAgainAction(panel: ByTestNodePanel): Pair<AnAction, AnActionEvent> {
        val toolbar = panel.toolbar as ActionToolbarImpl
        toolbar.updateAndWait()
        val action = toolbar.actions.single { it.templatePresentation.text == "Collect Again" }
        val event = AnActionEvent.createEvent(
            SimpleDataContext.getProjectContext(fixture.project), action.templatePresentation.clone(), "test", ActionUiKind.TOOLBAR, null,
        )
        action.update(event)
        return action to event
    }

    private suspend fun <T> withPanel(body: suspend (ByTestNodePanel) -> T): T {
        val panel = ByTestNodePanel(fixture.project)
        try {
            return body(panel)
        } finally {
            Disposer.dispose(panel)
        }
    }

    // ---- what by answered -------------------------------------------------------------------------

    @Test
    fun `the recorded by advertises by collectTests, collects again on it and says so before it answers`() {
        assertEquals("by 0.0.5 (69ec4b6c6 2026-12-07)", ByReplies.collectProbesBy)
        for (name in listOf("clean", "broken-conftest", "broken-import", "untrusted", "static", "cancel")) {
            assertTrue(ByReplies.collectProbe(name).entry["advertised"].asBoolean, name)
        }
        for (name in listOf("clean", "broken-conftest", "broken-import", "static")) {
            val entry = ByReplies.collectProbe(name).entry
            assertTrue(entry["collectedAgain"].asBoolean, name)
            val told = entry.getAsJsonArray("testItemsChanged").map { it.asJsonObject }
            assertEquals(listOf(true), told.map { it["beforeAnswer"].asBoolean }, name)
            // A file's uri names its project's collection, and a uri no project holds none.
            assertTrue(entry["collectTestsElsewhere"].isJsonNull, name)
            assertEquals(-32602, entry.getAsJsonObject("collectTestsRefused")["code"].asInt, name)
        }
        // While it waits, by/testItems says collecting where the tests are pytest's, and not where they are the text's.
        assertTrue(ByReplies.collectProbe("clean").entry["collectingWhileAsked"].asBoolean)
        assertFalse(ByReplies.collectProbe("static").entry["collectingWhileAsked"].asBoolean)
        // In static mode the answer is pytest's, and by/testItems goes on reading the text.
        val static = ByReplies.collectProbe("static")
        assertEquals(setOf("static"), static.items.files.map { it.source }.toSet())
        assertEquals(setOf("pytest"), checkNotNull(static.collected).files.map { it.source }.toSet())
        assertEquals(setOf("static"), checkNotNull(static.after).files.map { it.source }.toSet())
        // Cancelled, it is answered RequestCanceled, and the collection goes on to be served.
        val cancel = ByReplies.collectProbe("cancel")
        assertEquals(-32800, checkNotNull(cancel.error)["code"].asInt)
        assertTrue(cancel.entry.getAsJsonObject("testItemsAfterCancel")["collecting"].asBoolean)
        assertFalse(cancel.entry.getAsJsonObject("testItemsSettled")["collecting"].asBoolean)
        // Untrusted, nothing is collected and it is answered at once from the text.
        val untrusted = ByReplies.collectProbe("untrusted")
        assertFalse(untrusted.entry["collectedAgain"].asBoolean)
        assertTrue(checkNotNull(untrusted.collected).collectionUnavailable!!.startsWith("the workspace is not trusted"))
    }

    @Test
    fun `the request with no uri is the empty object, which by takes as every project`() {
        assertEquals("{}", gson.toJson(ByCollectTestsParams()))
    }

    // ---- Collect Again ----------------------------------------------------------------------------

    @Test
    fun `Collect Again asks by collectTests for every project, says it is collecting with the tree kept, and takes its answer`() = onEdt {
        val written = Written(ByReplies.collectProbe("broken-import"))
        // Before, the tests of the file that collects; the answer adds the file pytest refused.
        val before = written.items.copy(files = written.items.files.filter { it.uri!!.endsWith("test_calc.by") })
        val pending = CompletableFuture<ByTestItemsResponse?>()
        val by = by({ before }) { pending }
        shown(by)
        assertFalse(checkNotNull(collected).failed)

        withPanel { panel ->
            service.refresh()
            until { collected?.collecting == true }
            assertTrue(service.isCollectingAgain)
            assertEquals(listOf(ByCollectTestsParams()), by.askedCollect)
            // Not the static-and-back toggle: no request but the first took the tests anywhere.
            assertEquals(listOf<String?>("pytest"), by.asked.map { it.testCollection })
            // The tree before it, kept and said to be collecting.
            assertTrue("test_add" in names(collected?.tree), "${collected?.tree}")
            until { "collecting…" in rootRow(panel) }
            until { collectAgainButton(panel) == "Stop Collecting" }
            val (_, stop) = collectAgainAction(panel)
            assertEquals("Stop Collecting", stop.presentation.text)

            pending.complete(written.collected)
            until { !service.isCollectingAgain && collected?.collecting == false }
            assertTrue(checkNotNull(collected).failed)
            assertEquals(written.file("tests/test_uses.by"), collected?.failedAt)
            until { "collecting…" !in rootRow(panel) }
            // The button turns back by itself, with nothing but the answer to update it.
            until { collectAgainButton(panel) == "Collect Again" }
            assertEquals("Collect Again", collectAgainAction(panel).second.presentation.text)
        }
    }

    @Test
    fun `Stop Collecting cancels the request, the tree stays, and it says collecting while by goes on collecting`() = onEdt {
        val written = Written(ByReplies.collectProbe("cancel"))
        fun recorded(key: String) = checkNotNull(written.real(gson.fromJson(written.probe.entry[key], ByTestItemsResponse::class.java)))
        var answer = written.items
        val pending = CompletableFuture<ByTestItemsResponse?>()
        val by = by({ answer }) { pending }
        shown(by)
        withPanel { panel ->
            service.refresh()
            until { collected?.collecting == true }
            // What by/testItems answered once the request was cancelled 300 ms in: pytest still collecting.
            answer = recorded("testItemsAfterCancel")
            val asked = by.asked.size
            val (stop, event) = collectAgainAction(panel)
            stop.actionPerformed(event)
            // Cancelled under lsp4j, which is what sends by $/cancelRequest.
            until { pending.isCancelled }
            until { !service.isCollectingAgain && by.asked.size > asked && !model.askingForTests }
            // by goes on collecting, and the window says so, from by's own word, the tree as it was.
            assertTrue(checkNotNull(collected).collecting)
            assertEquals(listOf("Tests", "tests", "test_calc.by", "test_add", "test_sub"), names(collected?.tree))
            // Until the collection ends, which by tells.
            answer = recorded("testItemsSettled")
            model.testItemsChanged(null)
            until { collected?.collecting == false }
            assertEquals(listOf("Tests", "tests", "test_calc.by", "test_add", "test_sub"), names(collected?.tree))
        }
    }

    @Test
    fun `where the tests are the text's, Collect Again shows pytest's tests until the text's answer changes`() = onEdt {
        settings.testCollection = ByTestCollection.STATIC
        val written = Written(ByReplies.collectProbe("static"))
        var text = written.items
        val by = by({ text }) { CompletableFuture.completedFuture(written.collected) }
        shown(by)
        assertFalse(checkNotNull(model.projectTests()).collection.onRequest)

        withPanel { panel ->
            service.refresh()
            until { !service.isCollectingAgain && collected?.onRequest == true }
            assertEquals(listOf(ByCollectTestsParams()), by.askedCollect)
            until { "as pytest collected them" in rootRow(panel) }
            // by/testItems still asks for the text, which by goes on answering.
            assertTrue(by.asked.all { it.testCollection == "static" }, "${by.asked}")

            // The text's answer again, unchanged, as by/testItemsChanged after the collection has it asked: it stands.
            model.refreshTestsNow()
            assertTrue(checkNotNull(model.projectTests()).collection.onRequest)

            // A file's tests changed in the text: the text's answer is the tree again.
            text = text.copy(files = text.files.filter { it.uri!!.endsWith("test_calc.by") })
            model.refreshTestsNow()
            assertFalse(checkNotNull(model.projectTests()).collection.onRequest)
            assertEquals(setOf(written.file("tests/test_calc.by")), model.projectTests()?.byFile?.keys)
            until { "as pytest collected them" !in rootRow(panel) }
        }
    }

    @Test
    fun `Settings choosing the other collection end pytest's tests shown in static mode`() = onEdt {
        settings.testCollection = ByTestCollection.STATIC
        val written = Written(ByReplies.collectProbe("static"))
        val by = by({ written.items }) { CompletableFuture.completedFuture(written.collected) }
        shown(by)
        service.refresh()
        until { !service.isCollectingAgain && collected?.onRequest == true }
        settings.testCollection = ByTestCollection.PYTEST
        model.testCollectionChanged()
        assertFalse(checkNotNull(model.projectTests()).collection.onRequest)
    }

    @Test
    fun `a by without by collectTests is asked for the tests again, and nothing is collected`() = onEdt {
        val written = Written(ByReplies.collectProbe("clean"))
        val by = by({ written.items }, collect = null)
        shown(by)
        service.refresh()
        until { by.asked.size == 2 && !model.askingForTests && !service.isCollectingAgain }
        assertEquals(listOf(ByTestItemsParams(testCollection = "pytest"), ByTestItemsParams(testCollection = "pytest")), by.asked)
        assertTrue(by.askedCollect.isEmpty())
    }

    @Test
    fun `by refusing the request for a full queue keeps the collection, so the tests are asked again`() = onEdt {
        val written = Written(ByReplies.collectProbe("clean"))
        val by = by({ written.items }) {
            CompletableFuture.failedFuture(ResponseErrorException(ResponseError(ResponseErrorCode.RequestFailed, "too many requests queued", null)))
        }
        shown(by)
        service.refresh()
        until { by.asked.size == 2 && !model.askingForTests && !service.isCollectingAgain }
        assertEquals(1, by.askedCollect.size)
        assertFalse(checkNotNull(collected).collecting)
        assertNull(collected?.unavailable)
    }

    // ---- a collection by starts ------------------------------------------------------------------

    @Test
    fun `the recorded by tells a collection is coming as a save asks for one, and that it ended, and nothing more`() {
        assertEquals("by 0.0.6 (4b2da6a42 2026-12-07)", ByReplies.startProbesBy)
        fun sequence(name: String) = ByReplies.startProbe(name).probe.entry.getAsJsonArray("events").map { it.asJsonObject }.map { event ->
            when (event["event"].asString) {
                "testItemsChanged" -> "changed" + (event.getAsJsonObject("params")["uri"]?.let { " file" } ?: "")
                "testItemsAnswered" -> "collecting " + event["collecting"].asBoolean
                else -> event["event"].asString
            }
        }
        // Asked at once each time, it is told no more than the start and the end: nothing loops.
        assertEquals(listOf("changed", "collecting true", "changed", "collecting false"), sequence("save"))
        assertEquals(2, ByReplies.startProbe("save").probe.entry["testItemsAsked"].asInt)
        // by/collectTests from idle: the start and the end, both before its answer.
        val collect = sequence("collect-tests")
        assertEquals(listOf("changed", "collecting true", "changed"), collect.take(3))
        assertTrue(collect.indexOf("collectTestsAnswered") > collect.lastIndexOf("changed"), "$collect")
        // While the tests are read from the text nothing is collected, so nothing is told to be coming.
        assertEquals(listOf("changed file"), sequence("static-save"))
    }

    @Test
    fun `after a save the window says collecting from by's own word, with no Collect Again, until by says the collection ended`() = onEdt {
        val start = ByReplies.startProbe("save")
        val written = Written(start.probe)
        var answer = written.items
        // A by with by/collectTests, which nobody asks here.
        val by = by({ answer }) { CompletableFuture() }
        shown(by)
        assertFalse(checkNotNull(collected).collecting)

        withPanel { panel ->
            // The save: by says the project's tests changed, and asked, that a collection is coming.
            answer = checkNotNull(written.real(start.answers[0]))
            model.testItemsChanged(null)
            until { collected?.collecting == true }
            assertFalse(service.isCollectingAgain)
            assertTrue(by.askedCollect.isEmpty())
            until { "collecting…" in rootRow(panel) }
            assertEquals(listOf("Tests", "tests", "test_calc.by", "test_add", "test_sub"), names(collected?.tree))

            // The collection ends: by says so, and asked, gives what it found, the test the save added among it.
            Files.writeString(written.root.resolve("tests/test_calc.by"), written.probe.files.getValue("tests/test_calc.by") + "\n\ndef test_mul():\n    assert 2 * 2 == 4\n")
            written.file("tests/test_calc.by")
            answer = checkNotNull(written.real(start.answers[1]))
            model.testItemsChanged(null)
            until { collected?.collecting == false }
            assertTrue("test_mul" in names(collected?.tree), "${collected?.tree}")
            until { "collecting…" !in rootRow(panel) }
        }
    }

    @Test
    fun `a file edited since pytest collected it says so in its row, as just after a save`() = onEdt {
        val start = ByReplies.startProbe("save")
        val written = Written(start.probe)
        var answer = written.items
        val by = by({ answer }) { CompletableFuture() }
        shown(by)
        withPanel { panel ->
            until { rows(panel).any { it.startsWith("test_calc.by") } }
            assertEquals("test_calc.by  2 tests", rows(panel).single { it.startsWith("test_calc.by") })
            // by's answer just after the save: the file saved, its text not yet the one pytest collected.
            val saved = checkNotNull(written.real(start.answers[0]))
            assertTrue(saved.files.single().unsaved)
            answer = saved
            model.testItemsChanged(null)
            until { collected?.collecting == true }
            until { rows(panel).any { "edited since collected" in it } }
            assertEquals("test_calc.by  edited since collected  2 tests", rows(panel).single { it.startsWith("test_calc.by") })
        }
    }
}
