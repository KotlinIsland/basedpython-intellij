package dev.basedpython.pycharm.run.test.node

import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.tree.TreeUtil
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByReplies
import com.intellij.ui.SimpleColoredComponent
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import dev.basedpython.pycharm.run.model.ByTestCollectionFacts
import dev.basedpython.pycharm.run.model.ByTestFileAnswer
import dev.basedpython.pycharm.run.model.ByTestFileError
import dev.basedpython.pycharm.run.model.ByTestTopError
import dev.basedpython.pycharm.run.model.status
import dev.basedpython.pycharm.run.model.topErrors
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Container
import dev.basedpython.pycharm.testFramework.withLocksForbidden
import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import java.awt.datatransfer.DataFlavor
import java.awt.image.BufferedImage
import javax.swing.JComponent
import java.awt.event.MouseEvent
import javax.swing.tree.DefaultMutableTreeNode
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What the tree shows of a `by` that runs pytest's collection: a file whose editor text is not what
 * was collected marked unsaved, what pytest refused as error nodes, the collection running, and why
 * pytest cannot collect. And that a `by` that says none of it is drawn as before.
 */
@TestFixtures
class ByCollectionStateTreeTest {

    private val fixture by codeInsightFixture()

    private val model get() = ByProgramModel.getInstance(fixture.project)
    private val service get() = ByTestNodeService.getInstance(fixture.project)

    private val source = "def test_addition():\n    assert 1 + 1 == 2\n"

    private fun nodes(tree: ByTestNode): List<ByTestNode> =
        generateSequence(listOf(tree)) { level -> level.flatMap { it.children }.ifEmpty { null } }.flatten().toList()

    @Test
    fun `an unsaved file, refused tests, a running collection and why pytest cannot are all shown`() = onEdt {
        val saved = fixture.addFileToProject("tests/test_saved.py", source).virtualFile
        val edited = fixture.addFileToProject("tests/test_edited.py", source).virtualFile
        val broken = fixture.addFileToProject("tests/test_broken.py", "import nope\n").virtualFile
        model.rememberProjectTests(saved, ByReplies.testItems(source))
        model.rememberProjectTests(edited, ByReplies.testItems(source))
        model.rememberTestCollection(
            ByTestCollectionFacts(
                unsaved = setOf(edited),
                fileErrors = mapOf(broken to listOf(ByTestFileError("ModuleNotFoundError: No module named 'nope'", 0))),
                errors = listOf(ByTestTopError(null, "conftest.py: boom")),
                collecting = true,
                unavailable = null,
            ),
        )

        service.showStatic()

        val state = service.state as ByTestNodeService.State.Collected
        assertTrue(state.collecting)
        assertFalse(state.fromPytest, "the server's answer is not a collection the user ran")
        val all = nodes(state.tree)
        val files = all.filter { it.kind == ByTestNodeKind.FILE }.associateBy { it.name }
        assertTrue(files.getValue("test_edited.py").unsaved)
        assertFalse(files.getValue("test_saved.py").unsaved)
        val errors = all.filter { it.kind == ByTestNodeKind.ERROR }
        assertEquals(
            listOf("tests/test_broken.py" to "ModuleNotFoundError: No module named 'nope'", "conftest.py: boom" to null),
            errors.map { it.name to it.detail },
        )
        assertEquals(ByTestSource.PYTHON, errors.first().source)
        assertEquals(listOf(0, null), errors.map { it.line })
    }

    /**
     * An error item says the line pytest's report has it raised at; the tree went to the file's first
     * line (measured: a module raising at its line 4).
     */
    @Test
    fun `an error node goes to the line pytest says it was raised at`() = onEdt {
        val broken = fixture.addFileToProject(
            "tests/test_raises.py",
            "import os\n\nif os.environ.get(\"NEVER\") is None:\n    raise ImportError(\"probe\")\n",
        ).virtualFile
        model.rememberTestCollection(ByTestCollectionFacts(fileErrors = mapOf(broken to listOf(ByTestFileError("ImportError: probe", 3)))))
        service.showStatic()
        val error = nodes((service.state as ByTestNodeService.State.Collected).tree).single { it.kind == ByTestNodeKind.ERROR }

        assertTrue(ByTestNodeActions.navigate(fixture.project, error.target, error.source, error.line))

        val editor = checkNotNull(FileEditorManager.getInstance(fixture.project).selectedTextEditor)
        assertEquals(broken, FileDocumentManager.getInstance().getFile(editor.document))
        assertEquals(3, editor.caretModel.logicalPosition.line)
    }

