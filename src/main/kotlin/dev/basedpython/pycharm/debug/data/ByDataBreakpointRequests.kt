package dev.basedpython.pycharm.debug.data

import com.intellij.openapi.diagnostic.Logger
import com.jetbrains.dap.protocol.DataBreakpoint
import com.jetbrains.dap.protocol.DataBreakpointAccessType
import com.jetbrains.dap.protocol.DataBreakpointInfoArguments
import com.jetbrains.dap.protocol.DapServer
import com.jetbrains.dap.protocol.FrameId
import com.jetbrains.dap.protocol.ScopesArguments
import com.jetbrains.dap.protocol.SetDataBreakpointsArguments
import com.jetbrains.dap.protocol.VariablesArguments
import com.jetbrains.dap.protocol.VariablesReference
import dev.basedpython.pycharm.debug.ByDapRequests
import dev.basedpython.pycharm.util.BasedPythonBundle
import kotlinx.coroutines.CancellationException

/**
 * DAP's two data breakpoint requests, as bpd answers them.
 *
 * A place bpd cannot watch is an answer, not an error: `dataId: null` with the reason as the
 * `description`, which DAP says is what a client shows. A request bpd refuses whole — one that asks
 * about an address, or sends a `hitCondition` — is an error, whose sentence is shown the same way.
 * Null for a failure that is neither, which is logged.
 */
internal object ByDataBreakpointRequests {

    private val LOG = Logger.getInstance(ByDataBreakpointRequests::class.java)

    sealed interface Watchable {
        /** bpd's name for the place ([dataId]), and what it says the place is: `` `count` in module `prog` ``. */
        data class Place(val dataId: String, val description: String) : Watchable

        data class Refused(val reason: String) : Watchable
    }

    /** One data breakpoint as `setDataBreakpoints` sends it. */
    data class Wanted(val dataId: String, val condition: String?)

    /** bpd's verdict on one: its [id], whether it is watching, and what it says. */
    data class Verdict(val id: Int?, val verified: Boolean, val message: String?)

    sealed interface Set {
        data class Verdicts(val verdicts: List<Verdict>) : Set

        data class Refused(val reason: String) : Set
    }

    /** What to ask about: a variable by where it was listed, or an expression read in a frame. */
    sealed interface Target {
        /** A scope's name and the names opened down from it to the variable, the last of which is its own. */
        data class Listed(val path: List<String>) : Target

        data class Expression(val text: String) : Target
    }

    /**
     * Where [target], in [frame], is stored.
     *
     * A listed variable is asked about by its container, DAP's own way to name one, since bpd gives a
     * scope's variables no `evaluateName`. The platform's variables keep their container's
     * reference to themselves, so the container is found again: the frame's scopes, then each name
     * down the path, as the Variables view opened them — at the same stop, so to the same values.
     */
    suspend fun info(server: DapServer, frame: FrameId, target: Target): Watchable? = try {
        val arguments = when (target) {
            is Target.Expression -> DataBreakpointInfoArguments(variablesReference = null, name = target.text, frameId = frame)
            is Target.Listed -> {
                val container = containerOf(server, frame, target.path)
                    ?: return Watchable.Refused(BasedPythonBundle.message("debug.breakpoint.data.gone", target.path.last()))
                DataBreakpointInfoArguments(variablesReference = container, name = target.path.last(), frameId = null)
            }
        }
        val answer = server.dataBreakpointInfo(arguments)
        answer.dataId?.let { Watchable.Place(it, answer.description) } ?: Watchable.Refused(answer.description)
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        ByDapRequests.refusalOf(e)?.let(Watchable::Refused) ?: null.also { LOG.warn("dataBreakpointInfo failed", e) }
    }

    /** The reference of the container the last of [path] is listed in; null when one step is no longer there. */
    private suspend fun containerOf(server: DapServer, frame: FrameId, path: List<String>): VariablesReference? {
        val scope = server.scopes(ScopesArguments(frame)).scopes.firstOrNull { it.name == path.first() } ?: return null
        var container = scope.variablesReference
        for (name in path.drop(1).dropLast(1)) {
            val step = server.variables(VariablesArguments(container)).variables.firstOrNull { it.name == name } ?: return null
            if (step.variablesReference.id == 0) return null
            container = step.variablesReference
        }
        return container
    }

    /**
     * Replaces the data breakpoints with [wanted], one verdict for each in the same order.
     *
     * Each watches for a write, the one access bpd offers. No `hitCondition`: bpd refuses the whole
     * request for one, and the breakpoint's pass count is the IDE's own.
     */
    suspend fun set(server: DapServer, wanted: List<Wanted>): Set? {
        val breakpoints = wanted.map { DataBreakpoint(dataId = it.dataId, accessType = DataBreakpointAccessType.Write, condition = it.condition) }
        val answer = try {
            server.setDataBreakpoints(SetDataBreakpointsArguments(breakpoints))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return ByDapRequests.refusalOf(e)?.let(Set::Refused) ?: null.also { LOG.warn("setDataBreakpoints failed", e) }
        }
        return Set.Verdicts(answer.breakpoints.map { Verdict(it.id?.id, it.verified, it.message) })
    }
}
