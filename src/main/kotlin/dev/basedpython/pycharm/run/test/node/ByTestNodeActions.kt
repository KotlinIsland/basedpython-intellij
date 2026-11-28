package dev.basedpython.pycharm.run.test.node

import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.walk
import dev.basedpython.pycharm.run.test.ByTestRunner
import dev.basedpython.pycharm.run.test.ByTestRunners
import dev.basedpython.pycharm.run.test.tree.ByTestLocations
import com.intellij.execution.Executor
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import dev.basedpython.pycharm.run.test.ByTestConfiguration
import dev.basedpython.pycharm.run.test.ByTestConfigurationType
import dev.basedpython.pycharm.run.test.tree.ByTestSources

/**
 * What the node view can do with a node: run it, and open the code behind it.
 *
 * Both take a pytest target as the tree stores it — naming the file in the tree `by run` stages, or
 * the `.py` plain pytest collected, exactly as pytest reported it.
 */
internal object ByTestNodeActions {

    /**
     * Runs everything, which takes one launch per kind of test the tree holds.
     *
     * A tree collected in place is one kind, every test of the project, and one run. A staged
     * collection's two halves are two different commands, `by run pytest` of the staged tree and plain
     * pytest in the project, so "run all" in a project with both is two runs. They overlap: the staged
     * tree holds the project's `.py` too, so there each `.py` test runs twice.
     */
    fun runAll(project: Project, executor: Executor, sources: Set<ByTestSource>) {
        val kinds = sources.ifEmpty { setOf(ByTestSource.TRANSPILED) }
        for (source in kinds.sortedBy { it.ordinal }) run(project, null, executor, source)
    }

    /**
     * Runs [target] (null meaning the whole project) under [executor].
     *
     * The configuration is created as a temporary one, the same thing the gutter icons and
     * right-click Run produce: it shows up in the run combo box, can be edited or saved from
     * there, and is evicted once enough others accumulate.
     */
    fun run(
        project: Project,
        target: String?,
        executor: Executor,
        source: ByTestSource = ByTestSource.TRANSPILED,
    ) {
        // Every kind of target is already what its pytest run takes: a transpiled one names the file
        // where `by run` stages it, and one collected in place or by plain pytest names the file in
        // the project.
        val plain = source == ByTestSource.PYTHON
        val paths = target.orEmpty()
        val runner = runnerFor(project, target, source)
        val framework = if (runner == ByTestRunner.DJANGO) "Django tests" else "pytest"
        val runManager = RunManager.getInstance(project)
        val settings = runManager.createConfiguration(
            when {
                paths.isNotBlank() -> "$framework $paths"
                plain -> "$framework (.py tests)"
                else -> framework
            },
            ByTestConfigurationType.getInstance().testFactory,
        )
        val configuration = settings.configuration as ByTestConfiguration
        configuration.options.paths = paths
        configuration.options.plainPytest = plain
        configuration.options.runner = runner
        if (configuration.options.workingDir.isBlank()) {
            project.basePath?.let { configuration.options.workingDir = it }
        }
        runManager.setTemporaryConfiguration(settings)
        // Show the scope as running before the process has said anything; see [markRunning].
        ByTestNodeService.getInstance(project).markRunning(target, source)
        ProgramRunnerUtil.executeConfiguration(settings, executor)
    }

    /**
     * What runs [target]: [ByTestRunners]' choice for the file and test it names, or for the project
     * when it names none.
     */
    private fun runnerFor(project: Project, target: String?, source: ByTestSource): ByTestRunner {
        if (target.isNullOrBlank()) return ByTestRunners.forProject(project)
        val location = ByTestLocations.parse(target) ?: return ByTestRunners.forProject(project)
        val place = ByTestSources.locate(project, target, staged = source == ByTestSource.TRANSPILED)
            ?: return ByTestRunners.forProject(project)
        val model = ByProgramModel.getInstance(project)
        val items = model.projectTests()?.byFile?.get(place.file).orEmpty()
        val item = items.walk().firstOrNull { it.symbols == location.symbols }
        return ByTestRunners.forFile(project, place.file, unittest = item?.holdsUnittest ?: items.any { it.holdsUnittest })
    }

    /**
     * Opens the declaration [target] was collected from — in the `.by` `by run` staged it from, or the
     * file it names in the project — and reports whether it could. With a [line], that 0-based line of
     * the file instead: where an error pytest refused the file for was raised.
     *
     * The same resolution the test tree of a *run* navigates with ([ByTestSources.locate]), so both
     * views land on the same name for the same node id.
     */
    fun navigate(
        project: Project,
        target: String?,
        source: ByTestSource = ByTestSource.TRANSPILED,
        line: Int? = null,
    ): Boolean {
        if (target == null) return false
        val staged = source == ByTestSource.TRANSPILED
        if (line != null) {
            val file = ByTestSources.sourceFile(project, target, staged) ?: return false
            OpenFileDescriptor(project, file, line, 0).navigate(true)
            return true
        }
        val place = ByTestSources.locate(project, target, staged) ?: return false
        OpenFileDescriptor(project, place.file, place.offset).navigate(true)
        return true
    }
}
