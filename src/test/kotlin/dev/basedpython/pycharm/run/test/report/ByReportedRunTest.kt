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
        // the file's tests and the class's, TestSkipClass a suite in the file
        val tests = tree.allTests.filterIsInstance<SMTestProxy>().filter { it !== tree && it !== file && !it.isSuite }
        assertEquals(52, tests.size)
        for (test in tests) assertNotNull(run.reports.of(test)?.report, test.name)
        assertEquals(ByTestReport.Outcome.FAILED, run.reports.of(tree.find("[item] (i=1)"))?.report?.outcome)
        assertFalse(tree.printed().contains("byTestReport"), tree.printed())
        // a suite is told of by its tests alone
        assertNull(run.reports.of(file))
        assertTrue(run.reports.reported)
    }

    /**
     * The session `by` tells of in `bySession`, right after `enteredTheMatrix`, is kept with the run's reports,
     * and never printed: the platform, which knows no such message, printed it as the run's output and
     * warned of an unexpected service message.
     */
    @Test
    fun `the session is kept, and never printed`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val root = run.testFile.path.removeSuffix("/${ByRecordedConsole.TEST_FILE}")
        assertEquals(
            ByTestSession(
                python = ByTestSession.Python("3.15.2", "CPython", "$root/.venv/bin/python3"),
                pytest = "9.2.0",
                plugins = listOf(ByTestSession.Plugin("by-pytest", "0")),
                rootdir = root,
                configfile = "$root/pyproject.toml",
                args = listOf("-v"),
                xdist = false,
            ),
            run.reports.session,
        )
        val printed = tree.printed()
        assertFalse(printed.contains("bySession"), printed)
        // pytest's own header is the run's output, as it always was
        assertTrue(printed.contains("test session starts"), printed)
    }

    /**
     * The workers pytest-xdist started, as `by` tells of them in `byWorkers`, after `bySession` and before the
     * first test, are kept with the run's reports and never printed: the platform printed the message as the
     * run's output, between pytest's `created: 2/2 workers` and `2 workers [2 items]`, and warned of an
     * unexpected service message. `-n auto` is the number pytest-xdist made of it, 16, cut to 2 by
     * `--maxprocesses`; a run that names its tests asked for as many as `by` cut `-n` to; a run without
     * workers sends none.
     */
    @Test
    fun `the workers are kept, and never printed`() = onEdt {
        run.addProbe()
        val auto = run.run(output = { run.recording.output("xdistAuto", it) }, last = "test_sub_kinds")
        assertEquals(ByTestWorkers(workers = 2, asked = 16), run.reports.workers)
        val printed = auto.printed()
        assertFalse(printed.contains("byWorkers"), printed)
        // pytest-xdist's own lines are the run's output, as they always were
        assertTrue(printed.contains("created: 2/2 workers\n2 workers [2 items]\n"), printed)
        run.run(output = { run.recording.output("xdist", it) }, last = "test_sub_kinds")
        assertEquals(ByTestWorkers(workers = 2, asked = 2), run.reports.workers)
        run.run()
        assertNull(run.reports.workers)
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
        val tree = run.run(output = { run.recording.output("liveLog", it) }, last = "test_sub_log")
        val live = checkNotNull(run.reports.of(tree.find("test_live")))
        assertEquals("", live.stderr)
        assertEquals(listOf(Section.LIVE_LOG, Section.LIVE_LOG), live.sections.map { it.key })
        assertEquals("WARNING  app:test_report.py:125 live two\n", live.sections[1].text)
    }

    /**
     * A record the test logs after a subtest is still of its call, where `by` before eb5c0c1b8 sent it
     * under pytest's `live log logreport`, of no phase; a subtest's records are the test's live log, and
     * the subtest's own captured log too.
     */
    @Test
    fun `the live log after a subtest is still the test's call`() = onEdt {
        run.addProbe()
        val tree = run.run(output = { run.recording.output("liveLog", it) }, last = "test_sub_log")
        val test = checkNotNull(run.reports.of(tree.find("test_sub_log")))
        assertEquals(
            listOf(
                Triple(Section.LIVE_LOG, "call", "----- live log call -----\nWARNING  app:test_report.py:202 before\n"),
                Triple(Section.LIVE_LOG, "call", "WARNING  app:test_report.py:204 inside\n"),
                Triple(Section.LIVE_LOG, "call", "WARNING  app:test_report.py:205 after\n"),
            ),
            test.sections.map { Triple(it.key, it.phase, it.text) },
        )
        assertEquals(listOf("before", "inside", "after"), test.report?.log?.map { it.message })
        val subtest = checkNotNull(run.reports.of(tree.find("[one]")))
        assertEquals(listOf(Section.LOG to "----- Captured log call -----\nWARNING  app:test_report.py:204 inside\n"), subtest.sections.map { it.key to it.text })
        assertEquals(emptyList<ByTestReport.LogRecord>(), subtest.report?.log)
        assertFalse(tree.printed().contains("logreport"), tree.printed())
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
        // a group, at the line it was raised on
        assertEquals(120, record("test_group").failedLine)
        assertEquals(168, record("test_group_many").failedLine)
        // a failed call whose teardown failed too: the call's
        assertEquals(190, record("test_call_and_teardown").failedLine)
        assertEquals("ValueError: bad 40", record("test_call_and_teardown").errorMessage)
        assertEquals("tests/test_report.py:12", top("test_call_and_teardown"))
        assertEquals("tests/test_report.py:17", top("test_setup_and_teardown"))
    }

    /** pytest's text of each failure is not read: without it, each test is kept as it is with it. */
    @Test
    fun `no traceback is read where the report has the frames`() = onEdt {
        run.addProbe()
        run.run(edit = ::withoutDetails)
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
        /** What starts a `testFailed`'s `details`, pytest's text of the failure. */
        const val DETAILS = " details='"

        /**
         * [line] without its [DETAILS], read to the quote that ends them, past each `|` escape: not by a
         * regex, whose repeated group overflows the stack on a group's text.
         */
        fun withoutDetails(line: String): String {
            val start = line.indexOf(DETAILS).takeIf { it >= 0 } ?: return line
            var at = start + DETAILS.length
            while (line[at] != '\'') at += if (line[at] == '|') 2 else 1
            return line.removeRange(start, at + 1)
        }
    }
}
