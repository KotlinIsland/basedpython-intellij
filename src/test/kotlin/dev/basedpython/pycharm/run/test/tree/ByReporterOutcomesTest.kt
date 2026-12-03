package dev.basedpython.pycharm.run.test.tree

import com.intellij.execution.TestStateStorage
import com.intellij.execution.configurations.WrappingRunConfiguration
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.filters.HyperlinkInfo
import com.intellij.execution.process.NopProcessHandler
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.testframework.Printable
import com.intellij.execution.testframework.Printer
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.states.TestStateInfo
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.util.execution.ParametersListUtil
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByReplies
import dev.basedpython.pycharm.run.model.ByTestItem
import dev.basedpython.pycharm.run.test.ByRerunFailedTestsAction
import dev.basedpython.pycharm.run.test.ByTestConfiguration
import dev.basedpython.pycharm.run.test.ByTestConfigurationType
import dev.basedpython.pycharm.run.test.failure.ByTestFailedLineInspection
import dev.basedpython.pycharm.run.test.history.ByTestHistory
import dev.basedpython.pycharm.run.test.history.ByTestOutcome
import dev.basedpython.pycharm.testFramework.asBasedPythonProject
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A run of tests of every outcome pytest has, and of subtests, as a real `by` reports it
 * ([ByReplies.pytestTeamcity]), through the test configuration's own console into the results tree, the
 * record the platform keeps of each test, a rerun of the failed ones and test history: everything the
 * run window does with a run but draw it.
 *
 * Each subtest — of pytest's `subtests` and of unittest's `subTest` — is a test in its test, which has a
 * result of its own: `by` fails it, `contains 1 failed subtest`, when one of them failed. A subtest has
 * no key of its own, and so no record, no history and no rerun of its own; its test has them, and is
 * marked failed on the line its subtest failed on.
 */
@TestFixtures
class ByReporterOutcomesTest {

    private val fixture by codeInsightFixture()

    private val project get() = fixture.project

    private val recording = ByReplies.pytestTeamcity()

    private lateinit var console: SMTRunnerConsoleView

    @AfterEach
    fun forgetResults() {
        // the light project, and so its storage and history, outlives the test
        val storage = TestStateStorage.getInstance(project)
        storage.keys.filter { "test_outcomes.py" in it || "test_subtests.py" in it }.forEach(storage::removeState)
        ByTestHistory.getInstance(project).clear()
    }

    /** The recorded run's files in the project, `by` describing the subtests' file as it does. */
    private fun addProbe(): Map<String, VirtualFile> {
        val files = recording.files.filterKeys { it.endsWith(".py") }.mapValues { (path, text) -> fixture.addFileToProject(path, text).virtualFile }
        val subtests = files.getValue(SUBTESTS)
        ByProgramModel.getInstance(project).rememberTestItems(subtests, subtestItems(recording.files.getValue(SUBTESTS)))
        return files
    }

    /** What `by/testItems` says of the subtests' file: each test and class, at its `def` or `class` line. */
    private fun subtestItems(text: String): List<ByTestItem> {
        val lines = text.lines()
        fun item(id: String, declaration: String, isClass: Boolean = false, children: List<ByTestItem> = emptyList()): ByTestItem {
            val line = lines.indexOfFirst { declaration in it }
            val name = id.substringAfterLast("::")
            val column = lines[line].indexOf(name)
            return ByTestItem(name, isClass, id.split("::"), Range(Position(line, 0), Position(line + 1, 0)), Range(Position(line, column), Position(line, column + name.length)), children, id = id)
        }
        return listOf(
            item("test_sub", "def test_sub("),
            item("test_sub_pass", "def test_sub_pass("),
            item("TestUnit", "class TestUnit", isClass = true, children = listOf(item("TestUnit::test_unit_sub", "def test_unit_sub("))),
        )
    }

