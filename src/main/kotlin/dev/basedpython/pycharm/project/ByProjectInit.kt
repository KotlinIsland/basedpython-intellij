package dev.basedpython.pycharm.project

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.ProcessOutput
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.util.EnvironmentUtil
import dev.basedpython.pycharm.actions.ByCli
import dev.basedpython.pycharm.env.ByLaunch
import dev.basedpython.pycharm.lsp.BasedPythonBinaries
import dev.basedpython.pycharm.lsp.BasedPythonNotifications
import dev.basedpython.pycharm.run.runCapturing
import dev.basedpython.pycharm.util.BasedPythonBundle
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/**
 * A new project, as `by init` writes it: the build backend, the `src` layout and the python version
 * are `by`'s to decide, so the New Project wizards of IntelliJ IDEA ([BasedPythonScaffoldStep]) and
 * PyCharm ([dev.basedpython.pycharm.project.python.BasedPythonPyCharmGenerator]) run it rather than
 * writing a project of their own, which drifted from what `by` builds and runs.
 *
 * A command rather than a request to a server: nothing is open in a project that does not exist yet,
 * and `by init` is the one place the layout is decided.
 *
 * Always `--no-sync`: PyCharm's dialog makes the interpreter itself after this, by syncing the
 * project's `pyproject.toml` where uv makes it, and IntelliJ IDEA's wizard makes none. Always
 * `--no-git-merge`: the repository is made after the project opens, and the merge driver is set up
 * then ([dev.basedpython.pycharm.vcs.ByGitMergeOffers]).
 */
internal object ByProjectInit {

    /** A project the wizards can make; [key] names it in the bundle. */
    enum class Template(val key: String, val kind: String) {
        APPLICATION("wizard.template.app", "--app"),
        LIBRARY("wizard.template.lib", "--lib"),

        /** A library to `by init`, with [ByDjangoScaffold]'s project laid over it. */
        DJANGO("wizard.template.django", "--lib"),
    }

    sealed interface Outcome {
        /**
         * Written. [entryPoint] is the file to open: an application's `main.by`, a library's
         * package; `null` where `by init` wrote neither.
         */
        data class Created(val entryPoint: Path?) : Outcome

        /** No `by` was found to run. */
        data object NoBy : Outcome

        /** `by init`, or the template laid over what it wrote, refused, saying [reason]. */
        data class Failed(val reason: @NlsContexts.NotificationContent String) : Outcome
    }

    fun arguments(root: Path, name: String, template: Template): List<String> =
        listOf("init", "--name", name, template.kind, "--no-git-merge", "--no-sync", root.toString())

    /**
     * Runs `by init` in [root] for a project called [name], and lays [template] over it.
     *
     * Run in [root] itself, as `by init` reads the python version from the environment of the
     * directory it is run in. The file to open is found among the files it wrote, rather than by
     * working out the package `by` names after [name]: that rule is `by`'s.
     *
     * From the EDT under a modal progress, which IntelliJ IDEA's wizard calls its steps on; from any
     * other thread, as PyCharm's dialog may call its generator, cancellably where it is.
     */
    fun create(project: Project, root: Path, name: String, template: Template): Outcome {
        val launch = BasedPythonBinaries.launchBy(project, searchFrom = root) ?: return Outcome.NoBy
        return create(launch, root, name, template)
    }

