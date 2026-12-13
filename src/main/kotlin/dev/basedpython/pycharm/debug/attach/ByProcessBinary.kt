package dev.basedpython.pycharm.debug.attach

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.execution.process.ProcessInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.util.system.OS
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Which binary a running process is, and the path it was started by.
 *
 * Not the platform's `executableCannonicalPath` alone: that is the command line's first word made
 * absolute against the IDE's own directory, so a program started as `.venv/bin/python raiser.py`
 * from its project came back as a path under the IDE's working directory that does not exist, and
 * was offered nothing (measured in IDEA 263.9005.22 on macOS; the JDK's `ProcessHandle` has the same
 * first word). A path started by that is not absolute is resolved against the process's own working
 * directory, and the binary is the one the OS has mapped: Linux's `/proc/<pid>/exe` and `cwd`, and
 * on macOS `lsof`'s, about 75 ms a process, asked only for a process named like a python.
 */
internal object ByProcessBinary {

    private val LOG = Logger.getInstance(ByProcessBinary::class.java)

    private const val TIMEOUT_MS = 5_000

    /**
     * @property binary the interpreter itself, symlinks resolved: what is measured
     * @property launchedAs the path the process was started by when it names one — a venv's
     *   `bin/python`, which is a link to the interpreter the venv was made from — and null when it was
     *   started by a bare name, looked up on a `PATH` only the process knew
     */
    data class Located(val binary: Path, val launchedAs: Path?)

    fun of(info: ProcessInfo): Located? {
        val first = pathOrNull(info.commandLine.substringBefore(' ')) ?: return null
        val platform = info.executableCannonicalPath.orElse(null)?.let(::pathOrNull)
        if (first.isAbsolute) return (platform ?: first).let { Located(it, first) }
        if (!ByAttachablePython.namedLikePython(first)) return null
        if (ApplicationManager.getApplication()?.isDispatchThread == true) return null
        val (cwd, binary) = askTheOs(info.pid) ?: return if (OS.CURRENT == OS.Windows && platform != null) Located(platform, null) else null
        val launchedAs = if (first.nameCount > 1) cwd?.resolve(first)?.normalize() else null
        return Located(binary, launchedAs)
    }

    /** The process's working directory, and the binary the OS has mapped for it. */
    private fun askTheOs(pid: Int): Pair<Path?, Path>? = when (OS.CURRENT) {
        OS.Linux -> try {
            Files.readSymbolicLink(File("/proc/$pid/cwd").toPath()) to Files.readSymbolicLink(File("/proc/$pid/exe").toPath())
        } catch (_: IOException) {
            null
        }
        OS.macOS -> lsof(pid)
        else -> null
    }

    /**
     * `lsof -a -p <pid> -d cwd,txt -Fn`: a field per line, `f` naming the descriptor and `n` its
     * path. The first `txt` is the executable; the rest are its loader and libraries.
     */
    private fun lsof(pid: Int): Pair<Path?, Path>? {
        val output = try {
            CapturingProcessHandler(GeneralCommandLine("lsof", "-a", "-p", pid.toString(), "-d", "cwd,txt", "-Fn"))
                .runProcess(TIMEOUT_MS, true)
        } catch (e: com.intellij.execution.ExecutionException) {
            LOG.debug("could not ask lsof about $pid", e)
            return null
        }
        if (output.isTimeout) return null
        return readLsof(output.stdout)
    }

    /** What [lsof] printed, read. */
    fun readLsof(printed: String): Pair<Path?, Path>? {
        var descriptor: String? = null
        var cwd: Path? = null
        var binary: Path? = null
        for (line in printed.lineSequence()) {
            when {
                line.startsWith("f") -> descriptor = line.substring(1)
                line.startsWith("n") && descriptor == "cwd" -> cwd = pathOrNull(line.substring(1))
                line.startsWith("n") && descriptor == "txt" && binary == null -> binary = pathOrNull(line.substring(1))
            }
        }
        return binary?.let { cwd to it }
    }

    /**
     * A path of the IDE's own machine, as its OS names it: a process of [com.intellij.xdebugger.attach.LocalAttachHost]
     * is one, and so is everything the OS says of it. A [File]'s, since it is never a path in another
     * environment that the platform's file systems would have to route.
     */
    private fun pathOrNull(text: String): Path? = try {
        if (text.isEmpty()) null else File(text).toPath()
    } catch (_: java.nio.file.InvalidPathException) {
        null
    }
}
