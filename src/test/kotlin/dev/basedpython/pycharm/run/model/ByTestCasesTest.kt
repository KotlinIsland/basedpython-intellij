package dev.basedpython.pycharm.run.model

import com.google.gson.Gson
import dev.basedpython.pycharm.lsp.ext.ByTestItemReply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The cases of a parametrized test, as `by/testItems` is to give them in the format agreed with `by`:
 * a function's children of kind `case`, each with its node id and pytest's name for it, and a row when
 * there is one to point at. No `by` gives them yet, so the answers here are written by hand to that
 * format.
 */
class ByTestCasesTest {

    private fun items(json: String): List<ByTestItem> =
        Gson().fromJson(json, Array<ByTestItemReply>::class.java).map(ByTestItem::of)

    private fun range(line: Int, start: Int, end: Int) =
        """{"start":{"line":$line,"character":$start},"end":{"line":$line,"character":$end}}"""

    /**
     * ```
     * 0 class TestA:
     * 1     @pytest.mark.parametrize("x", [
     * 2         1,
     * 3         pytest.param(2, id="two"),
     * 4     ])
     * 5     @pytest.mark.parametrize("y", [3])
     * 6     def test_x(self, x, y): ...
     * ```
     * The stacked `parametrize` makes cases no one row makes, so these have none; the class's own are
     * given one each, as a one-`parametrize` test's would be.
     */
    private val answer = """
        [{"name":"TestA","kind":"class","id":"TestA","unittest":false,
          "range":${range(0, 0, 40)},"selectionRange":${range(0, 6, 11)},
          "children":[
            {"name":"test_x","kind":"function","id":"TestA::test_x","unittest":false,
             "range":{"start":{"line":1,"character":4},"end":{"line":6,"character":30}},"selectionRange":${range(6, 8, 14)},
             "children":[
               {"kind":"case","id":"TestA::test_x[3-1]","name":"test_x[3-1]","unittest":false,"children":[]},
               {"kind":"case","id":"TestA::test_x[3-two]","name":"test_x[3-two]","unittest":false,"children":[]}
             ]},
            {"name":"test_rows","kind":"function","id":"TestA::test_rows","unittest":false,
             "range":{"start":{"line":7,"character":4},"end":{"line":10,"character":30}},"selectionRange":${range(10, 8, 17)},
             "children":[
               {"kind":"case","id":"TestA::test_rows[1]","name":"test_rows[1]","unittest":false,"children":[],
                "range":${range(8, 8, 9)},"selectionRange":${range(8, 8, 9)}},
               {"kind":"case","id":"TestA::test_rows[two]","name":"test_rows[two]","unittest":false,"children":[],
                "range":${range(9, 8, 33)},"selectionRange":${range(9, 8, 33)}}
             ]},
            {"kind":"error","id":"TestA::test_broken","name":"test_broken","children":[],"range":${range(11, 4, 20)},"selectionRange":${range(11, 8, 19)}},
            {"kind":"fixture-ish","id":"TestA::test_future","name":"test_future","children":[]}
          ]},
         {"name":"test_old","id":"test_old","range":${range(13, 0, 20)},"selectionRange":${range(13, 4, 12)},"children":[]}]
    """.trimIndent()

    @Test
    fun `a function's cases are its children, each with its node id and pytest's name`() {
        val test = items(answer).walk().single { it.name == "test_x" }
        assertEquals(listOf("TestA::test_x[3-1]", "TestA::test_x[3-two]"), test.children.map { it.id })
        assertEquals(listOf("test_x[3-1]", "test_x[3-two]"), test.children.map { it.name })
        assertTrue(test.children.all { it.isCase && !it.isClass })
        assertEquals(listOf("TestA", "test_x[3-1]"), test.children.first().symbols)
    }

    @Test
    fun `a case with no row has no range, and one with a row has it`() {
        val all = items(answer).walk().toList()
        assertNull(all.single { it.id == "TestA::test_x[3-1]" }.selectionRange)
        assertEquals(9, all.single { it.id == "TestA::test_rows[two]" }.selectionRange?.start?.line)
    }

    /** `error` is pytest's collection's, which another part of the plugin draws; an unknown kind is a newer `by`'s. */
    @Test
    fun `items of a kind not known are kept but never walked, so nothing runs or marks them`() {
        val testA = items(answer).first()
        assertEquals(4, testA.children.size)
        assertEquals(listOf("test_x", "test_rows"), testA.runnableChildren.map { it.name })
        assertFalse(items(answer).walk().any { it.name == "test_broken" || it.name == "test_future" })
        assertEquals(4, testA.testCount)
    }

    /** A `by` from before `kind` gave none: every item was a class or a function then. */
    @Test
    fun `an item with no kind is a test`() {
        val old = items(answer).last()
        assertTrue(old.runnable)
        assertFalse(old.isClass || old.isCase)
        assertEquals(1, old.testCount)
    }

    @Test
    fun `a case's row is the innermost declaration there, and a line between rows is the test's`() {
        val all = items(answer)
        assertEquals("TestA::test_rows[two]", all.innermostAt(9, 10)?.id)
        assertEquals("TestA::test_rows", all.innermostAt(10, 10)?.id)
        // a case with no range is never found by position
        assertEquals("TestA::test_x", all.innermostAt(6, 10)?.id)
    }

    @Test
    fun `going to a case lands on its row, or on its test where it has none`() {
        val all = items(answer)
        assertEquals("TestA::test_rows[two]", all.declarationOf("TestA::test_rows[two]")?.id)
        assertEquals("TestA::test_x", all.declarationOf("TestA::test_x[3-1]")?.id)
        // a case `by` did not name, from a run, is its test's
        assertEquals("TestA::test_rows", all.declarationOf("TestA::test_rows[99]")?.id)
        assertNull(all.declarationOf("TestA::test_broken"))
    }

    @Test
    fun `a node id's names split at each separator outside a case's parameters`() {
        assertEquals(listOf("TestA", "test_x[a::b]"), nodeNames("TestA::test_x[a::b]"))
        assertEquals(listOf("test_x[[1]-x]"), nodeNames("test_x[[1]-x]"))
        assertEquals(listOf("TestA", "TestB", "test_y"), nodeNames("TestA::TestB::test_y"))
        assertEquals(emptyList<String>(), nodeNames(""))
    }
}
