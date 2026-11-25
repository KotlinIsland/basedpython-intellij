package dev.basedpython.pycharm.run.test.history

import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.testframework.sm.runner.GeneralIdBasedToSMTRunnerEventsConvertor
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.util.xmlb.XmlSerializer
import dev.basedpython.pycharm.run.model.ByFabricatedTests
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.test.ByTestConfiguration
import dev.basedpython.pycharm.run.test.ByTestConfigurationType
import dev.basedpython.pycharm.run.test.tree.ByTestEventsConverter
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The IDE's own history of each test, which the platform's `TestStateStorage` cannot give: the last ten
 * runs of a test, each with its outcome, duration and time, kept by the test's key and in the project's
 * cache file, bounded, and summed run by run for a parametrized test and its cases.
 */
@TestFixtures
class ByTestHistoryTest {

    private val fixture by codeInsightFixture()

    private val project get() = fixture.project

    private val history get() = ByTestHistory.getInstance(project)

    private fun run(outcome: ByTestOutcome, runId: Long, duration: Long? = 10, finishedAt: Long = runId) =
        ByTestRun(outcome, duration, finishedAt, runId)

    /** A history of its own, as a fresh session's, whose clock is cancelled with [body]. */
    private fun <T> fresh(body: (ByTestHistory) -> T): T {
        val scope = CoroutineScope(Job())
        try {
            return body(ByTestHistory(project, scope))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a test's runs are kept oldest first, and only the last ten`() = fresh { history ->
        for (id in 1L..12L) history.record("k", run(if (id % 3 == 0L) ByTestOutcome.FAILED else ByTestOutcome.PASSED, id, duration = id))
        val runs = history.runsOf(listOf("k"))
        assertEquals((3L..12L).toList(), runs.map { it.runId })
        assertEquals((3L..12L).toList(), runs.map { it.durationMs })
        assertEquals(listOf(3L, 6L, 9L, 12L), runs.filter { it.outcome == ByTestOutcome.FAILED }.map { it.runId })
        assertEquals(emptyList<ByTestRun>(), history.runsOf(listOf("other")))
    }

    /**
     * A parametrized test is its cases: in a run where one failed it failed, and it took what they took
     * together, finishing with the last. A case run alone is a run of the test too.
     */
    @Test
    fun `a test and its cases are summed run by run`() = fresh { history ->
        history.record("t[1]", run(ByTestOutcome.PASSED, 1, duration = 5, finishedAt = 100))
        history.record("t[2]", run(ByTestOutcome.FAILED, 1, duration = 7, finishedAt = 105))
        history.record("t[1]", run(ByTestOutcome.PASSED, 2, duration = 4, finishedAt = 200))
        history.record("t[2]", run(ByTestOutcome.PASSED, 2, duration = null, finishedAt = 201))
        history.record("t[2]", run(ByTestOutcome.SKIPPED, 3, duration = 0, finishedAt = 300))
        history.record("t[1]", run(ByTestOutcome.PASSED, 4, duration = null, finishedAt = 400))
        assertEquals(
            listOf(
                ByTestRun(ByTestOutcome.FAILED, 12, 105, 1),
                ByTestRun(ByTestOutcome.PASSED, 4, 201, 2),
                ByTestRun(ByTestOutcome.SKIPPED, 0, 300, 3),
                ByTestRun(ByTestOutcome.PASSED, null, 400, 4),
            ),
            history.runsOf(listOf("t", "t[1]", "t[2]")),
        )
    }

    @Test
    fun `the history is kept in the cache file and read back`() {
        val written = fresh { history ->
            history.record("by_test_item://tests/test_a.by::test_x", run(ByTestOutcome.PASSED, 1, duration = 12, finishedAt = 1000))
            history.record("by_test_item://tests/test_a.by::test_x", run(ByTestOutcome.SKIPPED, 2, duration = null, finishedAt = 2000))
            history.record("by_test_item://tests/test_a.by::test_y[a,b;c]", run(ByTestOutcome.FAILED, 2, duration = 30, finishedAt = 2001))
            XmlSerializer.serialize(history.state)
        }
        fresh { history ->
            history.loadState(XmlSerializer.deserialize(written, ByTestHistory.State::class.java))
            assertEquals(
                listOf(run(ByTestOutcome.PASSED, 1, 12, 1000), run(ByTestOutcome.SKIPPED, 2, null, 2000)),
                history.runsOf(listOf("by_test_item://tests/test_a.by::test_x")),
            )
            assertEquals(listOf(run(ByTestOutcome.FAILED, 2, 30, 2001)), history.runsOf(listOf("by_test_item://tests/test_a.by::test_y[a,b;c]")))
        }
    }

    /** A cache file is the user's to break: what does not read as a run is dropped, and the rest kept. */
    @Test
    fun `what does not read as a run is dropped from the file`() {
        assertEquals(
            listOf(run(ByTestOutcome.PASSED, 2, 3, 1), run(ByTestOutcome.FAILED, 6, null, 5)),
            ByTestHistory.unpack("p,3,1,2;x,1,1,1;p,1,1;p,a,1,1;;f,,5,6"),
        )
        val runs = listOf(run(ByTestOutcome.SKIPPED, 9, null, 8), run(ByTestOutcome.FAILED, 10, 0, 9))
        assertEquals(runs, ByTestHistory.unpack(ByTestHistory.pack(runs)))
    }

    /** Every test ever run is not kept: past the bound, those whose last run is oldest go first. */
    @Test
    fun `only the tests run most recently are kept`() = fresh { history ->
        val over = 5
        for (i in 0 until ByTestHistory.TESTS + over) history.record("t$i", run(ByTestOutcome.PASSED, i.toLong(), finishedAt = 10_000L + i))
        // an old test run again is recent
        history.record("t0", run(ByTestOutcome.PASSED, 99_999, finishedAt = 99_999))
        history.runFinished()
        val kept = (0 until ByTestHistory.TESTS + over).filter { history.runsOf(listOf("t$it")).isNotEmpty() }
        assertEquals(ByTestHistory.TESTS, kept.size)
        assertEquals(buildList { add(0); addAll((over + 1) until ByTestHistory.TESTS + over) }, kept)
        assertEquals(ByTestHistory.TESTS, history.state.tests.size)
    }

    /**
     * What a basedpython run reports is recorded, by the key each test's location is, with its duration
     * and outcome, a skipped test as skipped: a staged 0.0.3 run's messages, as the gutter's test has
     * them, with durations.
     */
    @Test
    fun `a run's tests are recorded as they finish`() = onEdt {
        val file = fixture.addFileToProject("tests/test_h.by", ByFabricatedTests.SOURCE).virtualFile
        ByProgramModel.getInstance(project).rememberTestItems(file, ByFabricatedTests.ITEMS)
        val path = file.path
        val before = System.currentTimeMillis()
        run(
            """
            ##teamcity[enteredTheMatrix]
            ##teamcity[testSuiteStarted name='tests/test_h.by' locationHint='file://$path']
            ##teamcity[testStarted name='test_ok' locationHint='file://$path:4' metainfo='tests/test_h.py::test_ok']
            ##teamcity[testFinished name='test_ok' duration='12']
            ##teamcity[testSuiteStarted name='TestGroup' locationHint='file://$path:8']
            ##teamcity[testStarted name='test_in_class' locationHint='file://$path:9' metainfo='tests/test_h.py::TestGroup::test_in_class']
            ##teamcity[testFailed name='test_in_class' message='assert False']
            ##teamcity[testFinished name='test_in_class' duration='3']
            ##teamcity[testSuiteFinished name='TestGroup']
            ##teamcity[testStarted name='test_number|[10|]' locationHint='file://$path:13' metainfo='tests/test_h.py::test_number|[10|]']
            ##teamcity[testIgnored name='test_number|[10|]' message='skip']
            ##teamcity[testFinished name='test_number|[10|]' duration='0']
            ##teamcity[testStarted name='test_number|[20|]' locationHint='file://$path:13' metainfo='tests/test_h.py::test_number|[20|]']
            ##teamcity[testFinished name='test_number|[20|]' duration='40']
            ##teamcity[testSuiteFinished name='tests/test_h.by']
            """.trimIndent(),
        )
        fun runs(id: String) = history.runsOf(listOf(ByTestKeys.of(project, file, id)))
        assertEquals(listOf(ByTestOutcome.PASSED to 12L), runs("test_ok").map { it.outcome to it.durationMs })
        assertEquals(listOf(ByTestOutcome.FAILED to 3L), runs("TestGroup::test_in_class").map { it.outcome to it.durationMs })
        assertEquals(listOf(ByTestOutcome.SKIPPED), runs("test_number[10]").map { it.outcome })
        assertEquals(listOf(ByTestOutcome.PASSED), runs("test_number[20]").map { it.outcome })
        val all = listOf("test_ok", "TestGroup::test_in_class", "test_number[10]", "test_number[20]").flatMap(::runs)
        // one run, the same for every test of it
        assertEquals(1, all.map { it.runId }.distinct().size)
        assertTrue(all.all { it.finishedAt >= before })
    }

    /** A run of a configuration that is not basedpython's is not this history's to keep, though its test has a key. */
    @Test
    fun `another configuration's run is not recorded`() = onEdt {
        val root = SMTestProxy.SMRootTestProxy()
        val test = SMTestProxy("test_ok", false, "by_test_item://tests/test_other.by::test_ok")
        root.addChild(test)
        val listener = ByTestHistoryListener(project)
        listener.onTestingStarted(root)
        test.setStarted()
        test.setFinished()
        listener.onTestFinished(test)
        listener.onTestingFinished(root)
        assertTrue(history.isEmpty)
    }

    private suspend fun run(text: String): SMTestProxy.SMRootTestProxy {
        val configuration = ByTestConfigurationType.getInstance().configurationFactories.single().createTemplateConfiguration(project) as ByTestConfiguration
        val properties = SMTRunnerConsoleProperties(configuration, FRAMEWORK, DefaultRunExecutor.getRunExecutorInstance())
        properties.isIdBasedTestTree = true
        Disposer.register(fixture.testRootDisposable, properties)
        val root = SMTestProxy.SMRootTestProxy()
        root.setTestConsoleProperties(properties)
        val processor = GeneralIdBasedToSMTRunnerEventsConvertor(project, root, FRAMEWORK)
        val converter = ByTestEventsConverter(FRAMEWORK, properties)
        Disposer.register(fixture.testRootDisposable, converter)
        Disposer.register(fixture.testRootDisposable, processor)
        converter.setProcessor(processor)
        processor.onStartTesting()
        for (line in text.lineSequence()) converter.process(line + "\n", ProcessOutputTypes.STDOUT)
        converter.flushBufferOnProcessTermination(0)
        processor.onFinishTesting()
        // what the processor put on the EDT, run before this resumes there
        yield()
        return root
    }

    private companion object {
        const val FRAMEWORK = "pytest (by)"
    }
}
