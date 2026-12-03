package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.util.ui.UIUtil
import dev.basedpython.pycharm.run.test.report.ByRecordedConsole.Companion.find
import dev.basedpython.pycharm.run.test.report.ByTestCardModel.Captured
import dev.basedpython.pycharm.run.test.report.ByTestCardModel.Kind
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import dev.basedpython.pycharm.testFramework.withLocksForbidden
import dev.basedpython.pycharm.util.BasedPythonBundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import javax.swing.JEditorPane
import javax.swing.text.JTextComponent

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

    /**
     * The text of each text component of the card drawn now, its explanations, notes and diff, but not of
     * the console it hides: a comment's as its document reads, without the lines around it.
     */
    private fun ByTestReportPanel.drawnTexts(): List<String> =
        UIUtil.uiTraverser(this).traverse().filter(JTextComponent::class.java)
            .filter { text -> generateSequence<Component>(text) { it.parent }.takeWhile { it !== this }.all { it.isVisible } }
            .map { text -> text.document.getText(0, text.document.length).let { if (text is JEditorPane) it.trim() else it } }
            .toList()

    @Test
    fun `a failed comparison has its parameters, the line it failed on and both sides`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val square = card(tree, "test_square[3-10]")
        assertEquals(Kind.FAILED, square.kind)
        assertEquals(listOf("n=3", "sq=10"), square.chips)
        assertEquals(ByTestReport.Comparison("==", "9", "10", ByTestReport.SourceRange("tests/test_report.py", 41, 41, 20, 22, literal = false), "9"), square.raised?.comparison)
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
            mapOf(Kind.PASSED to 6, Kind.FAILED to 21, Kind.ERROR_SETUP to 2, Kind.ERROR_TEARDOWN to 1, Kind.SKIPPED to 1, Kind.XFAILED to 1, Kind.XPASSED to 1, Kind.XPASSED_STRICT to 1)
                .filterValues { it > 0 },
            summary.counts,
        )
        assertEquals(mapOf(Kind.PASSED to 3, Kind.FAILED to 1), summary.subtests)
        assertEquals(listOf("test_dict"), summary.failures.first { it.title.startsWith("AssertionError: assert {") }.tests.map { it.name })
        // a group by its own line, whatever its members; a failure whose teardown failed too by its own
        assertEquals(listOf("test_group_many"), summary.failures.single { it.title == "ExceptionGroup: outer (18 sub-exceptions)" }.tests.map { it.name })
        assertEquals(listOf("test_call_and_teardown"), summary.failures.single { it.title == "ValueError: bad 40" }.tests.map { it.name })
        assertEquals(listOf("test_setup_error", "test_setup_and_teardown"), summary.failures.single { it.title == "RuntimeError: db down" }.tests.map { it.name })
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
        assertTrue(panel.shownText!!.contains("21 failed"), panel.shownText)
        // a group's members and a teardown's failure are drawn
        select(tree.find("test_group_many")) { panel.shownText?.startsWith("Failed: test_group_many") == true }
        assertTrue(panel.shownText!!.contains("Sub-exceptions (18)"), panel.shownText)
        select(tree.find("test_call_and_group_teardown")) { panel.shownText?.startsWith("Failed: test_call_and_group_teardown") == true }
        assertTrue(panel.shownText!!.contains("Teardown also failed"), panel.shownText)
    }

    @Test
    fun `a group shows its frames and its members, each with its own, past a few folded`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val group = card(tree, "test_group")
        // the line it was raised on, as any exception's
        assertEquals(120, group.failing?.line)
        assertEquals("    raise ExceptionGroup(\"many\", [ValueError(\"one\"), TypeError(\"two\")])", group.failing?.source)
        assertEquals(listOf("ValueError: one", "TypeError: two"), checkNotNull(group.group).members.map { ByTestCardModel.title(it.type, it.message) })
        // a member never raised has nothing to unfold
        assertFalse(group.group.members[0].expandable)
        val many = card(tree, "test_group_many")
        val members = checkNotNull(many.group)
        assertEquals(18, members.count)
        assertEquals(168, many.failing?.line)
        val inner = members.members[0]
        assertEquals(listOf("inner_group"), inner.frames.map { it.function })
        assertEquals(listOf("KeyError", "TypeError"), checkNotNull(inner.group).members.map { it.type })
        val bad0 = members.members[1]
        assertEquals(listOf("            helper(i)", "    raise ValueError(f\"bad {x}\")"), bad0.frames.map { it.source })
        assertTrue(bad0.frames.last().raised && bad0.frames.last().deepest)
        val text = many.text()
        assertTrue(
            text.contains(
                "\nSub-exceptions (18)\n" +
                    "    1. ExceptionGroup: inner (2 sub-exceptions)\n" +
                    "      tests/test_report.py:140 in inner_group\n" +
                    "        raise ExceptionGroup(\"inner\", [KeyError(\"k\"), TypeError(\"t\")])\n" +
                    "      Sub-exceptions (2)\n" +
                    "          1. KeyError: 'k'\n" +
                    "          2. TypeError: t\n" +
                    "    2. ValueError: bad 0\n" +
                    "      tests/test_report.py:132 in gather\n",
            ),
            text,
        )
        assertTrue(text.contains("    15. ValueError: bad 13\n      tests/test_report.py:132 in gather\n        helper(i)\n      tests/test_report.py:12 in helper\n        raise ValueError(f\"bad {x}\")\n    and 3 more exceptions\n"), text)
    }

    @Test
    fun `a group's causes and its members' are shown with them, and so is a group that is a cause`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val group = card(tree, "test_group_cause")
        assertEquals(listOf("ValueError" to listOf(173, 12)), group.causes.map { it.type to it.frames.map { frame -> frame.line } })
        val wrapped = checkNotNull(group.group).members[0]
        assertEquals(listOf(ByTestReport.Relation.CAUSE to listOf(147, 12)), wrapped.causes.map { it.relation to it.frames.map { frame -> frame.line } })
        assertTrue(group.text().contains("    1. RuntimeError: member wrapped\n      tests/test_report.py:150 in wrapped\n        raise RuntimeError(\"member wrapped\") from error\n      Caused by ValueError: bad 31\n        tests/test_report.py:147 in wrapped\n"), group.text())
        val from = card(tree, "test_from_group")
        assertEquals(182, from.failing?.line)
        val cause = from.causes.single()
        assertEquals(listOf("ValueError: v", "KeyError: 'k'"), checkNotNull(cause.group).members.map { ByTestCardModel.title(it.type, it.message) })
        assertTrue(from.text().contains("Caused by ExceptionGroup: first (2 sub-exceptions)\n  tests/test_report.py:180 in test_from_group\n"), from.text())
        // too deep for python to write its members: as any exception
        val deep = card(tree, "test_group_deep")
        assertNull(deep.group)
        assertEquals(186, deep.failing?.line)
    }

    @Test
    fun `a teardown that failed after the call or setup is shown after it`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val call = card(tree, "test_call_and_teardown")
        assertEquals(Kind.FAILED, call.kind)
        assertEquals("ValueError", call.raised?.type)
        val teardown = checkNotNull(call.teardown)
        assertEquals("OSError: cleanup failed", ByTestCardModel.title(teardown.raised.type, teardown.raised.message))
        assertEquals(listOf("cleanup" to "    raise OSError(\"cleanup failed\")"), teardown.frames.map { it.function to it.source })
        assertTrue(call.text().contains("\nTeardown also failed\nOSError: cleanup failed\n  tests/test_report.py:23 in cleanup\n"), call.text())
        val setup = card(tree, "test_setup_and_teardown")
        assertEquals(Kind.ERROR_SETUP, setup.kind)
        assertEquals("OSError", setup.teardown?.raised?.type)
        val group = checkNotNull(card(tree, "test_call_and_group_teardown").teardown)
        assertEquals(listOf("OSError: disk", "OSError: net"), checkNotNull(group.group).members.map { ByTestCardModel.title(it.type, it.message) })
        assertTrue(
            card(tree, "test_call_and_group_teardown").text().contains("\nTeardown also failed\nExceptionGroup: cleanup failed (2 sub-exceptions)\n  tests/test_report.py:164 in group_cleanup\n"),
        )
        // a teardown that decided the test is its failure
        assertNull(card(tree, "test_teardown_error").teardown)
    }

    /**
     * An explanation pytest cut, which `by` sends without pytest's footer, shows what pytest kept, its
     * `...` too, and under it one line saying pytest cut it: of a failed `==`, that the full diff is below
     * and in Open Diff, which Copy as Text follows with both sides whole; of another comparison, only that.
     * The first line, which repeats the exception's line, `AssertionError: ` and all, is not shown again.
     */
    @Test
    fun `a cut explanation says pytest cut it, and where the full diff is`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val diffNote = BasedPythonBundle.message("card.truncated.diff")
        val note = BasedPythonBundle.message("card.truncated")
        val eq = card(tree, "test_cut_eq")
        val title = "AssertionError: assert 'line 0\\nline...e 10\\nline 11' == 'line 0\\nline...e 10\\nline 11'"
        assertEquals(title, checkNotNull(eq.raised).let { ByTestCardModel.title(it.type, it.message) })
        assertEquals((0..4).map { "    line $it" } + "  - LINE 5...", eq.explanation)
        assertEquals(diffNote, eq.truncation)
        val text = eq.text()
        assertEquals(1, text.split(title).size - 1, text)
        assertFalse(text.contains("Full output truncated") || text.contains("-vv"), text)
        val left = (0..11).joinToString("") { "        line $it\n" }
        assertTrue(
            text.contains("      - LINE 5...\n    $diffNote\n    Expected, the right of ==\n${left.replace("line 5", "LINE 5")}    Actual, the left of ==\n$left"),
            text,
        )
        // a dict's, its differing items kept
        val dict = card(tree, "test_dict")
        assertEquals(diffNote, dict.truncation)
        assertEquals("  Full diff: (-: missing in left side, +: extra in left side)...", dict.explanation.last())
        assertTrue(dict.text().contains("    Expected, the right of ==\n        {\n            'a': 1,\n"), dict.text())
        val notIn = card(tree, "test_cut_not_in")
        assertNull(notIn.raised?.comparison)
        assertEquals(note, notIn.truncation)
        assertEquals(listOf("  'line 5' is contained here:", "    line 0", "    line 1", "    line 2", "    line 3", "    line 4..."), notIn.explanation)
        val notInText = notIn.text()
        assertTrue(notInText.contains("\n        line 4...\n    $note\n\n  tests/test_report.py:223 in test_cut_not_in\n"), notInText)
        assertFalse(notInText.contains("Full output truncated") || notInText.contains("-vv") || notInText.contains("Expected, the right of =="), notInText)
        // nothing was cut
        assertNull(card(tree, "test_text").truncation)
        assertNull(card(tree, "test_square[3-10]").truncation)
    }

    /** An assertion that explained two comparisons keeps pytest's own lines saying each was cut, as `by` sent them, and no note of the card's. */
    @Test
    fun `an explanation of two comparisons keeps pytest's own footers`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val or = card(tree, "test_cut_or")
        assertNull(or.truncation)
        assertEquals(listOf("  ...Full output truncated, use '-vv' to show or 'line 0\\nline...e 10\\nline 11' == 'line 0\\nline...e 10\\nline 11'", "  ...Full output truncated, use '-vv' to show)"), or.explanation.filter { "Full output truncated" in it })
        val text = or.text()
        assertFalse(text.contains(BasedPythonBundle.message("card.truncated")), text)
        assertTrue(text.contains("\n      ...Full output truncated, use '-vv' to show)\n"), text)
    }

    @Test
    fun `a teardown's cut explanation says pytest cut it`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val test = card(tree, "test_call_and_cut_teardown")
        assertNull(test.truncation)
        val teardown = checkNotNull(test.teardown)
        val note = BasedPythonBundle.message("card.truncated")
        assertEquals(note, teardown.truncation)
        assertEquals("  - LINE 5...", teardown.explanation.last())
        val text = test.text()
        assertTrue(
            text.contains("\nTeardown also failed\nAssertionError: assert 'line 0\\nline...e 10\\nline 11' == 'line 0\\nline...e 10\\nline 11'\n        line 0\n"),
            text,
        )
        assertTrue(text.contains("\n      - LINE 5...\n    $note\n  tests/test_report.py:215 in cut_cleanup\n"), text)
        assertFalse(text.contains("Full output truncated"), text)
    }

    /** The card as drawn: the note under what pytest kept, no footer, no line repeated; and the footers of two comparisons as by sent them. */
    @Test
    fun `the card draws the note under the cut explanation`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val panel = checkNotNull((run.console as ByTestConsoleView).reportPanel)
        select(tree.find("test_cut_eq")) { panel.shownText?.startsWith("Failed: test_cut_eq") == true }
        val eq = panel.drawnTexts()
        assertTrue(eq.contains(BasedPythonBundle.message("card.truncated.diff")), eq.toString())
        assertTrue(eq.contains((0..4).joinToString("\n") { "    line $it" } + "\n  - LINE 5..."), eq.toString())
        assertTrue(eq.none { "Full output truncated" in it || "AssertionError" in it }, eq.toString())
        select(tree.find("test_cut_not_in")) { panel.shownText?.startsWith("Failed: test_cut_not_in") == true }
        val notIn = panel.drawnTexts()
        assertTrue(notIn.contains(BasedPythonBundle.message("card.truncated")), notIn.toString())
        assertTrue(notIn.none { "Full output truncated" in it || "AssertionError" in it }, notIn.toString())
        select(tree.find("test_call_and_cut_teardown")) { panel.shownText?.startsWith("Failed: test_call_and_cut_teardown") == true }
        assertTrue(panel.drawnTexts().contains(BasedPythonBundle.message("card.truncated")), panel.drawnTexts().toString())
        select(tree.find("test_cut_or")) { panel.shownText?.startsWith("Failed: test_cut_or") == true }
        val or = panel.drawnTexts()
        assertTrue(or.any { it.endsWith("  ...Full output truncated, use '-vv' to show)") }, or.toString())
        assertTrue(or.none { it.startsWith("pytest cut") }, or.toString())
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
