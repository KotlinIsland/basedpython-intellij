package dev.basedpython.pycharm.run.test.failure

import dev.basedpython.pycharm.run.model.ByReplies
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage
import jetbrains.buildServer.messages.serviceMessages.ServiceMessageTypes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The frames of the tracebacks pytest writes, read from what `by`'s reporter sent of real failures
 * ([ByFailureOutputs]): each style's frames, outermost first, with the function each is in.
 */
class ByTracebacksTest {

    private val inPlace = ByFailureOutputs.failures(ByFailureOutputs.IN_PLACE, "/p")

    private fun frames(test: String, of: Map<String, ServiceMessage> = inPlace): List<ByTestFrame> =
        ByTracebacks.frames(checkNotNull(of[test]) { test }.attributes.getValue("details"))

    @Test
    fun `an assert in the test is the test's one frame`() {
        assertEquals(listOf(ByTestFrame("tests/test_fail.by", 15, "test_assert_in_test")), frames("test_assert_in_test"))
    }

    @Test
    fun `an assert in a helper of the same file is a frame below the test's call`() {
        assertEquals(
            listOf(ByTestFrame("tests/test_fail.by", 19, "test_assert_in_helper"), ByTestFrame("tests/test_fail.by", 10, "helper")),
            frames("test_assert_in_helper"),
        )
    }

    @Test
    fun `a raise in another file of the project is its frame`() {
        assertEquals(
            listOf(ByTestFrame("tests/test_fail.by", 23, "test_other_file"), ByTestFrame("calc/checks.py", 3, "check_positive")),
            frames("test_other_file"),
        )
    }

    /** pytest's `auto` writes the entries between the first and the last short: `path:line: in function`. */
    @Test
    fun `a raise in a library is read through the short entries in the middle`() {
        assertEquals(
            listOf(
                ByTestFrame("tests/test_fail.by", 27, "test_library_raise"),
                ByTestFrame("/usr/lib/python3.15/json/__init__.py", 371, "loads"),
                ByTestFrame("/usr/lib/python3.15/json/decoder.py", 358, "decode"),
                ByTestFrame("/usr/lib/python3.15/json/decoder.py", 374, "raw_decode"),
            ),
            frames("test_library_raise"),
        )
    }

    @Test
    fun `a fixture that raised is the fixture's frame, after its decorator`() {
        assertEquals(listOf(ByTestFrame("tests/test_fail.by", 32, "broken")), frames("test_fixture_error"))
    }

    @Test
    fun `a parametrized case's frame is its function's, and a method's its own`() {
        assertEquals(listOf(ByTestFrame("tests/test_fail.by", 41, "test_param")), frames("test_param[2]"))
        assertEquals(listOf(ByTestFrame("tests/test_fail.by", 46, "test_method")), frames("test_method"))
    }

    /** A staged run of 0.0.3 writes the `.by`'s own lines, by the path of the project's file. */
    @Test
    fun `a staged run's frames name the project's files`() {
        val staged = ByFailureOutputs.failures(ByFailureOutputs.STAGED, "/p")
        assertEquals(
            listOf(ByTestFrame("/p/tests/test_fail.by", 23, "test_other_file"), ByTestFrame("/p/calc/checks.py", 3, "check_positive")),
            frames("test_other_file", staged),
        )
    }

    /** Only the traceback the test failed with counts: the one after the cause. */
    @Test
    fun `of a chained exception the last traceback is read, in every style`() {
        val raised = ByTestFrame("tests/test_chain.by", 8, "test_chained")
        assertEquals(listOf(raised), frames("test_chained", ByFailureOutputs.failures(ByFailureOutputs.TB_LONG, "/p")))
        assertEquals(listOf(raised), frames("test_chained", ByFailureOutputs.failures(ByFailureOutputs.TB_SHORT, "/p")))
        val native = frames("test_chained", ByFailureOutputs.failures(ByFailureOutputs.TB_NATIVE, "/p"))
        assertEquals(ByTestFrame("/p/tests/test_chain.by", 8, "test_chained"), native.last())
        assertTrue(native.none { it.path.endsWith("checks.py") }, native.toString())
        assertTrue(native.dropLast(1).all { "/site-packages/" in it.path }, native.toString())
    }

    @Test
    fun `short and native tracebacks name each function`() {
        val short = ByFailureOutputs.failures(ByFailureOutputs.TB_SHORT, "/p")
        assertEquals(
            listOf(ByTestFrame("tests/test_fail.by", 23, "test_other_file"), ByTestFrame("calc/checks.py", 3, "check_positive")),
            frames("test_other_file", short),
        )
        val native = frames("test_other_file", ByFailureOutputs.failures(ByFailureOutputs.TB_NATIVE, "/p"))
        assertEquals(
            listOf(ByTestFrame("/p/tests/test_fail.by", 23, "test_other_file"), ByTestFrame("/p/calc/checks.py", 3, "check_positive")),
            native.takeLast(2),
        )
    }

    /** The reporter's `line` style keeps the exception and not where it was raised. */
    @Test
    fun `a line traceback has no frames, and its exception is its error line`() {
        val details = ByFailureOutputs.failures(ByFailureOutputs.TB_LINE, "/p").getValue("test_other_file").attributes.getValue("details")
        assertEquals(emptyList<ByTestFrame>(), ByTracebacks.frames(details))
        assertEquals("ValueError: not positive: -1", ByTracebacks.errorLine(details))
    }

    @Test
    fun `an argument's value and the lines of an exception are not frames`() {
        val details = """
            text = 'a.py:1: b'

                def test_x(text):
            >       assert text.endswith("c")
            E       AssertionError: x.py:2: nope

            tests/test_x.by:4: AssertionError
        """.trimIndent()
        assertEquals(listOf(ByTestFrame("tests/test_x.by", 4, "test_x")), ByTracebacks.frames(details))
    }

    @Test
    fun `nothing after a captured output section is read`() {
        val details = "tests/test_x.by:4: in test_x\n    f()\n----------------------------- Captured stdout call -----------------------------\nlog.py:9: in noise\n"
        assertEquals(listOf(ByTestFrame("tests/test_x.by", 4, "test_x")), ByTracebacks.frames(details))
        assertNull(ByTracebacks.errorLine(details))
    }

    /**
     * A test whose call failed and whose teardown then raised too is one failure, the call's, with the
     * teardown's report after it under pytest's heading of it, as a real `by` sent it
     * ([ByReplies.pytestTeamcity]); its frames, and the line it failed with, are its call's.
     */
    @Test
    fun `the teardown's report after a failed call's is not read`() {
        val failed = ByReplies.pytestTeamcity().output("/p").lineSequence()
            .mapNotNull { ServiceMessage.parse(it) }
            .single { it.messageName == ServiceMessageTypes.TEST_FAILED && it.attributes["name"] == "test_both" }
        val details = failed.attributes.getValue("details")
        assertTrue(details.contains("\n_____ ERROR at teardown of test_both _____\n"), details)
        assertEquals(listOf(ByTestFrame("tests/test_outcomes.py", 28, "test_both")), ByTracebacks.frames(details))
        assertEquals("assert 1 == 2", ByTracebacks.errorLine(details))
        // nor when the call wrote no exception line
        assertNull(ByTracebacks.errorLine(details.lineSequence().filterNot { it.startsWith("E       assert") }.joinToString("\n")))
    }
}
