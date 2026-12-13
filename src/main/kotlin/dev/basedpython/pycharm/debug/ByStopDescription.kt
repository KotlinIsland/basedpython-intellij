package dev.basedpython.pycharm.debug

import com.intellij.openapi.util.NlsSafe
import com.jetbrains.dap.protocol.StopReason
import com.jetbrains.dap.protocol.StoppedEventArguments

/**
 * What a catchpoint's or a data breakpoint's stop caught, in bpd's words, for the person looking at
 * it.
 *
 * The `stopped` event is the only place bpd says it, in its `description`: the event and its
 * arguments (`catchpoint [1] caught open("data.json", "w", …) at prog.py:12, before it happened`),
 * or the key, the function that wrote it and both values (`timeout in the dict … changed by bump at
 * prog.py:7: 1 before, 5 after`). The platform shows an event's description only for an `exception`,
 * through `exceptionInfo`, and for every other reason shows the position alone — which for a
 * catchpoint is usually a library's frame (`open` from `pathlib`), and for a data breakpoint the
 * instruction after the write, with nothing saying why the program is there.
 */
internal object ByStopDescription {

    /** bpd's reason for a catchpoint's stop, which DAP does not name. */
    val CATCHPOINT: StopReason = StopReason("catchpoint")

    /** The description to show for [event], as plain text; null for a stop the platform shows itself. */
    fun of(event: StoppedEventArguments?): @NlsSafe String? {
        event ?: return null
        if (event.reason != CATCHPOINT && event.reason != StopReason.DataBreakpoint) return null
        val said = event.description?.takeIf { it.isNotBlank() } ?: event.text?.takeIf { it.isNotBlank() } ?: return null
        return ByBpdProse.plain(said)
    }
}
