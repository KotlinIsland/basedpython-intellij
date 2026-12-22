package dev.basedpython.pycharm.debug.bpd

import com.google.gson.JsonObject
import java.nio.file.Path

/**
 * `bpd` as `by run`'s launcher itself, where [ByBpdWrapper]'s shell script cannot be one.
 *
 * `by run --launcher` takes a path and nothing else, and on Windows starts it with `CreateProcess`,
 * which runs an executable and never a script. So there the launcher is `bpd.exe`, told what to do
 * by [ENV]: it writes what `by run` handed it and where it listens to the record, as the wrapper and
 * `bpd` between them do, and [ByBpdRecord] reads either. It applies the wrapper's order for which
 * `bpd` serves the session, since it is told the interpreter as the wrapper is.
 *
 * Only on Windows, though `bpd` can be the launcher everywhere: the script works with every `bpd`,
 * and this needs one newer than 0.0.1a8.
 */
internal object ByBpdLauncher {

    /** What `bpd` reads to be a launcher. It keeps it from the program it starts. */
    const val ENV: String = "BPD_AS_LAUNCHER"

    /**
     * The `bpd` to name as the launcher: the plugin's own first, being the one known to be able to,
     * whichever is to serve the session. Null when the IDE found none.
     */
    fun executable(found: ByBpdExecutable.Found): Path? = found.fallback ?: found.besideBy

    /**
     * [ENV]'s value. [besideBy] serves the session when there is one; without it `bpd` looks beside
     * the interpreter `by run` chose, and then serves it itself.
     */
    fun setup(record: Path, port: Int, besideBy: Path?): String = JsonObject().apply {
        addProperty("record", record.toString())
        addProperty("port", port)
        besideBy?.let { addProperty("bpd", it.toString()) }
    }.toString()

    /**
     * Whether [said], what a run that ended before it recorded anything wrote, is a `bpd` from before
     * this: it reads the interpreter it is handed as one of its own commands.
     */
    fun isTooOld(said: String): Boolean = "unrecognized subcommand" in said && "Usage: bpd" in said
}
