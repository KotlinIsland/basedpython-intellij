package dev.basedpython.pycharm.debug.attach

import com.intellij.execution.ExecutionException
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.process.ProcessInfo
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.UserDataHolder
import com.intellij.xdebugger.attach.LocalAttachHost
import com.intellij.xdebugger.attach.XAttachDebugger
import com.intellij.xdebugger.attach.XAttachDebuggerProvider
import com.intellij.xdebugger.attach.XAttachHost
import dev.basedpython.pycharm.debug.bpd.ByBpdExecutable
import dev.basedpython.pycharm.lsp.BasedPythonBinaries
import dev.basedpython.pycharm.util.BasedPythonBundle
import java.nio.file.Path

/**
 * *Run | Attach to Process* for bpd: every local CPython 3.14 or newer ([ByAttachablePython]), a
 * basedpython program under `by run` or a plain python one, attached to through PEP 768 by `bpd
 * dap` started on its own ([ByAttachProfile]).
 *
 * Offered whatever the project's debugger setting says: that setting picks what drives a `.by`
 * run, and this is not one. PyCharm's own attach, debugpy's or pydevd's, is offered beside it for
 * the same process, under its own group.
 *
 * Only for this machine's processes: bpd attaches from the machine the program runs on, and the
 * `bpd dap` this starts runs here.
 */
internal class ByAttachDebuggerProvider : XAttachDebuggerProvider {

    override fun isAttachHostApplicable(attachHost: XAttachHost): Boolean = attachHost is LocalAttachHost

    override fun getAvailableDebuggers(
        project: Project,
        attachHost: XAttachHost,
        processInfo: ProcessInfo,
        contextHolder: UserDataHolder,
    ): List<XAttachDebugger> {
        val located = ByProcessBinary.of(processInfo) ?: return emptyList()
        if (!ByAttachablePython.getInstance().canAttach(located.binary)) return emptyList()
        // the project's environment and the bundled `bpd` are the same for every process of a listing
        val ofProject = contextHolder.getUserData(OF_PROJECT) ?: ofProject(project).also { contextHolder.putUserData(OF_PROJECT, it) }
        val places = listOfNotNull(located.launchedAs?.parent, located.binary.parent, ofProject.venvBin)
        val bpd = ByBpdExecutable.forAttach(places, ofProject.found) ?: return emptyList()
        return listOf(ByAttachDebugger(bpd))
    }

    /**
     * Where the project keeps a `bpd`: its venv's `bin`, whatever runs `by` there — uv's `by` included,
     * which has nothing beside it — and the `bpd`s found beside its `by`, bundled and on `PATH`.
     */
    internal data class OfProject(val venvBin: Path?, val found: ByBpdExecutable.Found)

    companion object {
        /** What one listing found of the project, kept on the listing's holder; a test puts its own there. */
        internal val OF_PROJECT = Key.create<OfProject>("basedpython.attach.project")

        private fun ofProject(project: Project): OfProject {
            val launch = BasedPythonBinaries.launchBy(project)
            val bin = if (SystemInfo.isWindows) "Scripts" else "bin"
            return OfProject(launch?.venvRoot?.resolve(bin), ByBpdExecutable.find(launch))
        }
    }
}

/** Attaches bpd at [bpd] to the process the user picked. */
internal class ByAttachDebugger(val bpd: Path) : XAttachDebugger {

    override fun getDebuggerDisplayName(): @NlsSafe String = BasedPythonBundle.message("debug.attach.debugger")

    override fun getDebuggerSelectedTitle(): @NlsSafe String = BasedPythonBundle.message("debug.attach.debugger")

    @Throws(ExecutionException::class)
    override fun attachDebugSession(project: Project, attachHost: XAttachHost, processInfo: ProcessInfo) {
        val title = BasedPythonBundle.message("debug.attach.sessionName", processInfo.executableDisplayName, processInfo.pid.toString())
        val profile = ByAttachProfile(ByAttachTarget(processInfo.pid, bpd, title))
        val environment = ExecutionEnvironmentBuilder.create(project, DefaultDebugExecutor.getDebugExecutorInstance(), profile).build()
        environment.runner.execute(environment)
    }
}
