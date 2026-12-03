package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.PsiLocation
import com.intellij.execution.TestStateStorage
import com.intellij.execution.testframework.sm.SMStacktraceParser
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.psi.PsiManager
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.run.test.report.ByRecordedConsole.Companion.find
import dev.basedpython.pycharm.run.test.report.ByRecordedConsole.Companion.printed
import dev.basedpython.pycharm.run.test.report.ByTestCapture.Section
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What the test configuration's console keeps of a run `by`'s reporter speaks for, beyond the platform's
 * own records, as a real `by` reported it ([dev.basedpython.pycharm.run.model.ByReplies.pytestReport]):
 * each test's `byTestReport`, which the console never prints, and its output taken apart, while the
 * console shows what it always has; and the record the platform keeps of each failed test, read from the
 * report's frames.
 */
@TestFixtures
class ByReportedRunTest {

    private val fixture by codeInsightFixture()

    private val project get() = fixture.project

    private val run by lazy { ByRecordedConsole(fixture) }

    @AfterEach
    fun forget() = run.forget()

    @Test
    fun `each test and subtest has its report, and nothing prints one`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val file = tree.children.single()
        val tests = tree.allTests.filterIsInstance<SMTestProxy>().filter { it !== tree && it !== file }
        assertEquals(25, tests.size)
        for (test in tests) assertNotNull(run.reports.of(test)?.report, test.name)
        assertEquals(ByTestReport.Outcome.FAILED, run.reports.of(tree.find("[item] (i=1)"))?.report?.outcome)
        assertFalse(tree.printed().contains("byTestReport"), tree.printed())
        // a suite is told of by its tests alone
        assertNull(run.reports.of(file))
        assertTrue(run.reports.reported)
    }

    @Test
    fun `what a test wrote is apart from by's sections, which the console still shows as they came`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val output = checkNotNull(run.reports.of(tree.find("test_output")))
        assertEquals("to stdout\n", output.stdout)
        assertEquals("to stderr\n", output.stderr)
        assertEquals(listOf(Section.LOG to "call", Section.WARNINGS to null), output.sections.map { it.key to it.phase })
        assertTrue(output.sections[0].text.startsWith("----- Captured log call -----\nWARNING  app:test_report.py:69 cache miss\n"), output.sections[0].text)
        val printed = tree.find("test_output").printed()
        assertTrue(printed.contains("to stderr\n----- Captured log call -----\nWARNING  app:test_report.py:69 cache miss"), printed)
        assertTrue(printed.contains("----- warnings -----\n") && printed.contains("DeprecationWarning: old"), printed)
        // a subtest's log is its section alone
        val subtest = checkNotNull(run.reports.of(tree.find("[item] (i=0)")))
        assertEquals("in 0\n", subtest.stdout)
        assertEquals("", subtest.stderr)
        assertEquals(listOf("----- Captured log call -----\nWARNING  app:test_report.py:106 sub 0\n"), subtest.sections.map { it.text })
    }

    @Test
    fun `the live log is a section of a record a message`() = onEdt {
        run.addProbe()
        val tree = run.run(output = { run.recording.output("liveLog", it) }, last = "test_sub")
        val live = checkNotNull(run.reports.of(tree.find("test_live")))
        assertEquals("", live.stderr)
        assertEquals(listOf(Section.LIVE_LOG, Section.LIVE_LOG), live.sections.map { it.key })
        assertEquals("WARNING  app:test_report.py:125 live two\n", live.sections[1].text)
    }

    @Test
    fun `a failure is kept at its report's frames`() = onEdt {
        run.addProbe()
        run.run()
        fun record(test: String) = checkNotNull(TestStateStorage.getInstance(project).getState(ByTestKeys.of(project, run.testFile, test))) { test }
        fun top(test: String) = record(test).topStacktraceLine?.substringAfterLast("/src/")
        // raised in a helper: the test's line, and the helper's
        assertEquals(45, record("test_helper").failedLine)
        assertEquals("tests/test_report.py:12", top("test_helper"))
        // raised in the standard library, which is no code of the project's
        assertEquals(63, record("test_library").failedLine)
        assertEquals("tests/test_report.py:63", top("test_library"))
        // raised from another: the line it was raised on, not its cause's
        assertEquals(52, record("test_cause").failedLine)
        assertEquals("RuntimeError: wrapped", record("test_cause").errorMessage)
        // a fixture's error is not on a line of the test's
        assertEquals(-1, record("test_setup_error").failedLine)
        assertEquals("tests/test_report.py:17", top("test_setup_error"))
        assertEquals("error at teardown: OSError: cleanup failed", record("test_teardown_error").errorMessage)
        assertEquals("tests/test_report.py:23", top("test_teardown_error"))
        // a test failed for its subtest, where its subtest failed
        assertEquals(107, record("test_sub").failedLine)
        assertEquals("[item] (i=1): assert 1 != 1", record("test_sub").errorMessage)
        assertEquals(111, record("test_db[postgres]").failedLine)
    }

    /** pytest's text of each failure is not read: without it, each test is kept as it is with it. */
    @Test
    fun `no traceback is read where the report has the frames`() = onEdt {
        run.addProbe()
        run.run(edit = { it.replace(DETAILS, "") })
        val record = checkNotNull(TestStateStorage.getInstance(project).getState(ByTestKeys.of(project, run.testFile, "test_helper")))
        assertEquals(45, record.failedLine)
        assertEquals("tests/test_report.py:12", record.topStacktraceLine?.substringAfterLast("/src/"))
    }

    @Test
    fun `the results tree opens a failed test at its report's frame`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val test = tree.find("test_helper")
        val psi = checkNotNull(PsiManager.getInstance(project).findFile(run.testFile))
        val navigatable = (run.console.properties as SMStacktraceParser).getErrorNavigatable(PsiLocation(psi), checkNotNull(test.stacktrace))
        // the deepest of its file, the helper's raise on line 12
        assertEquals(11, (navigatable as OpenFileDescriptor).line)
    }

    private companion object {
        /** A `testFailed`'s `details`, pytest's text of the failure. */
        val DETAILS = Regex(""" details='(?:[^'|]|\|.)*'""")
    }
}
