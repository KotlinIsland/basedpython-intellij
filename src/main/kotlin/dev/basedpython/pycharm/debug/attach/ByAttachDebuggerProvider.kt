package dev.basedpython.pycharm.debug.attach

import com.intellij.execution.ExecutionException
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.process.ProcessInfo
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.UserDataHolder
import com.intellij.xdebugger.attach.LocalAttachHost
import com.intellij.xdebugger.attach.XAttachDebugger
import com.intellij.xdebugger.attach.XAttachDebuggerProvider
import com.intellij.xdebugger.attach.XAttachHost
import dev.basedpython.pycharm.debug.bpd.ByBpdExecutable
import dev.basedpython.pycharm.lsp.BasedPythonBinaries
import dev.basedpython.pycharm.util.BasedPythonBundle
import java.nio.file.InvalidPathException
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
        val interpreter = interpreterOf(processInfo) ?: return emptyList()
        if (!ByAttachablePython.getInstance().canAttach(interpreter)) return emptyList()
        // the project's `by` and the bundled `bpd` are the same for every process of one listing
        val found = contextHolder.getUserData(FOUND) ?: ByBpdExecutable.find(BasedPythonBinaries.launchBy(project))
            .also { contextHolder.putUserData(FOUND, it) }
        val bpd = ByBpdExecutable.forAttach(listOfNotNull(launchedAs(processInfo), interpreter), found)
            ?: return emptyList()
        return listOf(ByAttachDebugger(bpd))
    }

    companion object {
        /** The `bpd`s found for one listing, kept on the listing's holder; a test puts its own there. */
        internal val FOUND = Key.create<ByBpdExecutable.Found>("basedpython.attach.bpd")

        /** The process's binary as its symlinks resolve, which is what is measured. */
        fun interpreterOf(processInfo: ProcessInfo): Path? =
            processInfo.executableCannonicalPath.orElse(null)?.let(::pathOrNull)

        /**
         * The binary as the command line names it, when that is a path: a venv's `bin/python`, where
         * the canonical path is the interpreter the venv was made from.
         */
        private fun launchedAs(processInfo: ProcessInfo): Path? {
            val first = processInfo.commandLine.substringBefore(' ')
            return pathOrNull(first)?.takeIf { it.isAbsolute && ByAttachablePython.namedLikePython(it) }
        }

        private fun pathOrNull(text: String): Path? = try {
            Path.of(text)
        } catch (_: InvalidPathException) {
            null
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
