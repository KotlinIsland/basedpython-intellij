package dev.basedpython.pycharm.run.test.node

import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.util.execution.ParametersListUtil
import dev.basedpython.pycharm.lsp.build.ByBuildOutputs
import dev.basedpython.pycharm.lsp.ext.ByBuildOutput
import dev.basedpython.pycharm.run.model.ByReplies
import dev.basedpython.pycharm.run.model.ByTestCollectionFacts
import dev.basedpython.pycharm.run.model.ByTestFileError
import dev.basedpython.pycharm.run.test.ByTestConfiguration
import dev.basedpython.pycharm.run.test.ByTestRunner
import java.awt.datatransfer.DataFlavor
import org.junit.jupiter.api.Assertions.assertFalse
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.treeStructure.Tree
import dev.basedpython.pycharm.lsp.ByLspLifecycleListener
import dev.basedpython.pycharm.lsp.ByServerStatus
import dev.basedpython.pycharm.lsp.ext.ByTestItemsResponse
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByTestItemsSyncTest
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Container
import java.util.concurrent.CompletableFuture
import javax.swing.JComponent
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The node view's Swing side, under a real platform: that the panel builds, that its toolbar
 * carries actions that survive an update, and that the tree it wraps is there to be filled.
 *
 * Nothing here runs `by`. A panel shows what [ByTestNodeService] holds and collects with pytest only
 * when its own action is used — so this stays a test of the wiring, while what a collection turns
 * into is [ByTestNodesTest]'s subject.
 */
@TestFixtures
class ByTestNodePanelTest {

    private val fixture by codeInsightFixture()