    /**
     * An error row showed the first line of pytest's report, the useful line at its end out of sight
     * with no tooltip (measured with `by` from main at `4b6d1214b`: *ImportError while importing test
     * module '…'.*, and nothing else). The row shows the line `by` picks out of the report as its
     * `summary`, else the first line; the whole report goes with the node, for its tooltip and *Copy
     * Error Report*. What a real `by` sends is the next test's.
     */
    @Test
    fun `an error row shows by's summary of the report, else its first line, and keeps the whole report`() = onEdt {
        val broken = fixture.addFileToProject("tests/test_summary.py", "import nope\n").virtualFile
        val other = fixture.addFileToProject("tests/test_nosummary.py", "import nope\n").virtualFile
        val report = "ImportError while importing test module 'tests/test_summary.py'.\nTraceback:\nE   ModuleNotFoundError: No module named 'nope'"
        val usage = "ERROR: usage: pytest [options] [file_or_dir]\npytest: error: unrecognized arguments: --nope"
        model.rememberTestCollection(
            ByTestCollectionFacts(
                fileErrors = mapOf(
                    broken to listOf(ByTestFileError(report, summary = "ModuleNotFoundError: No module named 'nope'")),
                    other to listOf(ByTestFileError(report)),
                ),
                errors = listOf(ByTestTopError(null, usage, "pytest: error: unrecognized arguments: --nope"), ByTestTopError(null, usage)),
            ),
        )

        service.showStatic()

        val errors = nodes((service.state as ByTestNodeService.State.Collected).tree).filter { it.kind == ByTestNodeKind.ERROR }
        val firstLine = "ImportError while importing test module 'tests/test_summary.py'."
        assertEquals(
            listOf(
                "tests/test_summary.py" to "ModuleNotFoundError: No module named 'nope'",
                "tests/test_nosummary.py" to firstLine,
                "pytest: error: unrecognized arguments: --nope" to null,
                "ERROR: usage: pytest [options] [file_or_dir]" to null,
            ),
            errors.map { it.name to it.detail },
        )
        assertEquals(listOf(report, report, usage, usage), errors.map { it.report })
    }

