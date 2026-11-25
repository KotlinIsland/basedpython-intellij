package dev.basedpython.pycharm.run.test.tree

import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The key a test goes by ([ByTestKeys]): the project's file and the test's `by/testItems` id, and nothing that moves. */
@TestFixtures
class ByTestKeysTest {

    private val fixture by codeInsightFixture()

    private val project get() = fixture.project

    @Test
    fun `a file in the project's directory is named from it, and one outside it by its whole path`() = onEdt {
        val base = project.basePath!!
        assertEquals("by_test_item://tests/test_a.by::TestA::test_x[two]", ByTestKeys.ofPath(project, "$base/tests/test_a.by", "TestA::test_x[two]"))
        assertEquals("by_test_item:///elsewhere/test_a.py::test_b", ByTestKeys.ofPath(project, "/elsewhere/test_a.py", "test_b"))
        assertEquals("by_test_item://tests/test_a.by", ByTestKeys.ofPath(project, "$base/tests/test_a.by", null))
    }

    @Test
    fun `a key is taken apart at the first separator, which a case's parameters may follow with more`() {
        assertEquals(ByTestKeys.Key("tests/test_a.by", "TestA::test_x[a::b]"), ByTestKeys.parse("tests/test_a.by::TestA::test_x[a::b]"))
        assertEquals(ByTestKeys.Key("/p/tests/test_a.by", null), ByTestKeys.parse("/p/tests/test_a.by"))
        assertEquals("TestA::test_b[1]", ByTestKeys.idOf("tests/test_a.py::TestA::test_b[1]"))
        assertNull(ByTestKeys.idOf("tests/test_a.py"))
    }

    @Test
    fun `the editor's key for a file is the one that names it back`() = onEdt {
        val file = fixture.addFileToProject("tests/test_back.by", "def test_b(): ...\n").virtualFile
        val url = ByTestKeys.of(project, file, "test_b")
        val key = ByTestKeys.parse(url.removePrefix(ByTestKeys.PROTOCOL + "://"))
        assertEquals("test_b", key.id)
        assertEquals(file, ByTestKeys.file(project, key))
    }
}