    private fun <T> withPanel(body: (ByTestNodePanel) -> T): T {
        val panel = ByTestNodePanel(fixture.project)
        try {
            return body(panel)
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Depth-first search of [root]'s descendants for the first component of type [type]. */
    private fun <T : JComponent> find(root: Container, type: Class<T>): T? {
        for (component in root.components) {
            if (type.isInstance(component)) return type.cast(component)
            if (component is Container) find(component, type)?.let { return it }
        }
        return null
    }

    @Test
    fun `the panel builds a tree and a toolbar`() = onEdt {
        withPanel { panel ->
            assertNotNull(find(panel, Tree::class.java), "the panel should contain a tree")
            assertTrue(panel.toolbar is ActionToolbarImpl, "the panel should have an action toolbar")
        }
    }

    /**
     * Building the panel runs nothing: it shows what the service already holds — nothing, or the
     * server's static answer another test in this shared project left behind — and never a pytest
     * collection nobody asked for.
     */
    @Test
    fun `opening the panel runs nothing`() = onEdt {
        withPanel { panel ->
            val tree = checkNotNull(find(panel, Tree::class.java))
            val service = ByTestNodeService.getInstance(fixture.project)
            val state = service.state
            assertTrue(state !is ByTestNodeService.State.Collecting, "state was $state")
            assertTrue((state as? ByTestNodeService.State.Collected)?.fromPytest != true, "state was $state")
            assertTrue(service.lastRuns.isEmpty(), "ran ${service.lastRuns}")
            if (state == ByTestNodeService.State.Idle) assertEquals(0, tree.model.getChildCount(tree.model.root))
        }
    }

    /**
     * Before `by`'s first answer the tree said *No tests found.* — 13 s at start (measured with `by` from
     * main at `4b6d1214b`, its first answer held 8 s), and for good in a project not trusted, where no
     * `by` starts. It says why instead, and offers what can be done.
     */
    @Test
    fun `with nothing from by the tree says why, and offers what to do`() = onEdt {
        val service = ByTestNodeService.getInstance(fixture.project)
        val expected = mapOf(
            ByServerStatus.STARTING to Triple("Waiting for by to start…", null, true),
            ByServerStatus.RUNNING to Triple("by has not listed the tests of this project.", "Ask again", false),
            ByServerStatus.UNTRUSTED to Triple("No tests listed: by does not run in a project that is not trusted.", "Trust Project…", false),
            ByServerStatus.SWITCHED_OFF to Triple("No tests listed: by is switched off for this project.", "Open Settings", false),
            ByServerStatus.NO_BINARY to Triple("No tests listed: no by binary was found.", "Open Settings", false),
            ByServerStatus.CRASHED to Triple("No tests listed: by stopped unexpectedly.", "Restart by", false),
            ByServerStatus.STOPPED to Triple("No tests listed: by is not running.", "Start by", false),
        )
        try {
            for ((status, said) in expected) {
                service.showIdleForTests(status)
                withPanel { panel ->
                    val tree = checkNotNull(find(panel, Tree::class.java))
                    val (text, action, busy) = said
                    assertEquals(listOfNotNull(text, action), fragments(tree), "for $status")
                    assertEquals(busy, busy(tree), "busy for $status")
                }
            }
        } finally {
            service.showIdleForTests(null)
        }
    }

    @Test
    fun `while by is asked for the tests, the tree says it is waiting for them`() = onEdt {
        val service = ByTestNodeService.getInstance(fixture.project)
        val model = ByProgramModel.getInstance(fixture.project)
        val held = CompletableFuture<ByTestItemsResponse?>()
        model.answerTestsWith(ByTestItemsSyncTest.FakeTestItemsBy(fixture.project, notifies = true) { held })
        try {
            service.showIdleForTests(ByServerStatus.RUNNING)
            assertNull(model.projectTests())
            withPanel { panel ->
                val tree = checkNotNull(find(panel, Tree::class.java))
                assertEquals(listOf("Waiting for by to list the tests…"), fragments(tree))
                assertTrue(busy(tree))
            }
        } finally {
            held.complete(null)
            model.forgetAll()
            service.showIdleForTests(null)
        }
    }

    /**
     * As the tool window opens: the panel is drawn, and only then is the model read, which asks `by`;
     * the panel has to hear that it is waiting now, and again when the answer came to nothing.
     */
    @Test
    fun `a panel drawn before by is asked says it waits once asked, and that by did not answer once that failed`() = onEdt {
        val service = ByTestNodeService.getInstance(fixture.project)
        val model = ByProgramModel.getInstance(fixture.project)
        val held = CompletableFuture<ByTestItemsResponse?>()
        model.answerTestsWith(ByTestItemsSyncTest.FakeTestItemsBy(fixture.project, notifies = true) { held })
        service.showIdleForTests(ByServerStatus.RUNNING)
        val panel = ByTestNodePanel(fixture.project)
        try {
            val tree = checkNotNull(find(panel, Tree::class.java))
            assertEquals(listOf("by has not listed the tests of this project.", "Ask again"), fragments(tree))

            service.showStatic()
            withTimeout(10.seconds) { while (fragments(tree) != listOf("Waiting for by to list the tests…")) delay(10.milliseconds) }

            held.completeExceptionally(IllegalStateException("by fell over"))
            withTimeout(10.seconds) { while (fragments(tree).firstOrNull() != "by has not listed the tests of this project.") delay(10.milliseconds) }
        } finally {
            Disposer.dispose(panel)
            model.forgetAll()
            service.showIdleForTests(null)
        }
    }

    @Test
    fun `the tree says again why when by starts or stops`() = onEdt {
        val service = ByTestNodeService.getInstance(fixture.project)
        try {
            service.showIdleForTests(ByServerStatus.STARTING)
            val panel = ByTestNodePanel(fixture.project)
            try {
                val tree = checkNotNull(find(panel, Tree::class.java))
                assertEquals(listOf("Waiting for by to start…"), fragments(tree))
                // Changed without a word to the panel, which only the server stopping says.
                service.statusForTests(ByServerStatus.CRASHED)
                fixture.project.messageBus.syncPublisher(ByLspLifecycleListener.TOPIC).serverStopped("by", shutdownNormally = false)
                // Drawn later on the EDT, which this body yields while it waits.
                withTimeout(10.seconds) { while (fragments(tree).firstOrNull() != "No tests listed: by stopped unexpectedly.") delay(10.milliseconds) }
            } finally {
                Disposer.dispose(panel)
            }
        } finally {
            service.showIdleForTests(null)
        }
    }

    @Test
    fun `the status of by, from settings, trust, its binary and the platform's state of it`() {
        fun of(enabled: Boolean = true, trusted: Boolean = true, missing: Boolean = false, state: LspServerState? = null) =
            ByServerStatus.of(enabled, trusted, missing, state)
        assertEquals(ByServerStatus.STARTING, of())
        assertEquals(ByServerStatus.STARTING, of(state = LspServerState.Initializing))
        assertEquals(ByServerStatus.RUNNING, of(state = LspServerState.Running))
        assertEquals(ByServerStatus.UNTRUSTED, of(trusted = false))
        assertEquals(ByServerStatus.SWITCHED_OFF, of(enabled = false, trusted = false))
        assertEquals(ByServerStatus.NO_BINARY, of(missing = true))
        assertEquals(ByServerStatus.CRASHED, of(state = LspServerState.ShutdownUnexpectedly))
        assertEquals(ByServerStatus.STOPPED, of(state = LspServerState.ShutdownNormally))
        assertEquals(ByServerStatus.NO_BINARY, of(missing = true, state = LspServerState.ShutdownNormally))
    }

    private fun fragments(tree: Tree): List<String> =
        tree.emptyText.wrappedFragmentsIterable.mapNotNull { (it as? SimpleColoredComponent)?.getCharSequence(false)?.toString() }.filter { it.isNotBlank() }

    private fun busy(tree: Tree): Boolean = Tree::class.java.getDeclaredField("myBusy").also { it.isAccessible = true }.getBoolean(tree)

    /**
     * Every action is asked whether it applies with nothing selected — the state the view opens in,
     * and the one where `update` has no node to read.
     */
    @Test
    fun `every toolbar action updates with no selection`() = onEdt {
        withPanel { panel ->
            val toolbar = panel.toolbar as ActionToolbarImpl
            // The toolbar holds a group, not a list, until an update has presented it. The update is
            // asynchronous: it finishes inline only when every action's `update` fits the platform's
            // 50 ms fast track, which a loaded machine or a first class load is enough to miss.
            PlatformTestUtil.waitForFuture(toolbar.updateActionsAsync())
            val actions = toolbar.actions.filter { it.templateText != null }
            assertTrue(actions.size >= 5, "expected the toolbar's actions, got ${actions.map { it.templateText }}")
            val context = SimpleDataContext.getProjectContext(fixture.project)
            for (action in actions) {
                val event = AnActionEvent.createEvent(
                    context,
                    action.templatePresentation.clone(),
                    "test",
                    ActionUiKind.TOOLBAR,
                    null,
                )
                action.update(event)
            }
        }
    }

    // ---- several selected ----------------------------------------------------

    private val model get() = ByProgramModel.getInstance(fixture.project)
    private val service get() = ByTestNodeService.getInstance(fixture.project)

    private val classAndTop = "import pytest\n\nclass TestA:\n    def test_one(self):\n        assert True\n\n" +
        "def outer():\n    def test_inner():\n        assert False\n\ndef test_top():\n    assert True\n"
    private val oneTest = "def test_addition():\n    assert 1 + 1 == 2\n"

    /**
     * A tree of both halves of a staged project: two `.by` files, collected where `by run` stages them
     * ([ByTestSource.TRANSPILED]), and two `.py` files plain pytest collects in the project
     * ([ByTestSource.PYTHON]), as the server's static answer gives them.
     */
    private fun withSelectionTree(body: suspend (ByTestNodePanel, Tree) -> Unit) = onEdt {
        model.forgetAll()
        for ((path, text) in listOf(
            "tests/test_sel_a.by" to classAndTop,
            "tests/test_sel_b.by" to oneTest,
            "tests/test_sel_c.py" to oneTest,
            "tests/test_sel_d.py" to oneTest,
        )) {
            val file = fixture.findFileInTempDir(path) ?: fixture.addFileToProject(path, text).virtualFile
            model.rememberProjectTests(file, ByReplies.testItems(text))
            if (path.endsWith(".by")) {
                ByBuildOutputs.getInstance(fixture.project).remember(
                    file,
                    ByBuildOutput(projectRoot = "/p", buildDirectory = "/p/build", generated = "/p/build/" + path.removeSuffix(".by") + ".py"),
                )
            }
        }
        service.showStatic()
        val panel = ByTestNodePanel(fixture.project)
        try {
            body(panel, checkNotNull(find(panel, Tree::class.java)))
        } finally {
            Disposer.dispose(panel)
            service.clearRunning()
            model.forgetAll()
        }
    }

    private fun picked(target: String, source: ByTestSource) = ByTestNodeActions.Picked(target, source)

    private fun toolbarAction(panel: ByTestNodePanel, text: String): AnAction {
        val toolbar = panel.toolbar as ActionToolbarImpl
        PlatformTestUtil.waitForFuture(toolbar.updateActionsAsync())
        return toolbar.actions.single { it.templateText == text }
    }

    private fun updated(action: AnAction): AnActionEvent {
        val event = AnActionEvent.createEvent(
            SimpleDataContext.getProjectContext(fixture.project),
            action.templatePresentation.clone(),
            "test",
            ActionUiKind.TOOLBAR,
            null,
        )
        action.update(event)
        return event
    }

    /** Clicks the toolbar's Run, and says what it launched: each configuration's name, paths and whether it is plain pytest. */
    private fun clickRun(panel: ByTestNodePanel): List<Triple<String, String, Boolean>> {
        val launched = mutableListOf<Triple<String, String, Boolean>>()
        val scope = Disposer.newDisposable()
        try {
            ByTestNodeActions.launchWithForTests(scope) { settings, _ ->
                val options = (settings.configuration as ByTestConfiguration).options
                launched += Triple(settings.name, options.paths, options.plainPytest)
            }
            val run = toolbarAction(panel, "Run")
            val event = updated(run)
            assertTrue(event.presentation.isEnabled, "Run is disabled")
            run.actionPerformed(event)
        } finally {
            Disposer.dispose(scope)
        }
        return launched
    }

    /**
     * Shift- and Cmd-clicks pick several rows, and Run runs every one: one launch per command, the
     * staged `.by` tests by `by run pytest` and the `.py` ones by plain pytest, each with all of its
     * targets, named by how many; and every one shown running, and only those.
     */
    @Test
    fun `several selected tests run in one launch per command, each with all of its targets`() = withSelectionTree { panel, tree ->
        val selected = listOf(
            "tests/test_sel_a.py::TestA::test_one",
            "tests/test_sel_b.py::test_addition",
            "tests/test_sel_c.py::test_addition",
            "tests/test_sel_d.py::test_addition",
        )
        panel.selectForTests(selected)
        assertEquals(4, tree.selectionCount, "selected rows")

        assertEquals(
            listOf(
                Triple("pytest (2 selected)", "tests/test_sel_a.py::TestA::test_one tests/test_sel_b.py::test_addition", false),
                Triple("pytest (2 selected)", "tests/test_sel_c.py::test_addition tests/test_sel_d.py::test_addition", true),
            ),
            clickRun(panel),
        )
        assertEquals(selected.toSet(), service.outcomes.filterValues { it == ByTestState.RUNNING }.keys)
    }

    /** One selected test is still run as before: alone, and named by its node id. */
    @Test
    fun `one selected test runs alone, named by its node id`() = withSelectionTree { panel, _ ->
        panel.selectForTests(listOf("tests/test_sel_a.py::test_top"))
        assertEquals(listOf(Triple("pytest tests/test_sel_a.py::test_top", "tests/test_sel_a.py::test_top", false)), clickRun(panel))
    }

    /** A test selected with its file is run by the file, which runs it already; the root selected is everything. */
    @Test
    fun `a node selected under a selected node is run by that node`() = withSelectionTree { panel, _ ->
        panel.selectForTests(
            listOf(
                "tests/test_sel_a.py",
                "tests/test_sel_a.py::TestA",
                "tests/test_sel_a.py::TestA::test_one",
                "tests/test_sel_c.py::test_addition",
            ),
        )
        assertEquals(
            listOf(picked("tests/test_sel_a.py", ByTestSource.TRANSPILED), picked("tests/test_sel_c.py::test_addition", ByTestSource.PYTHON)),
            panel.pickedToRun(),
        )
        panel.selectForTests(listOf(null, "tests/test_sel_c.py::test_addition"))
        assertNull(panel.pickedToRun(), "the root among the selection runs everything")
    }

    /** A collection that comes in while rows are selected keeps every one of them selected. */
    @Test
    fun `every selected row stays selected when the tree is rebuilt`() = withSelectionTree { panel, tree ->
        val targets = listOf("tests/test_sel_a.py::TestA", "tests/test_sel_b.py::test_addition", "tests/test_sel_d.py")
        panel.selectForTests(targets)
        val before = tree.model.getChild(tree.model.root, 0)

        service.showStatic()
        // Drawn later on the EDT, which this body yields while it waits.
        withTimeout(10.seconds) { while (tree.model.getChild(tree.model.root, 0) === before) delay(10.milliseconds) }

        assertEquals(targets, panel.selectedNodes().map { it.target })
    }

    /**
     * The launches picked targets take: one per command, the collection's kind and the runner, a
     * group's targets in the order picked, once each, and the kinds in run-all's order.
     */
    @Test
    fun `picked targets are grouped by their collection and their runner`() {
        val django = setOf("tests/test_views.py::ViewTest", "tests/test_models.py")
        val picked = listOf(
            picked("tests/test_c.py::test_x", ByTestSource.PYTHON),
            picked("tests/test_a.py::test_one", ByTestSource.TRANSPILED),
            picked("tests/test_views.py::ViewTest", ByTestSource.TRANSPILED),
            picked("tests/test_b.py", ByTestSource.TRANSPILED),
            picked("tests/test_models.py", ByTestSource.TRANSPILED),
            picked("tests/test_a.py::test_one", ByTestSource.TRANSPILED),
            picked("tests/test_views.py::ViewTest", ByTestSource.PYTHON),
        )

        val launches = ByTestNodeActions.launches(picked) { if (it.target in django) ByTestRunner.DJANGO else ByTestRunner.PYTEST }

        assertEquals(
            listOf(
                ByTestNodeActions.Launch(ByTestSource.TRANSPILED, ByTestRunner.PYTEST, listOf("tests/test_a.py::test_one", "tests/test_b.py")),
                ByTestNodeActions.Launch(ByTestSource.TRANSPILED, ByTestRunner.DJANGO, listOf("tests/test_views.py::ViewTest", "tests/test_models.py")),
                ByTestNodeActions.Launch(ByTestSource.PYTHON, ByTestRunner.PYTEST, listOf("tests/test_c.py::test_x")),
                ByTestNodeActions.Launch(ByTestSource.PYTHON, ByTestRunner.DJANGO, listOf("tests/test_views.py::ViewTest")),
            ),
            launches,
        )
    }

    /** A launch's targets are joined as its configuration reads them: a case with a space in its parameters stays one target. */
    @Test
    fun `a launch's configuration carries each of its targets`() = onEdt {
        val launch = ByTestNodeActions.Launch(ByTestSource.TRANSPILED, ByTestRunner.DJANGO, listOf("tests/test_a.py::test_x[a b]", "tests/test_b.py"))
        val configuration = ByTestNodeActions.configuration(fixture.project, launch).configuration as ByTestConfiguration
        assertEquals("Django tests (2 selected)", configuration.name)
        assertEquals(launch.targets, ParametersListUtil.parse(configuration.options.paths))
        assertEquals(ByTestRunner.DJANGO, configuration.options.runner)
        assertFalse(configuration.options.plainPytest)
    }

    /**
     * Error rows in a selection run nothing, as pytest refused what they name: Run is off for them
     * alone, and runs the rest beside them. Copy Error Report copies every selected one's report, top
     * to bottom, a blank line between, the other rows left out.
     */
    @Test
    fun `selected error rows are left out of a run, and their reports are copied together`() = onEdt {
        model.forgetAll()
        val first = fixture.addFileToProject("tests/test_sel_broken1.py", "import nope\n").virtualFile
        val second = fixture.addFileToProject("tests/test_sel_broken2.py", "import nope\n").virtualFile
        val fine = fixture.addFileToProject("tests/test_sel_fine.py", oneTest).virtualFile
        model.rememberProjectTests(fine, ByReplies.testItems(oneTest))
        val reports = listOf("ImportError: first\nE   No module named 'nope'", "ImportError: second\nE   No module named 'nope'")
        model.rememberTestCollection(
            ByTestCollectionFacts(fileErrors = mapOf(first to listOf(ByTestFileError(reports[0])), second to listOf(ByTestFileError(reports[1])))),
        )
        service.showStatic()
        val panel = ByTestNodePanel(fixture.project)
        try {
            val run = toolbarAction(panel, "Run")

            panel.selectForTests(listOf("tests/test_sel_broken1.py", "tests/test_sel_broken2.py"))
            assertEquals(listOf(ByTestNodeKind.ERROR, ByTestNodeKind.ERROR), panel.selectedNodes().map { it.kind })
            assertFalse(updated(run).presentation.isEnabled, "Run on error rows alone")
            assertEquals(reports.joinToString("\n\n"), panel.selectedReports())
            checkNotNull(panel.copyProvider()).performCopy(SimpleDataContext.getProjectContext(fixture.project))
            assertEquals(reports.joinToString("\n\n"), CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor))

            panel.selectForTests(listOf("tests/test_sel_broken2.py", "tests/test_sel_fine.py::test_addition"))
            assertTrue(updated(run).presentation.isEnabled, "Run on an error row beside a test")
            assertEquals(listOf(picked("tests/test_sel_fine.py::test_addition", ByTestSource.PYTHON)), panel.pickedToRun())
            assertEquals(reports[1], panel.selectedReports())
        } finally {
            Disposer.dispose(panel)
            model.forgetAll()
        }
    }
}