    /**
     * The rows a real `by`'s answers are drawn as ([ByReplies.errorProbe], recorded from main at
     * `dbe0f03f5`, the first to send `summary`, with pytest 9.2.0), as the tree's own renderer draws
     * them: a file's error by its path and `by`'s summary, else the report's first line, one that is no
     * file's by its summary, and every one with its whole report as its tooltip.
     */
    @Test
    fun `the error rows of a real by's answers show its summaries`() = onEdt {
        // Each probe's copy of a file is the same text, and the light project adds a file only once.
        val added = mutableMapOf<String, VirtualFile>()
        fun rows(name: String): List<String> {
            val probe = ByReplies.errorProbe(name)
            val answer = probe.answer
            // Only the files the answer names: the light project is every test's, and a conftest or a
            // pyproject.toml left in it would be read by the others.
            val files = answer.files.map { probe.pathOf(checkNotNull(it.uri)) }
                .associateWith { path ->
                    val text = probe.files.getValue(path)
                    added.getOrPut(path) { fixture.addFileToProject(path, text).virtualFile }
                        .also { assertEquals(text, VfsUtilCore.loadText(it), "$path differs between probes") }
                }
            model.forgetAll()
            model.rememberTestCollection(
                ByTestCollectionFacts(
                    fileErrors = answer.files
                        .associate { files.getValue(probe.pathOf(checkNotNull(it.uri))) to ByTestFileAnswer.of(it).errors }
                        .filterValues { it.isNotEmpty() },
                    errors = answer.topErrors { files[probe.pathOf(it)] },
                    unavailable = answer.status().unavailable,
                ),
            )
            service.showStatic()
            val panel = ByTestNodePanel(fixture.project)
            try {
                val tree = checkNotNull(find(panel, Tree::class.java))
                TreeUtil.expandAll(tree)
                return (0 until tree.rowCount).mapNotNull { row ->
                    val swing = tree.getPathForRow(row).lastPathComponent as DefaultMutableTreeNode
                    val node = swing.userObject as ByTestNode
                    if (node.kind != ByTestNodeKind.ERROR) return@mapNotNull null
                    val cell = tree.cellRenderer.getTreeCellRendererComponent(tree, swing, false, false, true, row, false) as SimpleColoredComponent
                    assertEquals(ByErrorReports.tooltip(checkNotNull(node.report)), cell.toolTipText, "the tooltip of $node")
                    cell.getCharSequence(false).toString()
                }
            } finally {
                Disposer.dispose(panel)
            }
        }

        assertEquals(
            listOf(
                "tests/test_broken.py  ModuleNotFoundError: No module named 'a_module_that_does_not_exist'",
                "tests/test_noarg.py  Failed: In tests/test_noarg.py::test_c: function uses no argument 'x'",
                "tests/test_skip.py  Using pytest.skip outside of a test will skip the entire module. If that's your intention, pass " +
                    "`allow_module_level=True`. If you want to skip a specific test or an entire class, use the @pytest.mark.skip or " +
                    "@pytest.mark.skipif decorators.",
                "tests/test_syntax.py  SyntaxError: invalid syntax",
                "tests/two/test_dup.py  import file mismatch:",
            ),
            rows("errors"),
        )
        assertEquals(listOf("tests/test_noarg.py  `test_c` uses no argument `x` to parametrize"), rows("errors-static"))
        val broken = "tests/test_broken.py  ModuleNotFoundError: No module named 'a_module_that_does_not_exist'"
        assertEquals(listOf(broken, "Wrong expression passed to '-k': bad (: at column 6: expected identifier; got end of input"), rows("bad-k"))
        assertEquals(listOf(broken, "Unknown config option: no_such_key"), rows("strict-config"))
        assertEquals(listOf(broken, "RuntimeError: a hook failed on purpose"), rows("hook-raises"))
        // pytest stopped before it collected: no error rows, but the banner saying why.
        assertEquals(emptyList<String>(), rows("unknown-option"))
    }

