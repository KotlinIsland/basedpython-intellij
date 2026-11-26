package dev.basedpython.pycharm.debug

import com.intellij.execution.TestStateStorage
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.impl.ConsoleViewImpl
import com.intellij.execution.process.NopProcessHandler
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.run.model.ByFabricatedTests
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.test.ByTestConfiguration
import dev.basedpython.pycharm.run.test.ByTestConfigurationType
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Where a bpd session's program output goes. A test run under bpd: the program's output reaches the IDE only as the adapter's `output` events, and
 * they are handed to the run's process ([ByAdapterOutput.deliver]), where the test console reads pytest's
 * service messages as it does a plain run's. Printed on the console instead, as they were, the results
 * tree stayed empty, the messages printed raw, and no result was kept, so the gutter, the run history
 * and the failed-line marks never heard of a debug run (measured 2026-11-26, staged `by` 0.0.3 + bpd
 * 0.0.1a5: one node, the root, and the record kept the earlier Run's timestamp).
 */
@TestFixtures
class ByDebuggeeOutputTest {

    private val fixture by codeInsightFixture()

    private val project get() = fixture.project

    @Test
    fun `a debug run's output events build the results tree and keep each test's result`() = onEdt {
        val file = fixture.addFileToProject("tests/test_d.by", ByFabricatedTests.SOURCE).virtualFile
        ByProgramModel.getInstance(project).rememberTestItems(file, ByFabricatedTests.ITEMS)
        val path = file.path
        val configuration = ByTestConfigurationType.getInstance().configurationFactories.single()
            .createTemplateConfiguration(project) as ByTestConfiguration
        val properties = configuration.testConsoleProperties(configuration, DefaultDebugExecutor.getDebugExecutorInstance(), null, projectPaths = false)
        // the process the run configuration started, `by run`, with the test console attached as
        // ByTestConfiguration attaches it
        val handler = NopProcessHandler()
        val console = SMTestRunnerConnectionUtil.createAndAttachConsole("pytest (by)", handler, properties) as SMTRunnerConsoleView
        Disposer.register(fixture.testRootDisposable, console)
        handler.startNotify()

        // what 0.0.3's reporter wrote in a staged run, cut where bpd's events may cut it: mid-line
        val output = """
            ============================= test session starts ==============================
            ##teamcity[enteredTheMatrix]
            ##teamcity[testSuiteStarted name='tests/test_d.by' locationHint='file://$path']
            ##teamcity[testStarted name='test_ok' locationHint='file://$path:4' metainfo='tests/test_d.py::test_ok']
            ##teamcity[testFinished name='test_ok' duration='12']
            ##teamcity[testSuiteStarted name='TestGroup' locationHint='file://$path:8']
            ##teamcity[testStarted name='test_in_class' locationHint='file://$path:9' metainfo='tests/test_d.py::TestGroup::test_in_class']
            ##teamcity[testFailed name='test_in_class' message='assert False']
            ##teamcity[testFinished name='test_in_class' duration='3']
            ##teamcity[testSuiteFinished name='TestGroup']
            ##teamcity[testSuiteFinished name='tests/test_d.by']
            ========================= 1 failed, 1 passed in 0.01s ==========================

        """.trimIndent()
        ByAdapterOutput.deliver(ByAdapterOutput.CONSOLE, "bpd: attached\n", handler, console)
        for (chunk in output.chunked(37)) ByAdapterOutput.deliver(ByAdapterOutput.STDOUT, chunk, handler, console)
        ByAdapterOutput.deliver(ByAdapterOutput.TELEMETRY, "{}", handler, console)
        handler.destroyProcess()

        val storage = TestStateStorage.getInstance(project)
        val failed = ByTestKeys.of(project, file, "TestGroup::test_in_class")
        val passed = ByTestKeys.of(project, file, "test_ok")
        PlatformTestUtil.waitWithEventsDispatching(
            "the run's results should be kept",
            { storage.getState(failed) != null && storage.getState(passed) != null },
            10,
        )
        val tests = console.resultsViewer.root.allTests.filterIsInstance<SMTestProxy>()
        assertEquals(setOf("tests/test_d.by", "test_ok", "TestGroup", "test_in_class"), tests.drop(1).map { it.name }.toSet())
        val inClass = tests.single { it.name == "test_in_class" }
        val ok = tests.single { it.name == "test_ok" }
        assertTrue(inClass.isDefect)
        assertTrue(ok.isPassed)
        assertEquals(inClass.magnitude, storage.getState(failed)?.magnitude)
        assertEquals(ok.magnitude, storage.getState(passed)?.magnitude)
    }

    /**
     * An ordinary `by run` under bpd: its console is attached to the same process, so the program's
     * output is printed once, by the console hearing the process, and the adapter's own remarks are
     * printed on it directly; telemetry is not printed at all.
     */
    @Test
    fun `a run's console prints the program's output once`() = onEdt {
        val handler = NopProcessHandler()
        val console = TextConsoleBuilderFactory.getInstance().createBuilder(project).console as ConsoleViewImpl
        Disposer.register(fixture.testRootDisposable, console)
        console.component
        console.attachToProcess(handler)
        handler.startNotify()
        ByAdapterOutput.deliver(ByAdapterOutput.CONSOLE, "attached\n", handler, console)
        ByAdapterOutput.deliver(ByAdapterOutput.STDOUT, "total=", handler, console)
        ByAdapterOutput.deliver(ByAdapterOutput.STDOUT, "3\n", handler, console)
        ByAdapterOutput.deliver(ByAdapterOutput.STDERR, "warning\n", handler, console)
        ByAdapterOutput.deliver(ByAdapterOutput.TELEMETRY, "{\"event\": 1}\n", handler, console)
        // the console orders a process's stdout and stderr by when they came, holding one back a moment
        PlatformTestUtil.waitWithEventsDispatching("the stderr should be printed", {
            console.flushDeferredText()
            "warning" in console.text
        }, 10)
        assertEquals("attached\ntotal=3\nwarning\n", console.text)
    }

    /** A child bpd took up has no process of the IDE's: its program's output is printed on its console. */
    @Test
    fun `a session with no process prints the program's output on its console`() = onEdt {
        val console = TextConsoleBuilderFactory.getInstance().createBuilder(project).console as ConsoleViewImpl
        Disposer.register(fixture.testRootDisposable, console)
        console.component
        ByAdapterOutput.deliver(ByAdapterOutput.STDOUT, "total=3\n", run = null, console)
        console.flushDeferredText()
        assertEquals("total=3\n", console.text)
    }
}
