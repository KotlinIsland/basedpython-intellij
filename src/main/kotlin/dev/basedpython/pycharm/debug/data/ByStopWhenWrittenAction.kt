package dev.basedpython.pycharm.debug.data

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.platform.dap.xdebugger.AbstractDapXValue
import com.intellij.platform.dap.xdebugger.DefaultDapXStackFrame
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.impl.ui.tree.actions.XDebuggerTreeBackendOnlyActionBase
import dev.basedpython.pycharm.debug.ByBpdProse
import dev.basedpython.pycharm.debug.ByDapXDebugProcess
import dev.basedpython.pycharm.debug.ByDapXValue
import dev.basedpython.pycharm.debug.bpd.ByDebugBackend
import dev.basedpython.pycharm.util.BasedPythonBundle

/**
 * *Stop When Written*, on a variable in the Variables view of a bpd session: a data breakpoint on
 * where the value is stored ([ByDataBreakpointHandler.watch]), which stops the program at the next
 * write to it from anywhere — a global, an attribute, a dict entry.
 *
 * Offered for every variable, and bpd decides: what can be watched is a key of a
 * dict, which a local in an optimised frame is not, and bpd's reason is shown when it says no.
 */
class ByStopWhenWrittenAction : DumbAwareAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val session = session(e)
        val process = session?.debugProcess as? ByDapXDebugProcess
        e.presentation.isVisible = process?.backend == ByDebugBackend.BPD
        e.presentation.isEnabled = e.presentation.isVisible && session?.isSuspended == true && target(e) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val session = session(e) ?: return
        val process = session.debugProcess as? ByDapXDebugProcess ?: return
        val target = target(e) ?: return
        val frame = (session.currentStackFrame as? DefaultDapXStackFrame)?.frame ?: return
        process.dataBreakpoints.watch(frame.id, target) { reason -> refused(session, reason) }
    }

    private fun refused(session: XDebugSession, reason: String) {
        NotificationGroupManager.getInstance().getNotificationGroup("basedpython")
            .createNotification(BasedPythonBundle.message("debug.breakpoint.data.refused"), ByBpdProse.html(reason), NotificationType.WARNING)
            .notify(session.project)
    }

    /** A variable by where it was listed; a watch or an evaluation's result by its expression. */
    private fun target(e: AnActionEvent): ByDataBreakpointRequests.Target? {
        val value = XDebuggerTreeBackendOnlyActionBase.getSelectedValue(e.dataContext) as? AbstractDapXValue ?: return null
        (value as? ByDapXValue)?.path?.let { return ByDataBreakpointRequests.Target.Listed(it) }
        return value.variable.evaluateName?.takeIf { it.isNotBlank() }?.let(ByDataBreakpointRequests.Target::Expression)
    }

    private fun session(e: AnActionEvent): XDebugSession? =
        e.project?.let { XDebuggerManager.getInstance(it).currentSession }
}
