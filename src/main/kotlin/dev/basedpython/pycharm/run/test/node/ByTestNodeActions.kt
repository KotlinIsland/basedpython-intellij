package dev.basedpython.pycharm.run.test.node

import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.walk
import dev.basedpython.pycharm.run.test.ByTestRunner
import dev.basedpython.pycharm.run.test.ByTestRunners
import dev.basedpython.pycharm.run.test.tree.ByTestLocations
import com.intellij.execution.Executor
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.util.execution.ParametersListUtil
import dev.basedpython.pycharm.run.test.ByTestTargets
import org.jetbrains.annotations.TestOnly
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
        for (source in kinds.sortedBy { it.ordinal }) run(project, Launch(source, ByTestRunners.forProject(project), emptyList()), executor)
    }

    /** One run of the node view: [targets] (none meaning every test of [source]), as [source]'s command runs them, by [runner]. */
    data class Launch(val source: ByTestSource, val runner: ByTestRunner, val targets: List<String>)

    /** A node picked to run: its [target] as the tree stores it, and the collection it is read by. */
    data class Picked(val target: String, val source: ByTestSource)

    /**
     * The launches that run every one of [picked]: one per command that has to run them, each with all
     * of its targets in one pytest run, as *Rerun Failed Tests* names several.
     *
     * A staged collection's two halves are two commands ([runAll]), and pytest and Django's
     * `manage.py test` ([runnerOf]) are two more, so the targets are grouped by both; within a group
     * they keep the order they were picked in, once each. Kinds come in [runAll]'s order.
     */
    fun launches(picked: List<Picked>, runnerOf: (Picked) -> ByTestRunner): List<Launch> =
        picked.distinct()
            .groupBy { it.source to runnerOf(it) }
            .entries
            .sortedBy { (key, _) -> key.first.ordinal }
            .map { (key, group) -> Launch(key.first, key.second, group.map { it.target }) }

    /** Runs every one of [picked] under [executor], in as few launches as [launches] says it takes. */
    fun run(project: Project, picked: List<Picked>, executor: Executor) {
        for (launch in launches(picked) { runnerFor(project, it.target, it.source) }) run(project, launch, executor)
    }

    /**
     * Runs [launch] under [executor].
     *
     * The configuration is created as a temporary one, the same thing the gutter icons and
     * right-click Run produce: it shows up in the run combo box, can be edited or saved from
     * there, and is evicted once enough others accumulate.
     */
    fun run(project: Project, launch: Launch, executor: Executor) {
        val settings = configuration(project, launch)
        RunManager.getInstance(project).setTemporaryConfiguration(settings)
        // Show the scope as running before the process has said anything; see [markRunning].
        ByTestNodeService.getInstance(project).markRunning(launch.targets, launch.source)
        execute(settings, executor)
    }

    /**
     * The configuration that runs [launch]. Every kind of target is already what its pytest run takes:
     * a transpiled one names the file where `by run` stages it, and one collected in place or by plain
     * pytest names the file in the project. Several are joined as
     * [dev.basedpython.pycharm.run.test.ByTestOptions.paths] reads them, so a case whose parameters
     * hold a space stays one target.
     */
    fun configuration(project: Project, launch: Launch): RunnerAndConfigurationSettings {
        val plain = launch.source == ByTestSource.PYTHON
        val scope = ByTestTargets.scopeOf(launch.targets) ?: if (plain) "(.py tests)" else null
        val settings = RunManager.getInstance(project).createConfiguration(
            ByTestTargets.configurationName(launch.runner, scope),
            ByTestConfigurationType.getInstance().testFactory,
        )
        val configuration = settings.configuration as ByTestConfiguration
        configuration.options.paths = ParametersListUtil.join(launch.targets)
        configuration.options.plainPytest = plain
        configuration.options.runner = launch.runner
        if (configuration.options.workingDir.isBlank()) {
            project.basePath?.let { configuration.options.workingDir = it }
        }
        return settings
    }

    /** What starts a configuration; the platform's, but for a test that has to see what would have run. */
    @Volatile
    private var execute: (RunnerAndConfigurationSettings, Executor) -> Unit = ProgramRunnerUtil::executeConfiguration

    /** Has [launcher] start the configurations launched until [parent] is disposed, in place of the platform. */
    @TestOnly
    fun launchWithForTests(parent: Disposable, launcher: (RunnerAndConfigurationSettings, Executor) -> Unit) {
        execute = launcher
        Disposer.register(parent) { execute = ProgramRunnerUtil::executeConfiguration }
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
