package dev.basedpython.pycharm.run.test.report

import dev.basedpython.pycharm.run.model.ByReplies
import dev.basedpython.pycharm.run.test.report.ByTestReport.Outcome
import dev.basedpython.pycharm.run.test.report.ByTestReport.Relation
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Each `byTestReport` a real `by` sent ([ByReplies.pytestReport]), read as its model. */
class ByTestReportTest {

    private val reports: Map<String, ByTestReport> by lazy {
        ByReplies.pytestReport().output("/p").lineSequence()
            .mapNotNull { ServiceMessage.parse(it) }
            .filter { it.messageName == ByTestReport.MESSAGE }
            .associate { it.attributes.getValue("nodeId").substringAfter("::") to checkNotNull(ByTestReport.parse(it.attributes.getValue("data"))) }
    }

    @Test
    fun `every finished test and subtest is reported`() {
        // 22 tests, and the 3 subtests of one
        assertEquals(25, reports.size)
        assertEquals(
            mapOf(Outcome.FAILED to 12, Outcome.PASSED to 7, Outcome.ERROR to 2, Outcome.XPASSED to 2, Outcome.XFAILED to 1, Outcome.SKIPPED to 1),
            reports.values.groupingBy { it.outcome }.eachCount(),
        )
    }

    @Test
    fun `a parametrized failure has its parameters, their values and the two sides of its ==`() {
        val square = reports.getValue("test_square[3-10]")
        assertEquals(Outcome.FAILED, square.outcome)
        assertEquals("call", square.phase)
        assertEquals(listOf(ByTestReport.Param(listOf("n", "sq"), "3-10", fixture = false)), square.params)
        assertEquals(mapOf("n" to "3", "sq" to "10"), square.paramReprs)
        assertEquals(ByTestReport.Raised("AssertionError", "assert (3 * 3) == 10", listOf("assert (3 * 3) == 10"), ByTestReport.Comparison("==", "9", "10")), square.exception)
        val frame = square.frames.single()
        assertEquals(ByTestReport.Frame("tests/test_report.py", 41, "test_square", library = false, test = true, args = mapOf("n" to "3", "sq" to "10"), locals = emptyMap()), frame)
        // a passing case has no values
        assertEquals(emptyMap<String, String>(), reports.getValue("test_square[2-4]").paramReprs)
        assertEquals(emptyList<ByTestReport.Param>(), reports.getValue("test_dict").params)
    }

    @Test
    fun `a dict's sides are one item a line`() {
        val comparison = checkNotNull(reports.getValue("test_dict").exception?.comparison)
        assertEquals("{\n    'a': 1,\n    'b': [\n        1,\n        2,\n        3,\n    ],\n    'c': 'x',\n}", comparison.left)
        assertTrue(comparison.right.contains("        4,\n"), comparison.right)
    }

    @Test
    fun `a parametrized fixture's piece is a fixture's, and ids name a piece`() {
        assertEquals(listOf(ByTestReport.Param(listOf("db"), "postgres", fixture = true)), reports.getValue("test_db[postgres]").params)
        assertEquals(mapOf("db" to "'postgres'"), reports.getValue("test_db[postgres]").paramReprs)
        assertEquals(listOf(ByTestReport.Param(listOf("word"), "long", fixture = false)), reports.getValue("test_ids[long]").params)
    }

    @Test
    fun `a helper's frame is the test's callee, a library's frames are a library's`() {
        assertEquals(listOf(45 to true, 12 to false), reports.getValue("test_helper").frames.map { it.line to it.test })
        assertEquals(mapOf("x" to "1"), reports.getValue("test_helper").frames[1].args)
        val library = reports.getValue("test_library").frames
        assertEquals(listOf(false, true, true, true), library.map { it.library })
        assertEquals("/python/lib/python3.15/json/__init__.py", library[1].file)
    }

    @Test
    fun `a chained exception is a cause or a context, the innermost first`() {
        val cause = reports.getValue("test_cause")
        assertEquals("RuntimeError", cause.exception?.type)
        assertEquals(listOf(Triple("ValueError", "bad 2", Relation.CAUSE)), cause.causes.map { Triple(it.type, it.message, it.relation) })
        assertEquals(listOf(50, 12), cause.causes.single().frames.map { it.line })
        assertEquals(Relation.CONTEXT, reports.getValue("test_context").causes.single().relation)
    }

    @Test
    fun `what a test logged and warned is its sections`() {
        val output = reports.getValue("test_output")
        assertEquals(
            listOf(ByTestReport.LogRecord("WARNING", "app", "cache miss", "tests/test_report.py", 69), ByTestReport.LogRecord("ERROR", "app", "cache down", "tests/test_report.py", 70)),
            output.log,
        )
        assertEquals(listOf(ByTestReport.Warning("DeprecationWarning", "old", "tests/test_report.py", 71)), output.warnings)
        assertNull(output.exception)
    }

    @Test
    fun `a setup or teardown error is of its phase`() {
        assertEquals(Outcome.ERROR to "setup", reports.getValue("test_setup_error").let { it.outcome to it.phase })
        assertEquals(Outcome.ERROR to "teardown", reports.getValue("test_teardown_error").let { it.outcome to it.phase })
        assertEquals(Outcome.SKIPPED to "setup", reports.getValue("test_skip").let { it.outcome to it.phase })
    }

    @Test
    fun `what is not a report as by documents it is none`() {
        assertNull(ByTestReport.parse("{"))
        assertNull(ByTestReport.parse("[]"))
        assertNull(ByTestReport.parse("""{"frames": [{"line": 1}]}"""))
        // an outcome of a later by is no outcome this plugin knows
        assertNull(ByTestReport.parse("""{"outcome": "rerun"}""")?.outcome)
    }
}
