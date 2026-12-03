package dev.basedpython.pycharm.run.test.report

import dev.basedpython.pycharm.run.model.ByReplies
import dev.basedpython.pycharm.run.test.report.ByTestReport.Outcome
import dev.basedpython.pycharm.run.test.report.ByTestReport.Relation
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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

    private companion object {
        val GATHER = ByTestReport.Frame("tests/test_report.py", 132, "gather", library = false, test = false, args = emptyMap(), locals = emptyMap())
        val HELPER = ByTestReport.Frame("tests/test_report.py", 12, "helper", library = false, test = false, args = emptyMap(), locals = emptyMap())
    }

    @Test
    fun `a right side says whether a loop's body holds its assertion`() {
        val accept = ByReplies.pytestAccept().output("/p").lineSequence()
            .mapNotNull { ServiceMessage.parse(it) }
            .filter { it.messageName == ByTestReport.MESSAGE }
            .associate { it.attributes.getValue("nodeId").substringAfter("::") to checkNotNull(ByTestReport.parse(it.attributes.getValue("data"))) }
        val repeated = accept.mapValues { (_, report) -> report.exception?.comparison?.rightRange?.repeated }
        // a for, a while, a function defined in a for's body, and a subtest's in a for; not a loop's else, which runs once
        for (test in listOf("test_loop", "test_while", "test_function_in_loop", "test_subtests[sub]2")) assertEquals(true, repeated[test], test)
        for (test in listOf("test_loop_else", "test_str", "test_helper", "test_square_three")) assertEquals(false, repeated[test], test)
        // and nothing where by sends no rightRange
        assertNull(repeated["test_walrus"])
    }

    @Test
    fun `a right side says whether the test's own function holds its assertion`() {
        val accept = ByReplies.pytestAccept().output("/p").lineSequence()
            .mapNotNull { ServiceMessage.parse(it) }
            .filter { it.messageName == ByTestReport.MESSAGE }
            .associate { it.attributes.getValue("nodeId").substringAfter("::") to checkNotNull(ByTestReport.parse(it.attributes.getValue("data"))) }
        val inTest = accept.mapValues { (_, report) -> report.exception?.comparison?.rightRange?.inTest }
        // its body, a loop's in it, a function and a class's method defined in it, a .by trailing lambda's block, once or not
        for (test in listOf("test_str", "test_nested_function", "test_class_in_test", "test_by_trailing_lambda", "test_by_once_block", "test_loop")) {
            assertEquals(true, inTest[test], test)
        }
        // a helper of the test's file, of a .by too, and the decorated def of a test whose decorator sets no __wrapped__,
        // the function it returned being the one pytest runs as the test, the frame marked test
        for (test in listOf("test_helper", "test_square_three", "test_by_helper", "test_decorated")) assertEquals(false, inTest[test], test)
        assertEquals(listOf("run" to true, "test_decorated" to false), accept.getValue("test_decorated").frames.map { it.function to it.test })
        // and nothing where by sends no rightRange
        assertNull(inTest["test_walrus"])
        assertNull(inTest["test_other_file"])
    }

    @Test
    fun `every finished test and subtest is reported`() {
        // 40 tests, the 3 subtests of one, the subtest of another and the 4 of a third
        assertEquals(48, reports.size)
        assertEquals(
            mapOf(Outcome.FAILED to 24, Outcome.PASSED to 12, Outcome.ERROR to 3, Outcome.XPASSED to 2, Outcome.XFAILED to 3, Outcome.SKIPPED to 4),
            reports.values.groupingBy { it.outcome }.eachCount(),
        )
    }

    /**
     * The reason pytest holds of a skip, an xfail and an xpass, strict or not, without pytest's `Skipped: `
     * and `[NOTRUN] `, and where a skip came from: the line that called `pytest.skip()`, and a mark's or a
     * fixture's at the test's first line, its first decorator, as pytest puts it.
     */
    @Test
    fun `a skip, an xfail and an xpass have their reason, and a skip where it came from`() {
        fun place(line: Int) = ByTestReport.Place("tests/test_report.py", line)
        val expected = mapOf(
            "test_skip" to ("not here" to place(97)),
            "test_skip_call" to ("not today" to place(235)),
            "test_skipif" to ("python 3 has it" to place(238)),
            "test_skip_fixture" to ("no database here" to place(248)),
            "test_xfail" to ("known bug" to null),
            "test_xfail_not_run" to ("hangs" to null),
            "test_xfail_call" to ("not ready" to null),
            "test_xpass" to ("flaky" to null),
            "test_strict" to ("fixed" to null),
        )
        assertEquals(expected, expected.keys.associateWith { reports.getValue(it).let { report -> report.reason to report.skippedAt } })
        // xfail(run=False) says it was not run in its exception's message alone
        assertEquals("_pytest.outcomes.XFailed" to "[NOTRUN] hangs", reports.getValue("test_xfail_not_run").exception?.let { it.type to it.message })
        // nor have a pass or a failure any
        for (test in listOf("test_output", "test_dict")) assertEquals(null to null, reports.getValue(test).let { it.reason to it.skippedAt }, test)
    }

    /** What each subtest was given, as its heading writes it, as `by` read it: its keywords left out where they read more than one way. */
    @Test
    fun `a subtest has what it was given`() {
        assertEquals(ByTestReport.Subtest("item", mapOf("i" to "1")), reports.getValue("test_sub[sub]2").subtest)
        assertEquals(ByTestReport.Subtest("one", emptyMap()), reports.getValue("test_sub_log[sub]1").subtest)
        assertEquals(
            listOf(
                ByTestReport.Subtest("alone", emptyMap()),
                ByTestReport.Subtest(null, mapOf("i" to "1", "word" to "'a'")),
                ByTestReport.Subtest("both", mapOf("n" to "3")),
                // (a='x, b=1', b=2) reads as a='x too
                ByTestReport.Subtest(null, null),
            ),
            (1..4).map { reports.getValue("test_sub_kinds[sub]$it").subtest },
        )
        assertEquals(listOf("i", "word"), reports.getValue("test_sub_kinds[sub]2").subtest?.params?.keys?.toList())
        // a test is none
        assertNull(reports.getValue("test_sub_kinds").subtest)
    }

    /** The session as `by` sent it, under pytest-xdist by the pytest that started the workers, with each plugin pytest's header names. */
    @Test
    fun `the session is read as by sent it`() {
        fun session(output: String) = output.lineSequence().mapNotNull { ServiceMessage.parse(it) }
            .single { it.messageName == ByTestSession.MESSAGE }.let { checkNotNull(ByTestSession.parse(it.attributes.getValue("data"))) }
        val recording = ByReplies.pytestReport()
        val xdist = session(recording.output("xdist", "/p"))
        assertEquals(
            listOf("by-pytest 0", "pytest-xdist 3.8.0", "pytest-timeout 2.4.0", "pytest-mock 3.17.0", "pytest-rerunfailures 16.7"),
            xdist.plugins.map { "${it.name} ${it.version}" },
        )
        assertEquals(listOf("pytest-xdist", "pytest-timeout", "pytest-mock", "pytest-rerunfailures"), xdist.shownPlugins.map { it.name })
        assertTrue(xdist.xdist)
        assertEquals(listOf("-v", "-n", "2", "tests/test_report.py::test_skip_call", "tests/test_report.py::test_sub_kinds"), xdist.args)
        val plain = session(recording.output("/p"))
        assertFalse(plain.xdist)
        assertEquals("/p/pyproject.toml" to "/p", plain.configfile to plain.rootdir)
        assertNull(ByTestSession.parse("""{"python": {}}"""))
    }

    @Test
    fun `a parametrized failure has its parameters, their values and the two sides of its ==`() {
        val square = reports.getValue("test_square[3-10]")
        assertEquals(Outcome.FAILED, square.outcome)
        assertEquals("call", square.phase)
        assertEquals(listOf(ByTestReport.Param(listOf("n", "sq"), "3-10", fixture = false)), square.params)
        assertEquals(mapOf("n" to "3", "sq" to "10"), square.paramReprs)
        val range = ByTestReport.SourceRange("tests/test_report.py", 41, 41, 20, 22, literal = false, repeated = false, inTest = true)
        assertEquals(
            ByTestReport.Raised("AssertionError", "assert (3 * 3) == 10", listOf("assert (3 * 3) == 10"), ByTestReport.Comparison("==", "9", "10", range, actualLiteral = "9")),
            square.exception,
        )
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
    fun `a group has its own frames and its members, each with theirs, its causes and its own members`() {
        val group = reports.getValue("test_group")
        assertEquals(listOf(120), group.frames.map { it.line })
        val members = checkNotNull(group.exception?.group)
        assertEquals(listOf("ValueError" to "one", "TypeError" to "two"), members.members.map { it.type to it.message })
        assertEquals(0, members.omitted)
        assertNull(members.members[0].group)
        val many = reports.getValue("test_group_many")
        assertEquals(listOf(168), many.frames.map { it.line })
        val outer = checkNotNull(many.exception?.group)
        // python writes 15 of the 18 members, and says how many more
        assertEquals(15 to 3, outer.members.size to outer.omitted)
        val inner = outer.members[0]
        assertEquals("ExceptionGroup" to "inner (2 sub-exceptions)", inner.type to inner.message)
        assertEquals(listOf(140), inner.frames.map { it.line })
        assertEquals(listOf("KeyError" to "'k'", "TypeError" to "t"), checkNotNull(inner.group).members.map { it.type to it.message })
        assertEquals(ByTestReport.Member("ValueError", "bad 13", listOf(GATHER, HELPER), emptyList(), null), outer.members.last())
    }

    @Test
    fun `a group's causes are its own, and a member's its own`() {
        val group = reports.getValue("test_group_cause")
        assertEquals(listOf(Triple("ValueError", "bad 30", Relation.CAUSE)), group.causes.map { Triple(it.type, it.message, it.relation) })
        assertEquals(listOf(173, 12), group.causes.single().frames.map { it.line })
        val wrapped = checkNotNull(group.exception?.group).members[0]
        assertEquals("RuntimeError" to "member wrapped", wrapped.type to wrapped.message)
        assertEquals(listOf(150), wrapped.frames.map { it.line })
        assertEquals(listOf(Triple("ValueError", "bad 31", Relation.CAUSE)), wrapped.causes.map { Triple(it.type, it.message, it.relation) })
        assertEquals(listOf(147, 12), wrapped.causes.single().frames.map { it.line })
        // a group raised from: the cause is the group, with its members
        val from = reports.getValue("test_from_group").causes.single()
        assertEquals("ExceptionGroup" to listOf(180), from.type to from.frames.map { it.line })
        assertEquals(listOf("ValueError", "KeyError"), checkNotNull(from.group).members.map { it.type })
    }

    @Test
    fun `a group nested deeper than python writes has its frames and no members`() {
        val deep = reports.getValue("test_group_deep")
        assertEquals("ExceptionGroup", deep.exception?.type)
        assertEquals(listOf(186), deep.frames.map { it.line })
        assertNull(deep.exception?.group)
    }

    @Test
    fun `a teardown that failed after the call or setup is the report's teardown`() {
        val call = reports.getValue("test_call_and_teardown")
        assertEquals(Outcome.FAILED to "call", call.outcome to call.phase)
        assertEquals("ValueError" to listOf(190, 12), call.exception?.type to call.frames.map { it.line })
        val teardown = checkNotNull(call.teardown)
        assertEquals(ByTestReport.Raised("OSError", "cleanup failed", listOf("OSError: cleanup failed"), null), teardown.raised)
        assertEquals(listOf(23), teardown.frames.map { it.line })
        val setup = reports.getValue("test_setup_and_teardown")
        assertEquals(Outcome.ERROR to "setup", setup.outcome to setup.phase)
        assertEquals("RuntimeError", setup.exception?.type)
        assertEquals("OSError", setup.teardown?.raised?.type)
        val group = checkNotNull(reports.getValue("test_call_and_group_teardown").teardown)
        assertEquals(listOf("OSError" to "disk", "OSError" to "net"), checkNotNull(group.raised.group).members.map { it.type to it.message })
        assertEquals(listOf(164), group.frames.map { it.line })
        // a teardown that decided the test is its exception, not a teardown of it
        assertNull(reports.getValue("test_teardown_error").teardown)
    }

    /**
     * An explanation pytest's own cut cut, of an assertion that explained one comparison, is sent without
     * the blank line and the `...Full output truncated` pytest adds, and is `truncated`; the `...` pytest
     * ends the last kept line with stays. One that explained two comparisons keeps both footers, and is not.
     */
    @Test
    fun `an explanation pytest cut is without its footer, and truncated`() {
        val footer = "...Full output truncated"
        val eq = checkNotNull(reports.getValue("test_cut_eq").exception)
        assertTrue(eq.truncated)
        assertEquals("  - LINE 5...", eq.explanation.last())
        assertTrue(eq.explanation.none { footer in it }, eq.explanation.toString())
        // the message keeps pytest's text
        assertTrue(checkNotNull(eq.message).endsWith("$footer, use '-vv' to show"), eq.message)
        assertEquals("==", eq.comparison?.op)
        val notIn = checkNotNull(reports.getValue("test_cut_not_in").exception)
        assertTrue(notIn.truncated)
        assertNull(notIn.comparison)
        assertEquals(listOf("  'line 5' is contained here:", "    line 0"), notIn.explanation.subList(2, 4))
        assertEquals("    line 4...", notIn.explanation.last())
        // a dict's, its differing items before what was cut of its full diff
        assertTrue(checkNotNull(reports.getValue("test_dict").exception).truncated)
        val or = checkNotNull(reports.getValue("test_cut_or").exception)
        assertFalse(or.truncated)
        assertEquals(2, or.explanation.count { footer in it }, or.explanation.toString())
        val teardown = checkNotNull(reports.getValue("test_call_and_cut_teardown").teardown).raised
        assertTrue(teardown.truncated)
        assertEquals("  - LINE 5...", teardown.explanation.last())
        assertNull(teardown.comparison)
        // nothing was cut
        assertFalse(checkNotNull(reports.getValue("test_text").exception).truncated)
        assertFalse(checkNotNull(reports.getValue("test_call_and_cut_teardown").exception).truncated)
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
