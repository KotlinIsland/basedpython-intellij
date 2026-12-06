package dev.basedpython.pycharm.run.test

import com.intellij.execution.target.LanguageRuntimeType
import com.intellij.execution.target.TargetEnvironmentAwareRunProfile
import com.intellij.execution.target.TargetEnvironmentConfiguration
import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.Executor
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.testframework.AbstractTestProxy
import com.intellij.execution.testframework.TestConsoleProperties
import com.intellij.execution.testframework.actions.AbstractRerunFailedTestsAction
import com.intellij.execution.testframework.autotest.ToggleAutoTestAction
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.execution.ui.ConsoleView
import com.intellij.openapi.ui.ComponentContainer
import com.intellij.util.execution.ParametersListUtil
import dev.basedpython.pycharm.run.test.tree.ByTestLocator

/**
 * *Rerun Failed Tests* for a `.by` test run: the same configuration, run on the failed tests' node
 * ids alone.
 *
 * Each test in the results tree carries its pytest node id, as pytest reported it for the staged tree
 * (`tests/test_geometry.py::TestClassify::test_square`): as its `metainfo` where `by`'s test reporter
 * built the tree, and as its `by_test://` URL where the plugin read pytest's `-v` lines. A node id is
 * what [ByTestOptions.paths] takes — so the rerun is the run's own configuration with its paths
 * swapped for those ids, and nothing is re-derived from the tree.
 */
internal class ByRerunFailedTestsAction(console: ComponentContainer, properties: TestConsoleProperties) :
    AbstractRerunFailedTestsAction(console) {

    init {
        init(properties)
    }

    override fun getRunProfile(environment: ExecutionEnvironment): MyRunProfile? {
        val configuration = myConsoleProperties.configuration as? ByTestConfiguration ?: return null
        val failed = ByRerunTargets.ofFailed(getFailedTests(configuration.project))
        if (failed.isEmpty()) return null
        val rerun = configuration.clone() as ByTestConfiguration
        rerun.options.paths = ParametersListUtil.join(failed)
        // on the configuration's run target too: a profile that does not say so is run on this machine
        return object : MyRunProfile(rerun), TargetEnvironmentAwareRunProfile {
            override fun getState(executor: Executor, env: ExecutionEnvironment): RunProfileState = rerun.getState(executor, env)
            override fun canRunOn(target: TargetEnvironmentConfiguration): Boolean = rerun.canRunOn(target)
            override fun getDefaultLanguageRuntimeType(): LanguageRuntimeType<*> = rerun.defaultLanguageRuntimeType
            override fun getDefaultTargetName(): String? = rerun.defaultTargetName
            override fun setDefaultTargetName(targetName: String?) {
                rerun.defaultTargetName = targetName
            }
        }
    }
}

/** The pytest node ids failed tests are rerun on. */
object ByRerunTargets {

    /**
     * The pytest node id of a `.by` test run's test: the [metainfo] `by`'s reporter gave it, or what its
     * `by_test://` [locationUrl] names; null for anything else.
     */
    fun nodeId(locationUrl: String?, metainfo: String?): String? {
        if (!metainfo.isNullOrBlank()) return metainfo
        val prefix = ByTestLocator.PROTOCOL + "://"
        return locationUrl?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.takeIf { it.isNotBlank() }
    }

    /** [nodeIds] once each, in order, leaving out the tests that have none. */
    fun nodeIds(nodeIds: List<String?>): List<String> = nodeIds.filterNotNull().distinct()

    /**
     * The node ids the [failed] nodes of a results tree are rerun on: each failed test's, once. Not a
     * suite's: a failed file or class is failed for one of its tests, and naming it reruns all of it. A
     * subtest, a test in a test, is run by running its test, which has the node id: a test some
     * subtests of which failed is rerun once, whether it is named or they are.
     */
    fun ofFailed(failed: List<AbstractTestProxy>): List<String> = nodeIds(
        failed.filter { !it.isSuiteNode() }.map { proxy ->
            val test = testOf(proxy)
            nodeId(test.locationUrl, (test as? SMTestProxy)?.metainfo)
        },
    )

    /**
     * The node ids a run of the [selected] nodes of a results tree runs: each one's, file, class or
     * test, but for a node under another selected node, which running that one runs already, and a
     * subtest by its test's, as [ofFailed] names it. Null when the root is among them, which is the
     * whole run.
     */
    fun ofSelected(selected: List<AbstractTestProxy>): List<String>? {
        if (selected.any { it.parent == null }) return null
        val chosen = selected.toSet()
        return nodeIds(
            selected
                .filter { proxy -> generateSequence(proxy.parent) { it.parent }.none { it in chosen } }
                .map { proxy -> testOf(proxy).let { nodeId(it.locationUrl, (it as? SMTestProxy)?.metainfo) } },
        )
    }

    /** The test [proxy] is, or for a subtest, the test it is in; a suite is itself. */
    private fun testOf(proxy: AbstractTestProxy): AbstractTestProxy =
        generateSequence(proxy) { it.parent?.takeUnless { parent -> parent.isSuiteNode() } }.last()

    /** Whether [this] is a suite, a file or a class, rather than a test; the root is one. */
    private fun AbstractTestProxy.isSuiteNode(): Boolean = (this as? SMTestProxy)?.isSuite ?: !isLeaf
}

/**
 * The run window's restart actions for a `.by` test run, as Python's and JUnit's test runs have:
 * *Rerun Failed Tests* and *Rerun Automatically*.
 */
internal fun DefaultExecutionResult.withTestRestartActions(console: ConsoleView): DefaultExecutionResult {
    val view = console as? SMTRunnerConsoleView ?: return this
    val rerun = (view.properties as? SMTRunnerConsoleProperties)?.createRerunFailedTestsAction(console)
    rerun?.setModel(view.resultsViewer)
    setRestartActions(*listOfNotNull(rerun, ToggleAutoTestAction()).toTypedArray())
    return this
}
