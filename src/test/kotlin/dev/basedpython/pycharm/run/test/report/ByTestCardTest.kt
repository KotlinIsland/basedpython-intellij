package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.run.test.report.ByRecordedConsole.Companion.find
import dev.basedpython.pycharm.run.test.report.ByTestCardModel.Captured
import dev.basedpython.pycharm.run.test.report.ByTestCardModel.Kind
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import dev.basedpython.pycharm.testFramework.withLocksForbidden
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The failure card of each test of a run `by`'s reporter spoke for, and the summary of the run, as a real
 * `by` reported it ([dev.basedpython.pycharm.run.model.ByReplies.pytestReport]) through the test
 * configuration's own console: what each shows, and that the results show it right of the tree in the
 * console's place, the console a click away.
 */
@TestFixtures
class ByTestCardTest {

    private val fixture by codeInsightFixture()

    private val run by lazy { ByRecordedConsole(fixture) }

    @AfterEach
    fun forget() = run.forget()

    private suspend fun card(tree: SMTestProxy, name: String): ByTestCardModel {
        val test = tree.find(name)
        return readAction {
            checkNotNull(ByTestCardModel.of(test, checkNotNull(run.reports.of(test))) { (run.console.properties as ByReportedRun).file(it) })
        }
    }

    /**
     * Selects [proxy] in the results tree, as a click does, until [shown]: again while the results select
     * another of themselves, as they do as the run ends.
     */
    private fun select(proxy: SMTestProxy, shown: () -> Boolean) {
        val viewer = run.console.resultsViewer
        var polls = 0
        viewer.selectAndNotify(proxy)
        PlatformTestUtil.waitWithEventsDispatching("the selection should be shown", {
            // a card is drawn a while after it is selected, so another selection is not made at once
            if (!shown() && ++polls % RESELECT_EVERY == 0) viewer.selectAndNotify(proxy)
            shown()
        }, 10)
    }