    /** The recorded run, through the configuration's console, until the platform has kept every test's result. */
    private fun run(files: Map<String, VirtualFile>): SMTestProxy.SMRootTestProxy {
        val root = files.getValue(SUBTESTS).path.removeSuffix("/$SUBTESTS")
        val properties = configuration.testConsoleProperties(configuration, DefaultRunExecutor.getRunExecutorInstance(), null, projectPaths = true)
        val handler = NopProcessHandler()
        console = SMTestRunnerConnectionUtil.createAndAttachConsole("pytest (by)", handler, properties) as SMTRunnerConsoleView
        Disposer.register(fixture.testRootDisposable, console)
        handler.startNotify()
        for (line in recording.output(root).lineSequence()) handler.notifyTextAvailable(line + "\n", ProcessOutputTypes.STDOUT)
        handler.destroyProcess()
        val tree = console.resultsViewer.testsRootNode
        val storage = TestStateStorage.getInstance(project)
        val last = ByTestKeys.of(project, files.getValue(SUBTESTS), "TestUnit::test_unit_sub")
        PlatformTestUtil.waitWithEventsDispatching("the run's results should be kept", { !tree.isInProgress && storage.getState(last) != null }, 10)
        return tree
    }

    private val configuration by lazy {
        ByTestConfigurationType.getInstance().configurationFactories.single().createTemplateConfiguration(project) as ByTestConfiguration
    }

    private fun SMTestProxy.find(name: String): SMTestProxy = allTests.filterIsInstance<SMTestProxy>().single { it.name == name }

    private fun SMTestProxy.printed(): String {
        val out = StringBuilder()
        printOn(object : Printer {
            override fun print(text: String, contentType: ConsoleViewContentType) {
                out.append(text)
            }

            override fun onNewAvailable(printable: Printable) = printable.printOn(this)
            override fun printHyperlink(text: String, info: HyperlinkInfo?) {
                out.append(text)
            }

            override fun mark() = Unit
        })
        return out.toString()
    }

    @Test
    fun `a setup or teardown error is an error, and a failed call with a teardown error a failure`() = onEdt {
        val tree = run(addProbe())
        assertEquals(TestStateInfo.Magnitude.ERROR_INDEX, tree.find("test_setup_error").magnitudeInfo)
        assertEquals(TestStateInfo.Magnitude.ERROR_INDEX, tree.find("test_teardown_error").magnitudeInfo)
        assertEquals(TestStateInfo.Magnitude.FAILED_INDEX, tree.find("test_both").magnitudeInfo)
        assertEquals("assert 1 == 2", tree.find("test_both").errorMessage)
    }

    /** pytest's line of a failed call is the test's, and its deepest own frame, though its teardown then raised elsewhere. */
    @Test
    fun `a failed call with a teardown error is kept at the call's line`() = onEdt {
        val files = addProbe()
        run(files)
        val record = checkNotNull(TestStateStorage.getInstance(project).getState(ByTestKeys.of(project, files.getValue(OUTCOMES), "test_both")))
        assertEquals(28, record.failedLine)
        assertEquals("tests/test_outcomes.py:28", record.topStacktraceLine?.substringAfterLast("/src/"))
        assertEquals("assert 1 == 2", record.errorMessage)
    }

    @Test
    fun `an xfail is a skip that says it was expected to fail, an xpass a pass that says so, and a strict xpass a failure`() = onEdt {
        val files = addProbe()
        val tree = run(files)
        val xfail = tree.find("test_xfail")
        assertEquals(TestStateInfo.Magnitude.IGNORED_INDEX, xfail.magnitudeInfo)
        assertEquals("expected failure: known bug", xfail.printed().trim())
        val xpass = tree.find("test_xpass")
        assertTrue(xpass.isPassed)
        assertEquals("XPASS: passed, though xfail expected it to fail", xpass.printed().trim())
        // a pass is said to be nothing else
        assertEquals("", tree.find("test_sub_pass (i=0)").printed())
        val strict = tree.find("test_strict")
        assertEquals(TestStateInfo.Magnitude.FAILED_INDEX, strict.magnitudeInfo)
        assertEquals("XPASS(strict) fixed", strict.errorMessage)
        val history = ByTestHistory.getInstance(project)
        val file = files.getValue(OUTCOMES)
        fun outcome(test: String) = history.runsOf(listOf(ByTestKeys.of(project, file, test))).single().outcome
        assertEquals(ByTestOutcome.SKIPPED, outcome("test_xfail"))
        assertEquals(ByTestOutcome.PASSED, outcome("test_xpass"))
        assertEquals(ByTestOutcome.FAILED, outcome("test_strict"))
    }

