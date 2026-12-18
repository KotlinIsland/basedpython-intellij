package dev.basedpython.pycharm.run.test.node

import com.intellij.icons.AllIcons
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.testFramework.junit5.TestApplication
import dev.basedpython.pycharm.BasedPythonIcons
import dev.basedpython.pycharm.testFramework.withLocksForbidden
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

/**
 * The icon each row of the test view shows, asked as the renderer asks it: on a thread holding no
 * lock, where the platform forbids one, since the renderer runs while Swing paints.
 */
@TestApplication
class ByTestNodeIconsTest {

    private fun ByTestNode.child(name: String): ByTestNode = children.first { it.name == name }

    private fun icons(tree: ByTestNode, vararg outcomes: Pair<String, ByTestState>): (ByTestNode) -> Any {
        val states = ByTestStates.of(tree, outcomes.toMap())
        return { node -> withLocksForbidden { ByTestNodeIcons.of(node, states.getValue(node)) } }
    }

    @Test
    fun `a Python file has the Python icon and a basedpython one the logo`() {
        val tree = ByTestNodes.build(
            ByCollection(
                listOf(
                    ByCollectedNode("tests/test_py.py::test_a", ByTestSource.PYTHON),
                    ByCollectedNode("tests/test_stub.pyi::test_a", ByTestSource.IN_PLACE),
                    ByCollectedNode("tests/TEST_UPPER.PY::test_a", ByTestSource.IN_PLACE),
                    ByCollectedNode("tests/test_by.by::test_a", ByTestSource.IN_PLACE),
                    ByCollectedNode("tests/test_byi.byi::test_a", ByTestSource.IN_PLACE),
                ),
            ),
        )
        val icon = icons(tree)
        val dir = tree.child("tests")

        assertEquals(AllIcons.Language.Python, icon(dir.child("test_py.py")))
        assertEquals(AllIcons.Language.Python, icon(dir.child("test_stub.pyi")))
        assertEquals(AllIcons.Language.Python, icon(dir.child("TEST_UPPER.PY")))
        assertEquals(BasedPythonIcons.Logo, icon(dir.child("test_by.by")))
        assertEquals(BasedPythonIcons.Logo, icon(dir.child("test_byi.byi")))
    }

    @Test
    fun `a transpiled file has the icon of its source, not of the py it was staged as`() {
        val tree = ByTestNodes.build(
            collectionOf("tests/test_math.py::test_add", "tests/test_plain.py::test_add"),
        ) { staged -> if (staged == "tests/test_math.py") "test_math.by" else "test_plain.py" }
        val icon = icons(tree)
        val dir = tree.child("tests")

        assertEquals(BasedPythonIcons.Logo, icon(dir.child("test_math.by")))
        assertEquals(AllIcons.Language.Python, icon(dir.child("test_plain.py")))
    }

    @Test
    fun `a doctest file takes its own type's icon`() {
        val tree = ByTestNodes.build(collectionOf("docs/guide.txt::guide.txt", source = ByTestSource.PYTHON))

        assertEquals(PlainTextFileType.INSTANCE.icon, icons(tree)(tree.child("docs").child("guide.txt")))
    }

    @Test
    fun `a test nothing has run is a ring, not the platform's dot`() {
        val tree = ByTestNodes.build(collectionOf("test_math.py::test_add", "test_math.py::test_param[1-2]"))
        val icon = icons(tree)
        val file = tree.child("test_math.py")

        assertEquals(BasedPythonIcons.TestNotRun, icon(file.child("test_add")))
        assertEquals(BasedPythonIcons.TestNotRun, icon(file.child("test_param").child("[1-2]")))
        assertNotEquals(AllIcons.RunConfigurations.TestNotRan, BasedPythonIcons.TestNotRun)
        // A file nobody has run is still a file.
        assertEquals(AllIcons.Language.Python, icon(file))
    }

    @Test
    fun `a run's outcome replaces what the node is`() {
        val tree = ByTestNodes.build(collectionOf("test_math.py::test_add", "test_math.py::test_sub"))
        val icon = icons(
            tree,
            "test_math.py::test_add" to ByTestState.PASSED,
            "test_math.py::test_sub" to ByTestState.FAILED,
        )
        val file = tree.child("test_math.py")

        assertEquals(AllIcons.RunConfigurations.TestPassed, icon(file.child("test_add")))
        assertEquals(AllIcons.RunConfigurations.TestFailed, icon(file.child("test_sub")))
        assertEquals(AllIcons.RunConfigurations.TestFailed, icon(file))
    }
}
