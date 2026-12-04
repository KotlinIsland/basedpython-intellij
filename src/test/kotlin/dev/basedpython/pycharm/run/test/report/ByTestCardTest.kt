package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.run.test.report.ByRecordedConsole.Companion.drawnLabel
import dev.basedpython.pycharm.run.test.report.ByRecordedConsole.Companion.drawnLabels
import dev.basedpython.pycharm.run.test.report.ByRecordedConsole.Companion.drawnLinks
import dev.basedpython.pycharm.run.test.report.ByRecordedConsole.Companion.drawnTexts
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

    private fun select(proxy: SMTestProxy, shown: () -> Boolean) = run.select(proxy, shown)

    @Test
    fun `a failed comparison has its parameters, the line it failed on and both sides`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val square = card(tree, "test_square[3-10]")
        assertEquals(Kind.FAILED, square.kind)
        assertEquals(listOf("n=3", "sq=10"), square.chips)
        assertEquals(ByTestReport.Comparison("==", "9", "10", ByTestReport.SourceRange("tests/test_report.py", 41, 41, 20, 22, literal = false, repeated = false, inTest = true), "9"), square.raised?.comparison)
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

    /**
     * A skip, an xfail and an xpass say the reason `by` sent, where they said testIgnored's text, `Skipped:
     * not here` and `expected failure: known bug`, and a strict xpass pytest's failure, `XPASS(strict) fixed`.
     */
    @Test
    fun `each other outcome says what it is`() = onEdt {
        run.addProbe()
        val tree = run.run()
        assertEquals(Kind.XPASSED to "Expected to fail (flaky), passed", card(tree, "test_xpass").let { it.kind to it.said })
        assertEquals(Kind.XPASSED_STRICT to "Expected to fail (fixed), passed", card(tree, "test_strict").let { it.kind to it.said })
        assertEquals(Kind.XFAILED to "known bug", card(tree, "test_xfail").let { it.kind to it.said })
        assertEquals(Kind.SKIPPED to "not here", card(tree, "test_skip").let { it.kind to it.said })
        assertEquals(Kind.ERROR_SETUP, card(tree, "test_setup_error").kind)
        val teardown = card(tree, "test_teardown_error")
        assertEquals(Kind.ERROR_TEARDOWN, teardown.kind)
        assertEquals("ran\n", (teardown.captured.single() as Captured.Text).text)
    }

    /**
     * A skipped card says why, and links where pytest says the skip came from, as a frame: the line that
     * called `pytest.skip()`, and the test's first line, its first decorator, for a mark's skip and a
     * fixture's, as pytest puts it. An xfail says why too, and xfail(run=False) that it was not run, in
     * the exception `by` sent, as it sent it.
     */
    @Test
    fun `a skip says why and links where it came from, an xfail says why`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val skips = listOf(
            "test_skip", "test_skip_call", "test_skipif", "test_skip_fixture", "test_skip_teardown", "test_skip_helper", "test_importorskip", "test_in_class",
        ).associateWith { card(tree, it) }
        assertEquals(
            mapOf(
                "test_skip" to Triple("not here", 97, "@pytest.mark.skip(reason=\"not here\")"),
                "test_skip_call" to Triple("not today", 235, "    pytest.skip(\"not today\")"),
                "test_skipif" to Triple("python 3 has it", 238, "@pytest.mark.skipif(sys.version_info > (3,), reason=\"python 3 has it\")"),
                "test_skip_fixture" to Triple("no database here", 248, "def test_skip_fixture(no_db):"),
                "test_skip_teardown" to Triple("cleaned up elsewhere", 276, "    pytest.skip(\"cleaned up elsewhere\")"),
                "test_skip_helper" to Triple("not ready yet", 284, "    pytest.skip(\"not ready yet\")"),
                "test_importorskip" to Triple(
                    "could not import 'a_module_that_does_not_exist': No module named 'a_module_that_does_not_exist'",
                    292,
                    "    pytest.importorskip(\"a_module_that_does_not_exist\")",
                ),
                "test_in_class" to Triple("class not set up", 300, "    def test_in_class(self):"),
            ),
            skips.mapValues { (_, card) -> Triple(card.said, card.skippedAt?.line, card.skippedAt?.source) },
        )
        // each place named by the function by says it is of, a frame's link: the test's where pytest put the skip at its def
        assertEquals(
            mapOf(
                "test_skip" to "test_skip", "test_skip_call" to "test_skip_call", "test_skipif" to "test_skipif", "test_skip_fixture" to "test_skip_fixture",
                "test_skip_teardown" to "skip_after", "test_skip_helper" to "skip_unless_ready", "test_importorskip" to "test_importorskip",
                "test_in_class" to "test_in_class",
            ),
            skips.mapValues { (_, card) -> card.skippedAt?.function },
        )
        // where it was raised from, where pytest put the skip elsewhere: a fixture's setup and setup_class, which it puts at the test's def;
        // once, as where it came from, of a skip in the test, a helper, importorskip and a fixture's teardown, the test's frame marked so;
        // none of a mark's, which pytest raised itself
        assertEquals(
            mapOf("test_skip_fixture" to Triple("no_db", 245, "    pytest.skip(\"no database here\")"), "test_in_class" to Triple("setup_class", 298, "        pytest.skip(\"class not set up\")")),
            skips.filterValues { it.skipRaisedAt != null }.mapValues { (_, card) -> card.skipRaisedAt!!.let { Triple(it.function, it.line, it.source) } },
        )
        assertEquals(
            listOf("test_skip_call", "test_importorskip"),
            skips.filterValues { it.skippedAt?.test == true }.keys.toList(),
        )
        for ((name, card) in skips) {
            assertEquals(Kind.SKIPPED, card.kind, name)
            assertEquals(run.testFile, card.skippedAt?.file, name)
            card.skipRaisedAt?.let { assertEquals(run.testFile to false, it.file to it.test, name) }
            assertNull(card.raised, name)
        }
        assertEquals(
            "Skipped: test_skip_call · 0 ms\nnot today\n\nSkipped at\n  tests/test_report.py:235 in test_skip_call\n    pytest.skip(\"not today\")\n",
            skips.getValue("test_skip_call").text(),
        )
        assertEquals(
            "Skipped: test_skip_fixture · 0 ms\nno database here\n\nSkipped at\n  tests/test_report.py:248 in test_skip_fixture\n    def test_skip_fixture(no_db):\n" +
                "\nRaised at\n  tests/test_report.py:245 in no_db\n    pytest.skip(\"no database here\")\n",
            skips.getValue("test_skip_fixture").text(),
        )
        val notRun = card(tree, "test_xfail_not_run")
        assertEquals(Kind.XFAILED to "hangs", notRun.kind to notRun.said)
        assertEquals("_pytest.outcomes.XFailed: [NOTRUN] hangs", notRun.raised?.let { ByTestCardModel.title(it.type, it.message) })
        assertNull(notRun.skippedAt)
        val call = card(tree, "test_xfail_call")
        assertEquals("not ready" to 258, call.said to call.failing?.line)
        // drawn: the reason, and the place a link to its line
        val panel = checkNotNull((run.console as ByTestConsoleView).reportPanel)
        select(tree.find("test_skip_call")) { panel.shownText?.startsWith("Skipped: test_skip_call") == true }
        assertTrue(panel.drawnTexts().contains("not today"), panel.drawnTexts().toString())
        assertEquals(listOf("test_skip_call"), panel.drawnLinks())
        assertTrue(panel.drawnLabels().containsAll(listOf("tests/test_report.py:235", "test")), panel.drawnLabels().toString())
        assertFalse(panel.drawnLabels().contains("Raised at"), panel.drawnLabels().toString())
        // a fixture's skip: where pytest put it, the test's def, and the line of the fixture that raised it, each a link
        select(tree.find("test_skip_fixture")) { panel.shownText?.startsWith("Skipped: test_skip_fixture") == true }
        assertEquals(listOf("test_skip_fixture", "no_db"), panel.drawnLinks())
        assertTrue(
            panel.drawnLabels().containsAll(listOf("Skipped at", "tests/test_report.py:248", "def test_skip_fixture(no_db):", "Raised at", "tests/test_report.py:245", "pytest.skip(\"no database here\")")),
            panel.drawnLabels().toString(),
        )
    }

    /** A subtest's card has a chip of its message and one of each keyword it was given, as `by` read them off its heading; its name is the heading. */
    @Test
    fun `a subtest's chips are its message and its keywords`() = onEdt {
        run.addProbe()
        val tree = run.run()
        assertEquals(listOf("item", "i=1"), card(tree, "[item] (i=1)").chips)
        assertEquals(listOf("one"), card(tree, "[one]").chips)
        assertEquals(listOf("alone"), card(tree, "[alone]").chips)
        assertEquals(listOf("i=1", "word='a'"), card(tree, "(i=1, word='a')").chips)
        assertEquals(listOf("both", "n=3"), card(tree, "[both] (n=3)").chips)
        // keywords that read more than one way are none, and the name is the heading pytest wrote
        assertEquals(emptyList<String>(), card(tree, "(a='x, b=1', b=2)").chips)
        // the results tree names each by its heading, under its test
        assertEquals(
            listOf("[alone]", "(i=1, word='a')", "[both] (n=3)", "(a='x, b=1', b=2)"),
            tree.find("test_sub_kinds").children.map { it.name },
        )
        val panel = checkNotNull((run.console as ByTestConsoleView).reportPanel)
        select(tree.find("(i=1, word='a')")) { panel.shownText?.startsWith("Failed: (i=1, word='a')") == true }
        assertTrue(panel.shownText!!.startsWith("Failed: (i=1, word='a') (i=1, word='a')"), panel.shownText)
        assertTrue(panel.drawnLabels().containsAll(listOf("i=1", "word='a'")), panel.drawnLabels().toString())
    }

    /**
     * Under pytest-xdist pytest 9.1 and later write a worker's text of a value as a str, `'1'` of `i=1`, as
     * `by` documents and sends it; the session names each plugin, folded past a few, and that workers ran the tests.
     */
    @Test
    fun `under xdist the session says so and folds its plugins`() = onEdt {
        run.addProbe()
        val tree = run.run(output = { run.recording.output("xdist", it) }, last = "test_sub_kinds")
        assertEquals(listOf("i='1'", "word=\"'a'\""), card(tree, "(i='1', word=\"'a'\")").chips)
        val panel = checkNotNull((run.console as ByTestConsoleView).reportPanel)
        select(tree) { panel.shownText?.startsWith("Test Results") == true }
        val text = panel.shownText!!
        assertTrue(text.contains("Plugins: pytest-xdist 3.8.0, pytest-timeout 2.4.0, pytest-mock 3.17.0, pytest-rerunfailures 16.7\nWorkers: 2\nArguments: -v -n 2 tests/test_report.py::test_skip_call tests/test_report.py::test_sub_kinds\n"), text)
        assertFalse(text.contains("by-pytest"), text)
        assertTrue(panel.drawnLabels().contains("Plugins (4): pytest-xdist, pytest-timeout, pytest-mock, pytest-rerunfailures"), panel.drawnLabels().toString())
        // as many workers as -n asked for, byWorkers's count
        assertTrue(panel.drawnLabels().containsAll(listOf("Workers", "2")), panel.drawnLabels().toString())
        assertFalse(panel.drawnLabels().contains("pytest-xdist runs the tests in workers"), panel.drawnLabels().toString())
    }

    /**
     * The Workers row says how many workers pytest-xdist started, as `byWorkers` counts them, and how many `-n`
     * asked for where that differs: `-n auto`, 16 here, cut to 2 by `--maxprocesses`. A run whose `byWorkers`
     * is taken out, as of a `by` that sent none, says that pytest-xdist runs the tests in workers alone, as
     * `bySession` says.
     */
    @Test
    fun `the session's workers are counted, with what -n asked for where it differs`() = onEdt {
        run.addProbe()
        val panel = { checkNotNull((run.console as ByTestConsoleView).reportPanel) }
        val tree = run.run(output = { run.recording.output("xdistAuto", it) }, last = "test_sub_kinds")
        assertEquals("2 of 16 asked for", ByTestSummaryModel.of(tree, run.reports).let { ByTestSummaryModel.workers(checkNotNull(it.session), it.workers) })
        select(tree) { panel().shownText?.startsWith("Test Results") == true }
        assertTrue(panel().shownText!!.contains("\nWorkers: 2 of 16 asked for\nArguments: -v -n auto --maxprocesses 2 -k \"test_skip_call or test_sub_kinds\"\n"), panel().shownText)
        assertTrue(panel().drawnLabels().containsAll(listOf("Workers", "2 of 16 asked for")), panel().drawnLabels().toString())
        // a suite has none of the run's
        assertNull(ByTestSummaryModel.of(tree.children.single(), run.reports).workers)
        val unknown = run.run(output = { run.recording.output("xdistAuto", it) }, last = "test_sub_kinds", edit = { if (it.startsWith("##teamcity[byWorkers ")) "" else it })
        assertNull(run.reports.workers)
        select(unknown) { panel().shownText?.startsWith("Test Results") == true }
        assertTrue(panel().shownText!!.contains("\nWorkers: pytest-xdist runs the tests in workers\n"), panel().shownText)
        assertTrue(panel().drawnLabels().contains("pytest-xdist runs the tests in workers"), panel().drawnLabels().toString())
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
    fun `the run's summary counts each outcome, groups its failures, skips and warnings, and shows the session`() = onEdt {
        run.addProbe()
        val tree = run.run()
        val summary = ByTestSummaryModel.of(tree, run.reports)
        assertEquals(
            mapOf(Kind.PASSED to 6, Kind.FAILED to 22, Kind.ERROR_SETUP to 2, Kind.ERROR_TEARDOWN to 1, Kind.SKIPPED to 8, Kind.XFAILED to 3, Kind.XPASSED to 1, Kind.XPASSED_STRICT to 1)
                .filterValues { it > 0 },
            summary.counts,
        )
        assertEquals(mapOf(Kind.PASSED to 6, Kind.FAILED to 2), summary.subtests)
        // each skip by the reason by sent
        assertEquals(
            listOf(
                "not here" to listOf("test_skip"), "not today" to listOf("test_skip_call"), "python 3 has it" to listOf("test_skipif"),
                "no database here" to listOf("test_skip_fixture"), "cleaned up elsewhere" to listOf("test_skip_teardown"),
                "not ready yet" to listOf("test_skip_helper"),
                "could not import 'a_module_that_does_not_exist': No module named 'a_module_that_does_not_exist'" to listOf("test_importorskip"),
                "class not set up" to listOf("test_in_class"),
            ),
            summary.skips.map { skip -> skip.reason to skip.tests.map { it.name } },
        )
        // no workers of a run without them
        assertNull(summary.workers)
        // the session as by told of it, in place of pytest's header
        assertEquals(run.reports.session, summary.session)
        assertEquals(emptyList<String>(), summary.header)
        assertEquals(listOf("test_dict"), summary.failures.first { it.title.startsWith("AssertionError: assert {") }.tests.map { it.name })
        // a group by its own line, whatever its members; a failure whose teardown failed too by its own
        assertEquals(listOf("test_group_many"), summary.failures.single { it.title == "ExceptionGroup: outer (18 sub-exceptions)" }.tests.map { it.name })
        assertEquals(listOf("test_call_and_teardown"), summary.failures.single { it.title == "ValueError: bad 40" }.tests.map { it.name })
        assertEquals(listOf("test_setup_error", "test_setup_and_teardown"), summary.failures.single { it.title == "RuntimeError: db down" }.tests.map { it.name })
        assertEquals(listOf("test_output"), summary.warnings.single().tests.map { it.name })
        assertTrue(summary.slowest.isNotEmpty() && summary.slowest.size <= ByTestSummaryModel.SLOWEST)
        // a suite has no session of the run's
        assertNull(ByTestSummaryModel.of(tree.children.single(), run.reports).session)
    }

    /**
     * The root's summary draws the session as data: the python, its executable a tooltip, pytest, the
     * rootdir and the configuration file as links to the directory and the file, and the arguments; no
     * plugin but `by`'s own, which it leaves out, and no workers.
     */
    @Test
    fun `the summary draws the session`() = onEdt {
        // the probe's pyproject.toml too, which the configfile names
        val run = ByRecordedConsole(fixture, sources = { true })
        run.addProbe()
        val tree = try {
            run.run()
        } finally {
            run.forget()
        }
        val root = run.testFile.path.removeSuffix("/${ByRecordedConsole.TEST_FILE}")
        val panel = checkNotNull((run.console as ByTestConsoleView).reportPanel)
        run.select(tree) { panel.shownText?.startsWith("Test Results") == true }
        val text = panel.shownText!!
        assertTrue(
            text.endsWith("\nSession\nPython: CPython 3.15.2 ($root/.venv/bin/python3)\npytest: 9.2.0\nRootdir: $root\nConfig file: $root/pyproject.toml\nArguments: -v\n"),
            text,
        )
        assertTrue(text.contains("\n1 skipped: not today\n  test_skip_call\n"), text)
        assertFalse(text.contains("test session starts") || text.contains("by-pytest") || text.contains("Workers"), text)
        assertTrue(panel.drawnLinks().containsAll(listOf(root, "$root/pyproject.toml")), panel.drawnLinks().toString())
        assertEquals("$root/.venv/bin/python3", panel.drawnLabel("CPython 3.15.2").toolTipText)
        val summary = readAction { ByTestSummaryModel.of(tree, run.reports, (run.console.properties as ByReportedRun)::file, (run.console.properties as ByReportedRun)::directory) }
        assertEquals(mapOf(root to true, "$root/pyproject.toml" to false), summary.files.filterKeys { !it.endsWith(".py") }.mapValues { it.value.isDirectory })
    }

    /** A run `by` told nothing of the session in keeps pytest's header, folded under its first line, as it was before `bySession`. */
    @Test
    fun `a run with no session keeps pytest's header`() = onEdt {
        run.addProbe()
        val tree = run.run(edit = { if (it.startsWith("##teamcity[bySession ")) "" else it })
        assertNull(run.reports.session)
        val summary = ByTestSummaryModel.of(tree, run.reports)
        assertNull(summary.session)
        assertTrue(summary.header.any { it.startsWith("platform ") && "pytest-9.2.0" in it }, summary.header.toString())
        assertEquals(emptyList<String>(), ByTestSummaryModel.of(tree.children.single(), run.reports).header)
        val panel = checkNotNull((run.console as ByTestConsoleView).reportPanel)
        select(tree) { panel.shownText?.startsWith("Test Results") == true }
        assertTrue(panel.drawnLabels().contains("Session: platform darwin -- Python 3.15.2, pytest-9.2.0, pluggy-1.7.0"), panel.drawnLabels().toString())
        assertFalse(panel.shownText!!.contains("\nPython: "), panel.shownText)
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
        assertTrue(panel.shownText!!.contains("22 failed"), panel.shownText)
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
}