    @Test
    fun `what a test logged and warned is its output`() = onEdt {
        val printed = run(addProbe()).find("test_logs").printed()
        assertTrue(printed.contains("----- Captured log call -----\nWARNING  probe:test_outcomes.py:52 a record"), printed)
        assertTrue(printed.contains("----- warnings -----\n") && printed.contains("UserWarning: a warning"), printed)
    }

    @Test
    fun `each subtest is a test in its test, which has a result of its own`() = onEdt {
        val tree = run(addProbe())
        val test = tree.find("test_sub")
        assertEquals(listOf("test_sub [item] (i=0)", "test_sub [item] (i=1)", "test_sub [item] (i=2)"), test.children.map { it.name })
        assertEquals(listOf(true, false, true), test.children.map { it.isPassed })
        assertEquals("contains 1 failed subtest", test.errorMessage)
        assertTrue(tree.find("test_sub_pass").isPassed)
        val unit = tree.find("test_unit_sub")
        assertEquals(listOf("TestUnit.test_unit_sub (i=0)", "TestUnit.test_unit_sub (i=1)"), unit.children.map { it.name })
        assertEquals("AssertionError: 1 != 0", unit.children[1].errorMessage)
        assertEquals(TestStateInfo.Magnitude.FAILED_INDEX, unit.magnitudeInfo)
    }

    @Test
    fun `a subtest has no key, and opens its test`() = onEdt {
        // a `.py` basedpython serves, parsed as its own, so a location is the element it names
        asBasedPythonProject(project) {
            val files = addProbe()
            val tree = run(files)
            val file = files.getValue(SUBTESTS)
            val test = tree.find("test_sub")
            assertEquals(ByTestKeys.of(project, file, "test_sub"), test.locationUrl)
            for (subtest in test.children) {
                assertEquals("by_subtest://" + ByTestKeys.of(project, file, "test_sub").substringAfter("://"), subtest.locationUrl)
                assertNull(ByTestKeys.parseUrl(subtest.locationUrl!!))
                assertNull(subtest.metainfo)
            }
            fun offset(proxy: SMTestProxy): Int {
                val url = proxy.locationUrl!!
                val location = ByTestLocator(projectPaths = true).getLocation(url.substringBefore("://"), url.substringAfter("://"), project, GlobalSearchScope.allScope(project)).single()
                return location.psiElement.textRange.startOffset
            }
            // where `by/testItems` says its test is declared
            val text = recording.files.getValue(SUBTESTS)
            assertEquals(text.indexOf("test_sub("), offset(test.children[1]))
            assertEquals(text.indexOf("test_unit_sub("), offset(tree.find("TestUnit.test_unit_sub (i=1)")))
        }
    }

