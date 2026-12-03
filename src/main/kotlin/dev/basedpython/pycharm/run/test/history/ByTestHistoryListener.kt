package dev.basedpython.pycharm.run.test.history

import com.intellij.execution.testframework.sm.runner.SMTRunnerEventsListener
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.project.Project
import dev.basedpython.pycharm.run.test.ByTestConfiguration
import dev.basedpython.pycharm.run.test.tree.ByTestKeys

/**
 * Feeds [ByTestHistory] each test a basedpython run finishes, whichever button started it: the gutter,
 * the run combo box, a rerun, the run-until-it-fails loop ([ByRunUntilFailure]) or the test tree.
 *
 * A test is recorded by its location URL, its key ([ByTestKeys]), which pytest's and Django's runs
 * both give it; a run of another framework's configuration, or a node with no such key, is not, nor a
 * subtest, whose location is its test's key as a subtest's ([ByTestKeys.subtestOf]): its test is the
 * test, with a result of its own, which failed when one of them did. A test
 * stopped mid-run is never finished, and so not recorded: it neither passed nor failed. A skipped one
 * is recorded as skipped, which the history counts as neither.
 *
 * Registered from `basedpython-testrunner.xml`, as [dev.basedpython.pycharm.run.test.node.ByTestRunStateListener]
 * is, since it implements the SM runner's interface.
 */
internal class ByTestHistoryListener(private val project: Project) : SMTRunnerEventsListener {

    override fun onTestingStarted(root: SMTestProxy.SMRootTestProxy) {
        if (isOurs(root)) ByTestHistory.getInstance(project).runStarted(root)
    }

    /**
     * Fires for every test, after `onTestFailed` or `onTestIgnored` when there was one, so the proxy says
     * how it came out. A failed or skipped test is told of as it fails or is skipped, before its duration
     * comes; that is settled when the run ends.
     */
    override fun onTestFinished(test: SMTestProxy) {
        val root = test.root ?: return
        if (!isOurs(root)) return
        val key = keyOf(test) ?: return
        val outcome = when {
            test.isIgnored -> ByTestOutcome.SKIPPED
            test.isPassed -> ByTestOutcome.PASSED
            else -> ByTestOutcome.FAILED
        }
        ByTestHistory.getInstance(project).record(key, outcome, test.duration, root)
    }

    /**
     * Settles each test's duration as the run's tree finally has it (measured: a test that failed
     * reached [onTestFinished] with none, though its `testFinished` gave one), then redraws.
     */
    override fun onTestingFinished(root: SMTestProxy.SMRootTestProxy) {
        if (!isOurs(root)) return
        val history = ByTestHistory.getInstance(project)
        val runId = history.runIdOf(root)
        if (runId != null) {
            for (test in root.allTests) {
                // a test with subtests is no leaf, and a subtest has no key
                if (test.isSuite || !test.isFinal || test.wasTerminated()) continue
                val key = keyOf(test) ?: continue
                test.duration?.let { history.settle(key, runId, it) }
            }
        }
        history.runFinished()
    }

    private fun keyOf(test: SMTestProxy): String? = test.locationUrl?.takeIf { it.startsWith(ByTestKeys.PROTOCOL + "://") }

    private fun isOurs(root: SMTestProxy.SMRootTestProxy): Boolean =
        root.testConsoleProperties?.configuration is ByTestConfiguration

    override fun onTestsCountInSuite(count: Int) = Unit
    override fun onTestStarted(test: SMTestProxy) = Unit
    override fun onTestFailed(test: SMTestProxy) = Unit
    override fun onTestIgnored(test: SMTestProxy) = Unit
    override fun onSuiteStarted(suite: SMTestProxy) = Unit
    override fun onSuiteFinished(suite: SMTestProxy) = Unit
    override fun onCustomProgressTestsCategory(categoryName: String?, testCount: Int) = Unit
    override fun onCustomProgressTestStarted() = Unit
    override fun onCustomProgressTestFailed() = Unit
    override fun onCustomProgressTestFinished() = Unit
    override fun onSuiteTreeNodeAdded(testProxy: SMTestProxy?) = Unit
    override fun onSuiteTreeStarted(suite: SMTestProxy?) = Unit
}
