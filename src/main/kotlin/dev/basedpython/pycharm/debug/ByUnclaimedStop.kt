package dev.basedpython.pycharm.debug

import com.intellij.platform.dap.DapThreadState
import com.intellij.platform.dap.xdebugger.DapXSuspendContext
import com.intellij.xdebugger.breakpoints.XBreakpoint
import com.jetbrains.dap.protocol.StopReason

/**
 * An exception stop no enabled breakpoint claims, which is shown rather than let go.
 *
 * bpd stops with DAP's `exception` reason for more than *Any exception*'s filters: for a class rule
 * (`exceptionClasses`), and for a breakpoint's or a catchpoint's condition that raised. None names a
 * breakpoint, and the platform puts every exception stop on *Any exception*, the exception type's
 * default breakpoint (`findExceptionBreakpointOrDefault`). With that unticked, the platform skips
 * the stop as a disabled breakpoint's and resumes the program: a `KeyError` a `LookupError` rule
 * caught went by unseen. bpd made the stop because something the user set asked for it, so it is
 * shown as a pause, at the line it was made on.
 *
 * And a catchpoint's stop, which names no breakpoint at all: bpd numbers catchpoints apart from
 * breakpoints, and says which caught the event only in its description. The platform reads a stop
 * that names none as a hit of the line breakpoints on the line it is on — none, mostly, which is a
 * pause; but a line breakpoint there would be said to have fired, and one disabled there would let
 * the catch go. bpd made the stop for a catchpoint; it is shown as a pause.
 *
 * Only these: a line breakpoint's stop on a breakpoint the user has just disabled is
 * the platform's to let go, as it always has.
 */
internal object ByUnclaimedStop {

    fun isShown(context: DapXSuspendContext): Boolean {
        val paused = context.activeThread?.state as? DapThreadState.Paused ?: return false
        return isShown(paused.rawEvent?.reason, paused.hitBreakpoints.map { it.ideBreakpoint })
    }

    /** Whether a stop for [reason] whose hits are [hits] is one only this shows. */
    fun isShown(reason: StopReason?, hits: List<XBreakpoint<*>?>): Boolean = when (reason) {
        StopReason.Exception -> hits.isNotEmpty() && hits.none { it?.isEnabled == true }
        ByStopDescription.CATCHPOINT -> true
        else -> false
    }
}