    /** [create] with the `by` [launch] names. */
    fun create(launch: ByLaunch, root: Path, name: String, template: Template): Outcome {
        val before = sources(root)
        val command = withoutEnvironment(ByCli.commandLine(launch, arguments(root, name, template), root))
        val output = try {
            execute(command)
        } catch (e: ExecutionException) {
            return Outcome.Failed(e.message ?: BasedPythonBundle.message("wizard.byInit.notStarted", command.exePath))
        }
        if (output.isCancelled || output.exitCode != 0) {
            return Outcome.Failed(output.stderr.trim().ifEmpty { output.stdout.trim() }.ifEmpty {
                BasedPythonBundle.message("wizard.byInit.exit", output.exitCode)
            })
        }
        val written = sources(root) - before
        val entry = when (template) {
            Template.APPLICATION -> "main.by"
            Template.LIBRARY, Template.DJANGO -> "__init__.by"
        }
        val entryPoint = written.firstOrNull { it.name == entry }
        if (template == Template.DJANGO) {
            val packageDirectory = entryPoint?.parent
                ?: return Outcome.Failed(BasedPythonBundle.message("wizard.django.noPackage", entry))
            ByDjangoScaffold.layOver(root, packageDirectory)?.let { return Outcome.Failed(it) }
        }
        return Outcome.Created(entryPoint)
    }

    /** Says what went wrong, once the project it was for is open. */
    fun report(project: Project, outcome: Outcome) {
        when (outcome) {
            is Outcome.Created -> Unit
            Outcome.NoBy -> BasedPythonNotifications.binaryMissing(project, BasedPythonBinaries.BIN_BY).notify(project)
            is Outcome.Failed -> NotificationGroupManager.getInstance()
                .getNotificationGroup(BasedPythonNotifications.GROUP_ID)
                .createNotification(
                    BasedPythonBundle.message("wizard.byInit.failed"),
                    HtmlChunk.text(outcome.reason).toString(),
                    NotificationType.ERROR,
                )
                .notify(project)
        }
    }

    /**
     * The interpreter's `major.minor` and the one the project at [root] pins in `.python-version`,
     * as `by init` writes it, where [interpreterVersion] (`Python 3.13.18`) is older; `null` where it
     * is not, or either cannot be read.
     */
    fun olderPython(root: Path, interpreterVersion: String): Pair<String, String>? {
        val pinFile = root.resolve(".python-version")
        val pinned = if (Files.isRegularFile(pinFile)) version(Files.readString(pinFile)) else null
        val interpreter = version(interpreterVersion)
        if (pinned == null || interpreter == null) return null
        if (compareValuesBy(interpreter, pinned, { it.first }, { it.second }) >= 0) return null
        return "${interpreter.first}.${interpreter.second}" to "${pinned.first}.${pinned.second}"
    }

    /** The first `major.minor` in [text]: `Python 3.13.18` and `3.14` alike. */
    private fun version(text: String): Pair<Int, Int>? =
        Regex("""(\d+)\.(\d+)""").find(text)?.destructured?.let { (major, minor) -> major.toInt() to minor.toInt() }

    /**
     * [command] with no `VIRTUAL_ENV`: `by init` reads the python version from the project's
     * environment, and a new project has none. The one `VIRTUAL_ENV` would name is `by`'s own,
     * activated with it ([ByLaunch.env]), or whichever the IDE was launched from: measured, a `by`
     * in a venv on Python 3.14 wrote `requires-python = ">=3.14"` for every new project.
     */
    private fun withoutEnvironment(command: GeneralCommandLine): GeneralCommandLine {
        command.withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.NONE)
        for ((key, value) in EnvironmentUtil.getEnvironmentMap()) command.environment.putIfAbsent(key, value)
        command.environment.remove(VIRTUAL_ENV)
        return command
    }

    private const val VIRTUAL_ENV = "VIRTUAL_ENV"

    /** The files under [root]'s `src`, where `by init` writes a project's packages. */
    private fun sources(root: Path): Set<Path> {
        val src = root.resolve("src")
        if (!Files.isDirectory(src)) return emptySet()
        return Files.walk(src).use { paths -> paths.filter { it.isRegularFile() }.toList().toSet() }
    }

    private fun execute(command: GeneralCommandLine): ProcessOutput =
        if (ApplicationManager.getApplication().isDispatchThread) {
            runWithModalProgressBlocking(ModalTaskOwner.guess(), BasedPythonBundle.message("wizard.byInit.progress")) {
                runCapturing(command)
            }
        } else {
            ByCli.execute(command, timeoutMs = null)
        }
}
