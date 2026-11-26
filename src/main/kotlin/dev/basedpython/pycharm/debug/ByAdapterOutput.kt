package dev.basedpython.pycharm.debug

import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessOutputType
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ConsoleViewContentType

/**
 * Which of the console's registers a DAP `output` event belongs in, or that it belongs in none.
 *
 * A console has three ways of saying something and they are not interchangeable — ordinary text
 * scrolls past, and something a person has to see must not scroll past with it.
 */
internal enum class ByOutputRegister {
    /** The program's own stdout. What the console is mostly for. */
    NORMAL,

    /** The debugger talking about itself: what it attached to, what it is about to do. */
    SYSTEM,

    /** Text a person has to see even with the console collapsed — stderr, and DAP's `important`. */
    PROMINENT,

    /** Not for a person at all. */
    HIDDEN,
}

/**
 * What to do with one `output` event from a debug adapter.
 *
 * Whether the events reach the console at all is
 * [dev.basedpython.pycharm.debug.bpd.ByDebugBackend.ownsDebuggeeOutput] — under debugpy they are a
 * second copy of text the run console already has. This is the other half: given that they are
 * ours, where each one goes.
 *
 * The platform's `DapXDebugProcess` answers this in three lines — `console` is system output,
 * `stderr` is error output, everything else is stdout — and that is wrong in both directions for
 * the backends here. `telemetry` is defined by DAP as data for the client rather than text for a
 * person, and printing it puts adapter bookkeeping in front of the user. `important` is defined as
 * the thing a user should see *even if the console is collapsed*, and bpd uses it for exactly that:
 * a blind spot in subprocess tracking, a refused code replacement, a reminder that recording is on
 * and costing four times a bare run. Filed as ordinary stdout, each of those scrolls past under the
 * program's own output, which is the failure bpd's own comment on the category warns about.
 *
 * @see ByOutputRegister
 */
internal object ByAdapterOutput {

    /**
     * The register [category] belongs in, spelled as DAP spells the category.
     *
     * A `null` category is `console` rather than `stdout`: DAP says the field is optional and names
     * `console` as its default, and an adapter that omits it is talking rather than relaying.
     *
     * An unrecognised category is shown as ordinary output rather than dropped. DAP lets an adapter
     * invent categories, so meeting one means the vocabulary grew — and text of unknown importance
     * is still text somebody wrote to be read. Silence is the one answer that cannot be recovered
     * from.
     */
    fun registerFor(category: String?): ByOutputRegister = when (category) {
        null, CONSOLE -> ByOutputRegister.SYSTEM
        STDOUT -> ByOutputRegister.NORMAL
        STDERR, IMPORTANT -> ByOutputRegister.PROMINENT
        TELEMETRY -> ByOutputRegister.HIDDEN
        else -> ByOutputRegister.NORMAL
    }

    /**
     * The stream of the program's that an event in [category] relays, or null for the adapter's own
     * remarks. Only `stdout` and `stderr` are the program's: DAP's other categories, and any it does
     * not name, are the adapter talking.
     */
    fun programStream(category: String?): ProcessOutputType? = when (category) {
        STDOUT -> ProcessOutputType.STDOUT
        STDERR -> ProcessOutputType.STDERR
        else -> null
    }

    /**
     * Puts one event's [text] where it belongs: the program's own output on [run], the process the
     * run configuration started, as that process's own stdout or stderr; the adapter's remarks on
     * [console], in their [register][registerFor].
     *
     * On the process because that is where a plain run's output is, and everything that reads a
     * run's output listens there rather than to the console: the test console's
     * `OutputToGeneralTestEventsConverter`, which builds the results tree from pytest's and Django's
     * service messages and prints the rest, so a debug run's tests were never in the tree and their
     * service messages printed raw; `ByManageRuns`, which reads what a server says; the console
     * itself, which is attached to the process and so prints the text once, with its ANSI colours
     * decoded as a plain run's are. Under bpd a program's output reaches the IDE only as these
     * events, so this makes a debug run's output what a plain run's is to everything downstream.
     *
     * A session with no process of the IDE's — a child bpd took up, which the platform starts with
     * none — prints the program's output on [console] too, as ordinary or prominent output.
     */
    fun deliver(category: String?, text: String, run: ProcessHandler?, console: ConsoleView?) {
        val stream = programStream(category)
        if (stream != null && run != null) {
            run.notifyTextAvailable(text, stream)
            return
        }
        val contentType = when (registerFor(category)) {
            ByOutputRegister.NORMAL -> ConsoleViewContentType.NORMAL_OUTPUT
            ByOutputRegister.SYSTEM -> ConsoleViewContentType.SYSTEM_OUTPUT
            // The console has no register for "not an error, but do not let this scroll past", and
            // of the three it has this is the only prominent one. Being read matters more here
            // than the colour being literally true.
            ByOutputRegister.PROMINENT -> ConsoleViewContentType.ERROR_OUTPUT
            ByOutputRegister.HIDDEN -> return
        }
        console?.print(text, contentType)
    }

    const val CONSOLE: String = "console"
    const val IMPORTANT: String = "important"
    const val STDOUT: String = "stdout"
    const val STDERR: String = "stderr"
    const val TELEMETRY: String = "telemetry"
}
