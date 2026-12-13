package dev.basedpython.pycharm.debug.attach

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Which local interpreters bpd can attach to: CPython 3.14 or newer, the first with PEP 768's
 * `sys.remote_exec`, which is how bpd gets into a running program.
 *
 * Measured by running the interpreter, never guessed from its name: a venv's `python3`, a framework
 * build's `Python`, and uv's `python3.14` all say nothing reliable about the version in theirs. Each
 * binary is asked once per change to it ([Measured.stamp]), since the attach dialog asks again for
 * every process on every refresh and most of a machine's pythons are the same few binaries.
 *
 * The verdict is the interpreter's version alone. Whatever else stops an attach — no entitlement to
 * debug another process on macOS, a free-threaded build, a basedpython program whose source map
 * bpd cannot read — is bpd's to say, and it says it when the attach is refused, which the platform
 * shows.
 */
@Service(Service.Level.APP)
internal class ByAttachablePython {

    private data class Measured(val stamp: Stamp, val attachable: Boolean)

    /** What a binary was when it was measured: replacing it (a `uv python upgrade`) asks again. */
    private data class Stamp(val modified: Long, val size: Long)

    private val measured = ConcurrentHashMap<Path, Measured>()

    /**
     * Whether the interpreter at [executable], the canonical path of a running process's binary, is
     * one bpd can attach to. False for a binary that is not named like a python, without running it.
     *
     * Runs [executable] the first time, which takes some tens of milliseconds. The attach dialog asks
     * from a background coroutine; asked on the EDT this answers from what is already measured and
     * measures nothing.
     */
    fun canAttach(executable: Path): Boolean {
        if (!namedLikePython(executable)) return false
        val stamp = stampOf(executable) ?: return false
        measured[executable]?.takeIf { it.stamp == stamp }?.let { return it.attachable }
        if (ApplicationManager.getApplication()?.isDispatchThread == true) return false
        val attachable = measure(executable)
        measured[executable] = Measured(stamp, attachable)
        return attachable
    }

    private fun stampOf(executable: Path): Stamp? = try {
        Stamp(Files.getLastModifiedTime(executable).toMillis(), Files.size(executable))
    } catch (_: java.io.IOException) {
        null
    }

    companion object {
        private val LOG = Logger.getInstance(ByAttachablePython::class.java)

        fun getInstance(): ByAttachablePython = service()

        /** The oldest interpreter with PEP 768. */
        private const val MAJOR = 3
        private const val MINOR = 14

        private const val TIMEOUT_MS = 5_000

        /**
         * `python`, `python3`, `python3.14`, a free-threaded `python3.14t`, Windows' `pythonw.exe`,
         * and a macOS framework build's `Python` (`Python.app/Contents/MacOS/Python`).
         */
        private val PYTHON_NAME = Regex("""pythonw?(\d+(\.\d+)?t?)?(\.exe)?""", RegexOption.IGNORE_CASE)

        /**
         * `-I -S` so nothing of the process's directory, its environment or its `site-packages` runs
         * while asking: the binary is one some other program started, and this asks only what it is.
         */
        private const val ASK = "import sys; print(sys.implementation.name, *sys.version_info[:2])"

        fun namedLikePython(executable: Path): Boolean =
            executable.fileName?.toString()?.let(PYTHON_NAME::matches) == true

        /** Whether what [ASK] printed names a CPython bpd can attach to. */
        fun attachable(printed: String): Boolean {
            val (name, major, minor) = printed.trim().split(' ').takeIf { it.size == 3 } ?: return false
            val version = (major.toIntOrNull() ?: return false) to (minor.toIntOrNull() ?: return false)
            return name == "cpython" &&
                (version.first > MAJOR || version.first == MAJOR && version.second >= MINOR)
        }

        private fun measure(executable: Path): Boolean {
            val commandLine = GeneralCommandLine(executable.toString(), "-I", "-S", "-c", ASK)
            return try {
                val output = CapturingProcessHandler(commandLine).runProcess(TIMEOUT_MS, true)
                output.exitCode == 0 && !output.isTimeout && attachable(output.stdout)
            } catch (e: com.intellij.execution.ExecutionException) {
                LOG.debug("could not ask $executable what it is", e)
                false
            }
        }
    }
}
