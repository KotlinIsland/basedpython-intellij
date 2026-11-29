package dev.basedpython.pycharm.run.test.node

import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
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
}