    @Test
    fun `an error row's tooltip is its whole report, and Copy copies it`() = onEdt {
        val broken = fixture.addFileToProject("tests/test_tooltip.py", "import nope\n").virtualFile
        val report = "ImportError while importing test module.\nTraceback:\nE   ModuleNotFoundError: No module named '<nope>' & more"
        model.rememberTestCollection(ByTestCollectionFacts(fileErrors = mapOf(broken to listOf(ByTestFileError(report)))))
        service.showStatic()

        val panel = ByTestNodePanel(fixture.project)
        try {
            val tree = checkNotNull(find(panel, Tree::class.java))
            tree.setSize(800, 600)
            TreeUtil.expandAll(tree)
            val rows = (0 until tree.rowCount).map { tree.getPathForRow(it) }
            val errorRow = rows.indexOfFirst { ((it.lastPathComponent as DefaultMutableTreeNode).userObject as ByTestNode).kind == ByTestNodeKind.ERROR }
            val testRow = rows.indexOfFirst { ((it.lastPathComponent as DefaultMutableTreeNode).userObject as ByTestNode).kind == ByTestNodeKind.FILE }
            assertTrue(errorRow >= 0, "no error row among $rows")

            assertEquals(ByErrorReports.tooltip(report), tooltipAt(tree, errorRow))
            assertTrue("E   ModuleNotFoundError: No module named &#39;&lt;nope&gt;&#39; &amp; more" in tooltipAt(tree, errorRow).orEmpty(), tooltipAt(tree, errorRow))
            if (testRow >= 0) assertEquals(null, tooltipAt(tree, testRow), "a row that is no error has no tooltip")

            tree.setSelectionRow(errorRow)
            val context = SimpleDataContext.getProjectContext(fixture.project)
            checkNotNull(panel.copyProvider()) { "no Copy on an error row" }.performCopy(context)
            assertEquals(report, CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor))
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** The row and its tooltip are drawn while Swing paints, where the platform forbids a lock. */
    @Test
    fun `an error row and its tooltip are drawn taking no lock`() {
        lateinit var panel: ByTestNodePanel
        lateinit var tree: Tree
        onEdt {
            val broken = fixture.addFileToProject("tests/test_paint.py", "import nope\n").virtualFile
            val report = (1..100).joinToString("\n") { "line $it of the report" }
            model.rememberTestCollection(ByTestCollectionFacts(fileErrors = mapOf(broken to listOf(ByTestFileError(report, summary = "line 100")))))
            service.showStatic()
            panel = ByTestNodePanel(fixture.project)
            tree = checkNotNull(find(panel, Tree::class.java))
            tree.setSize(800, 600)
            TreeUtil.expandAll(tree)
        }
        try {
            // From `Dispatchers.UI`, the EDT without the write-intent lock, as a paint event runs.
            val drawn = timeoutRunBlocking(context = Dispatchers.UI) {
                withLocksForbidden {
                    (0 until tree.rowCount).mapNotNull { row ->
                        val node = tree.getPathForRow(row).lastPathComponent
                        val cell = tree.cellRenderer.getTreeCellRendererComponent(tree, node, false, false, true, row, false) as JComponent
                        cell.setSize(800, 40)
                        cell.paint(BufferedImage(800, 40, BufferedImage.TYPE_INT_ARGB).graphics)
                        cell.toolTipText
                    }
                }
            }
            assertTrue(drawn.any { "line 100 of the report" in it }, "no error row's tooltip among $drawn")
        } finally {
            onEdt { Disposer.dispose(panel) }
        }
    }

    private fun tooltipAt(tree: Tree, row: Int): String? {
        val bounds = tree.getRowBounds(row)
        return tree.getToolTipText(MouseEvent(tree, MouseEvent.MOUSE_MOVED, 0, 0, bounds.x + 20, bounds.y + bounds.height / 2, 0, false))
    }

    @Test
    fun `the panel says why pytest cannot collect, and stops saying it once it can`() = onEdt {
        val file = fixture.addFileToProject("tests/test_static.py", source).virtualFile
        model.rememberProjectTests(file, ByReplies.testItems(source))
        model.rememberTestCollection(ByTestCollectionFacts(collecting = true, unavailable = "pytest is not installed"))
        service.showStatic()

        val panel = ByTestNodePanel(fixture.project)
        try {
            // The panel draws the state it is built in.
            val banner = checkNotNull(find(panel, EditorNotificationPanel::class.java))
            assertTrue(banner.isVisible)
            assertTrue("pytest is not installed" in banner.text, banner.text)

            model.rememberTestCollection(ByTestCollectionFacts())
            service.showStatic()
            // The service tells the panel later on the EDT, which this body yields while it waits.
            withTimeout(10.seconds) { while (banner.isVisible) delay(10.milliseconds) }
            assertFalse(banner.isVisible)
        } finally {
            Disposer.dispose(panel)
        }
    }

    @Test
    fun `a by that says nothing of pytest's collection is drawn as before`() = onEdt {
        val file = fixture.addFileToProject("tests/test_plain.py", source).virtualFile
        model.rememberProjectTests(file, ByReplies.testItems(source))
        service.showStatic()

        val state = service.state as ByTestNodeService.State.Collected
        assertFalse(state.collecting)
        assertEquals(null, state.unavailable)
        val all = nodes(state.tree)
        assertTrue(all.none { it.unsaved || it.kind == ByTestNodeKind.ERROR }, "$all")
        assertTrue(all.any { it.kind == ByTestNodeKind.TEST && it.name == "test_addition" })
    }

    private fun <T> find(root: Container, type: Class<T>): T? {
        for (component in root.components) {
            if (type.isInstance(component)) return type.cast(component)
            if (component is Container) find(component, type)?.let { return it }
        }
        return null
    }
}
