package dev.basedpython.pycharm.debug.attach

import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.ExecutionResult
import com.intellij.execution.Executor
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ProgramRunner
import com.intellij.openapi.util.NlsSafe
import dev.basedpython.pycharm.BasedPythonIcons
import java.io.OutputStream
import java.nio.file.Path
import javax.swing.Icon

/**
 * A running python process for bpd to attach to: its [pid], and the `bpd` to attach with, chosen
 * when the user picked the process ([ByAttachDebuggerProvider]).
 *
 * The source map of a basedpython program is not here: bpd finds the one the program runs with
 * itself, inside the process (bpd 6cbd61f), and refuses the attach, giving the program back as it
 * was, when it cannot use it.
 */
internal data class ByAttachTarget(
    val pid: Int,
    val bpd: Path,
    /** What the session's tab is called: the process's own command, as the attach dialog showed it. */
    val title: @NlsSafe String,
)

/**
 * What *Attach to Process* starts a bpd session on. A [RunProfile] rather than a run configuration:
 * there is nothing to edit or keep, and the process it names will be gone by the next IDE start.
 *
 * The platform's DAP runner takes it like any other profile this plugin's
 * [dev.basedpython.pycharm.debug.ByDapLaunchArgumentsProvider] answers for, with an `attach` naming
 * [ByAttachTarget.pid], and [dev.basedpython.pycharm.debug.ByDebugAdapterDescriptor] starts `bpd
 * dap` for it on its own, with no `by run` behind it.
 */
internal class ByAttachProfile(val target: ByAttachTarget) : RunProfile {
    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState = ByAttachState(environment)
    override fun getName(): @NlsSafe String = target.title
    override fun getIcon(): Icon = BasedPythonIcons.Logo
}

/**
 * The console an attached session's output and this plugin's reports go to, over a process that
 * detaches by default ([ByAttachedProcess]).
 */
private class ByAttachState(private val environment: ExecutionEnvironment) : RunProfileState {
    override fun execute(executor: Executor, runner: ProgramRunner<*>): ExecutionResult {
        val process = ByAttachedProcess()
        val console = TextConsoleBuilderFactory.getInstance().createBuilder(environment.project).console
        console.attachToProcess(process)
        return DefaultExecutionResult(console, process)
    }
}

/**
 * The process of an attached session, which is not the program: the program was running before the
 * session and goes on after it.
 *
 * It detaches by default, so Stop gives the program back. Without one of its own the session's
 * process would be the platform's DAP handler, which does not detach by default: its Stop is a
 * destroy, which asks the adapter to `terminate` the debuggee, and bpd answers that for an attached
 * program by ending it. With this, Stop ends the session, and the platform's `disconnect` for a
 * session it started with `attach` leaves `terminateDebuggee` unsaid, which bpd reads as giving
 * the program back. Ended by the session when the session ends on its own — the program exited,
 * or bpd refused the attach ([ended]).
 */
internal class ByAttachedProcess : ProcessHandler() {
    override fun destroyProcessImpl() = notifyProcessTerminated(0)
    override fun detachProcessImpl() = notifyProcessDetached()
    override fun detachIsDefault(): Boolean = true
    override fun getProcessInput(): OutputStream? = null

    /** The session has ended: what this stands for is over, however it ended. */
    fun ended() {
        if (!isProcessTerminated && !isProcessTerminating) detachProcess()
    }
}