    /**
     * The platform keeps a result for every node it has a location for. A subtest's was kept by its
     * place among its test's subtests, `test_sub[sub]2`, which the next run may give another, and the
     * editor took for a case of the test.
     */
    @Test
    fun `the platform keeps each test's own result, its test's for none of its subtests`() = onEdt {
        val files = addProbe()
        run(files)
        val storage = TestStateStorage.getInstance(project)
        val file = files.getValue(SUBTESTS)
        val kept = storage.keys.filter { it.startsWith(ByTestKeys.PROTOCOL + "://") && "test_subtests.py" in it }.sorted()
        assertEquals(
            listOf(null, "TestUnit", "TestUnit::test_unit_sub", "test_sub", "test_sub_pass").map { ByTestKeys.of(project, file, it) }.sorted(),
            kept,
        )
        val failed = checkNotNull(storage.getState(ByTestKeys.of(project, file, "test_sub")))
        assertEquals(TestStateInfo.Magnitude.FAILED_INDEX.value, failed.magnitude)
        // where its subtest failed, which is where the test did
        assertEquals(8, failed.failedLine)
        assertEquals("test_sub", failed.failedMethod)
        assertEquals("test_sub [item] (i=1): assert 1 != 1", failed.errorMessage)
        val unit = checkNotNull(storage.getState(ByTestKeys.of(project, file, "TestUnit::test_unit_sub")))
        assertEquals(21, unit.failedLine)
        assertEquals("TestUnit.test_unit_sub (i=1): AssertionError: 1 != 0", unit.errorMessage)
        assertEquals(TestStateInfo.Magnitude.PASSED_INDEX.value, storage.getState(ByTestKeys.of(project, file, "test_sub_pass"))?.magnitude)
    }

    /** One mark a failed test, on the line its first failed subtest failed on, as the subtest's failure. */
    @Test
    fun `a test is marked failed where its subtest failed`() = onEdt {
        asBasedPythonProject(project) {
            val files = addProbe()
            run(files)
            val file = files.getValue(SUBTESTS)
            fixture.enableInspections(ByTestFailedLineInspection())
            fixture.openFileInEditor(file)
            val document = fixture.editor.document
            val marks = fixture.doHighlighting().filter { it.inspectionToolId == "BasedPythonTestFailedLine" }
                .associate { document.getLineNumber(it.startOffset) + 1 to it.description }
            assertEquals(mapOf(8 to "test_sub [item] (i=1): assert 1 != 1", 21 to "TestUnit.test_unit_sub (i=1): AssertionError: 1 != 0"), marks)
        }
    }

    @Test
    fun `test history has each test, not its subtests, and its duration`() = onEdt {
        val files = addProbe()
        run(files)
        val history = ByTestHistory.getInstance(project)
        val file = files.getValue(SUBTESTS)
        val test = ByTestKeys.of(project, file, "test_sub")
        assertEquals(listOf(test, "$test" + "_pass").sorted(), history.keysUnder(test).sorted())
        val run = history.runsOf(listOf(test)).single()
        assertEquals(ByTestOutcome.FAILED, run.outcome)
        assertEquals(4L, run.durationMs)
    }

    @Test
    fun `rerunning failed tests runs a failed subtest's test, once`() = onEdt {
        run(addProbe())
        val rerun = ByRerunFailedTestsAction(console, console.properties)
        rerun.setModel(console.resultsViewer)
        val environment = ExecutionEnvironmentBuilder.create(project, DefaultRunExecutor.getRunExecutorInstance(), configuration).build()
        // protected, as the platform asks for it
        val getRunProfile = ByRerunFailedTestsAction::class.java.getDeclaredMethod("getRunProfile", ExecutionEnvironment::class.java).apply { isAccessible = true }
        val profile = checkNotNull(getRunProfile.invoke(rerun, environment)) as WrappingRunConfiguration<*>
        val paths = (profile.peer as ByTestConfiguration).options.paths
        assertEquals(
            listOf("test_setup_error", "test_teardown_error", "test_both", "test_strict").map { "tests/test_outcomes.py::$it" } +
                listOf("tests/test_subtests.py::test_sub", "tests/test_subtests.py::TestUnit::test_unit_sub"),
            ParametersListUtil.parse(paths),
        )
    }

    private companion object {
        const val OUTCOMES = "tests/test_outcomes.py"
        const val SUBTESTS = "tests/test_subtests.py"
    }
}