    @Test
    fun `a failed comparison has its parameters, the line it failed on and both sides`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val square = card(tree, "test_square[3-10]")
        assertEquals(Kind.FAILED, square.kind)
        assertEquals(listOf("n=3", "sq=10"), square.chips)
        assertEquals(ByTestReport.Comparison("==", "9", "10"), square.raised?.comparison)
        val failing = checkNotNull(square.failing)
        assertEquals(41, failing.line)
        assertEquals(run.testFile, failing.file)
        assertEquals("    assert n * n == sq", failing.source)
        assertTrue(failing.test && failing.deepest)
        assertEquals(emptyList<Captured>(), square.captured)
        // a passing case's piece is its id, as there is no value of it
        assertEquals(listOf("2-4"), card(tree, "test_square[2-4]").chips)
        assertEquals(listOf("sqlite"), card(tree, "test_db[sqlite]").chips)
        assertEquals(listOf("db='postgres'"), card(tree, "test_db[postgres]").chips)
    }

    @Test
    fun `frames are links, a library's apart, and a chained exception is a section of its own`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val helper = card(tree, "test_helper")
        assertEquals(listOf(45, 12), helper.frames.map { it.line })
        assertEquals(listOf("    helper(1)", "    raise ValueError(f\"bad {x}\")"), helper.frames.map { it.source })
        // where it was raised, in the project's own code
        assertEquals(12, helper.failing?.line)
        assertEquals(mapOf("x" to "1"), helper.frames[1].args)
        val library = card(tree, "test_library")
        assertEquals(listOf(false, true, true, true), library.frames.map { it.library })
        assertEquals(63, library.failing?.line)
        val cause = card(tree, "test_cause")
        assertEquals(listOf(ByTestReport.Relation.CAUSE to "ValueError"), cause.causes.map { it.relation to it.type })
        assertEquals(listOf(50, 12), cause.causes.single().frames.map { it.line })
        assertTrue(cause.text().contains("Caused by ValueError: bad 2\n  tests/test_report.py:50 in test_cause\n"), cause.text())
        assertEquals("While handling ValueError: bad 3", ByTestCardModel.relation(card(tree, "test_context").causes.single().relation, "ValueError: bad 3"))
    }

    @Test
    fun `a pass shows what was captured, each section with its count, and stderr without by's sections`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val output = card(tree, "test_output")
        assertEquals(Kind.PASSED, output.kind)
        assertNull(output.raised)
        assertEquals(listOf("Output (1 line)", "Standard error (1 line)", "Log (2 records)", "Warnings (1)"), output.captured.map { it.title })
        assertEquals("to stderr\n", (output.captured[1] as Captured.Text).text)
        assertEquals(listOf("WARNING", "ERROR"), (output.captured[2] as Captured.Log).records.map { it.level })
        // a test that captured nothing has no section
        assertEquals(emptyList<Captured>(), card(tree, "test_square[2-4]").captured)
    }

    @Test
    fun `each other outcome says what it is`() = onEdt {
        run.addProbe()
        val tree = run.run()
        assertEquals(Kind.XPASSED to "Expected to fail (flaky), passed", card(tree, "test_xpass").let { it.kind to it.said })
        assertEquals(Kind.XPASSED_STRICT to "XPASS(strict) fixed", card(tree, "test_strict").let { it.kind to it.said })
        assertEquals(Kind.XFAILED to "expected failure: known bug", card(tree, "test_xfail").let { it.kind to it.said })
        assertEquals(Kind.SKIPPED to "Skipped: not here", card(tree, "test_skip").let { it.kind to it.said })
        assertEquals(Kind.ERROR_SETUP, card(tree, "test_setup_error").kind)
        val teardown = card(tree, "test_teardown_error")
        assertEquals(Kind.ERROR_TEARDOWN, teardown.kind)
        assertEquals("ran\n", (teardown.captured.single() as Captured.Text).text)
    }

    @Test
    fun `a subtest has its own card, and its test names the ones that failed`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val subtest = card(tree, "[item] (i=1)")
        assertEquals(Kind.FAILED, subtest.kind)
        assertEquals(107, subtest.failing?.line)
        // a subtest's log is the text by sent of it
        assertEquals(listOf("Output (1 line)", "Log (1 line)"), subtest.captured.map { it.title })
        assertEquals("WARNING  app:test_report.py:106 sub 1\n", (subtest.captured[1] as Captured.Text).text)
        val test = card(tree, "test_sub")
        assertEquals(listOf("[item] (i=1)"), test.failedSubtests.map { it.name })
        assertEquals(3, (test.captured.single() as Captured.Log).records.size)
    }

    @Test
    fun `the run's summary counts each outcome, groups its failures and warnings, and folds pytest's header`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val summary = ByTestSummaryModel.of(tree, run.reports)
        assertEquals(
            mapOf(Kind.PASSED to 5, Kind.FAILED to 11, Kind.ERROR_SETUP to 1, Kind.ERROR_TEARDOWN to 1, Kind.SKIPPED to 1, Kind.XFAILED to 1, Kind.XPASSED to 1, Kind.XPASSED_STRICT to 1)
                .filterValues { it > 0 },
            summary.counts,
        )
        assertEquals(mapOf(Kind.PASSED to 2, Kind.FAILED to 1), summary.subtests)
        assertEquals(listOf("test_dict"), summary.failures.first { it.title.startsWith("AssertionError: assert {") }.tests.map { it.name })
        assertEquals(listOf("test_output"), summary.warnings.single().tests.map { it.name })
        assertTrue(summary.header.any { it.startsWith("platform ") && "pytest-9.2.0" in it }, summary.header.toString())
        assertTrue(summary.slowest.isNotEmpty() && summary.slowest.size <= ByTestSummaryModel.SLOWEST)
        // a suite has no header of the run's
        assertEquals(emptyList<String>(), ByTestSummaryModel.of(tree.children.single(), run.reports).header)
    }

    @Test
    fun `the results show the card in the console's place, and the console a click away`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val panel = checkNotNull((run.console as ByTestConsoleView).reportPanel)
        select(tree.find("test_square[3-10]")) { panel.shownText?.startsWith("Failed: test_square[3-10]") == true }
        assertTrue(panel.shownText!!.startsWith("Failed: test_square[3-10] (n=3, sq=10)"), panel.shownText)
        panel.showOutput(true)
        assertFalse(panel.showsCard)
        panel.showOutput(false)
        PlatformTestUtil.waitWithEventsDispatching("the card should be drawn again", { panel.showsCard }, 10)
        select(tree) { panel.shownText?.startsWith("Test Results") == true }
        assertTrue(panel.shownText!!.contains("11 failed"), panel.shownText)
    }

    @Test
    fun `a run no report speaks for keeps the console`() = onEdt {
        run.addProbe()
        val tree = run.run(edit = { if ("byTestReport" in it) "" else it })
        val panel = checkNotNull((run.console as ByTestConsoleView).reportPanel)
        run.console.resultsViewer.selectAndNotify(tree.find("test_square[3-10]"))
        PlatformTestUtil.waitWithEventsDispatching("the test should be selected", { run.console.resultsViewer.treeView?.selectionPath != null }, 10)
        assertFalse(panel.showsCard)
    }

    /** The code frame's line numbers are the file's, and are asked for while its editor paints. */
    @Test
    fun `the code frame's line numbers take no lock`() = onEdt {
        val editor = EditorFactory.getInstance().createViewer(EditorFactory.getInstance().createDocument("a\nb\n"))
        val disposable = Disposer.newDisposable()
        Disposer.register(disposable) { EditorFactory.getInstance().releaseEditor(editor) }
        try {
            val line = withContext(Dispatchers.Default) { withLocksForbidden { ByTestCardView.Shifted(39).convert(editor, 1) } }
            assertEquals(40, line)
        } finally {
            Disposer.dispose(disposable)
        }
    }

    private companion object {
        /** How many polls a selection is given to be drawn before it is made again. */
        const val RESELECT_EVERY = 50
    }
}
