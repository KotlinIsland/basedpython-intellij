package dev.basedpython.pycharm.run.test.node

import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.ui.EditorNotificationPanel
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByReplies
import dev.basedpython.pycharm.run.model.ByTestCollectionFacts
import dev.basedpython.pycharm.run.model.ByTestFileError
import dev.basedpython.pycharm.run.model.ByTestTopError
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Container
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
