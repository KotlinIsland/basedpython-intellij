package dev.basedpython.pycharm.debug.attach

import com.intellij.execution.process.ProcessInfo
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.xdebugger.attach.LocalAttachHost
import dev.basedpython.pycharm.debug.bpd.ByBpdExecutable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * Which processes *Attach to Process* offers bpd for, against real ones: an interpreter started here
 * and found in the platform's own process list, as the dialog finds it.
 *
 * The live cases run against `BASEDPYTHON_PYTHON_UNDER_TEST`, skipped when it is unset or older than
 * 3.14, which has no PEP 768.
 */
@TestApplication
@TestFixtures
class ByAttachDebuggerProviderTest {

    private val project by projectFixture()
    private val dir by tempPathFixture()

    @Test
    fun `a CPython 3_14 or newer is attachable and an older one or another implementation is not`() {
        assertTrue(ByAttachablePython.attachable("cpython 3 14\n"))
        assertTrue(ByAttachablePython.attachable("cpython 3 15"))
        assertTrue(ByAttachablePython.attachable("cpython 4 0"))
        assertFalse(ByAttachablePython.attachable("cpython 3 13"))
        assertFalse(ByAttachablePython.attachable("pypy 3 14"))
        assertFalse(ByAttachablePython.attachable(""))
        assertFalse(ByAttachablePython.attachable("Python 3.14.0"))
    }

    @Test
    fun `binaries named like a python are asked and others are not`() {
        listOf("python", "python3", "python3.14", "python3.14t", "pythonw.exe", "python.exe", "Python").forEach {
            assertTrue(ByAttachablePython.namedLikePython(Path.of("/x", it)), it)
        }
        listOf("bpd", "by", "node", "python-config", "ipython", "pythonista").forEach {
            assertFalse(ByAttachablePython.namedLikePython(Path.of("/x", it)), it)
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS, disabledReason = "the stand-in bpd is a shell script")
    fun `a running 3_14 python is offered bpd, the project's when the program has none of its own`() {
        val python = python314()
        val projectBpd = standInBpd(dir.resolve("project-bin"))
        running(python.toString(), "-c", SLEEP) { info ->
            val offered = offered(info, ByBpdExecutable.Found(besideBy = projectBpd, bundled = null, onPath = null))
            assertEquals(listOf(projectBpd), offered.map { it.bpd }, "canonical path ${info.executableCannonicalPath}")
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS, disabledReason = "a venv's interpreter is in Scripts there, and the stand-in bpd is a shell script")
    fun `a program running in a venv is offered the bpd installed in that venv`() {
        val python = python314()
        val venv = dir.resolve("venv")
        val made = ProcessBuilder(python.toString(), "-m", "venv", "--without-pip", venv.toString()).inheritIO().start()
        assertTrue(made.waitFor(60, TimeUnit.SECONDS) && made.exitValue() == 0, "python -m venv")
        val venvBpd = standInBpd(venv.resolve("bin"))
        val projectBpd = standInBpd(dir.resolve("project-bin"))
        running(venv.resolve("bin/python").toString(), "-c", SLEEP) { info ->
            val offered = offered(info, ByBpdExecutable.Found(besideBy = projectBpd, bundled = null, onPath = null))
            assertEquals(listOf(venvBpd), offered.map { it.bpd }, "command line ${info.commandLine}")
        }
    }

    /**
     * `.venv/bin/python raiser.py` from the project's directory: its command line names the venv
     * relative to a directory the process list does not give, and its binary resolves to the
     * interpreter the venv was made from. Under uv the project's `by` has no `bpd` beside it either.
     * Measured in the sandbox IDE, where this offered nothing.
     */
    @Test
    @DisabledOnOs(OS.WINDOWS, disabledReason = "a venv's interpreter is in Scripts there, and the stand-in bpd is a shell script")
    fun `a program started by a relative path is offered the bpd in the project's venv`() {
        val python = python314()
        val venv = dir.resolve("venv")
        val made = ProcessBuilder(python.toString(), "-m", "venv", "--without-pip", venv.toString()).inheritIO().start()
        assertTrue(made.waitFor(60, TimeUnit.SECONDS) && made.exitValue() == 0, "python -m venv")
        val venvBpd = standInBpd(venv.resolve("bin"))
        val started = ProcessBuilder("venv/bin/python", "-c", SLEEP).directory(dir.toFile())
        runningProcess(started) { info ->
            val offered = offered(info, ByBpdExecutable.Found(null, null, null), venvBin = venv.resolve("bin"))
            assertEquals(listOf(venvBpd), offered.map { it.bpd }, "command line ${info.commandLine}, binary ${info.executableCannonicalPath}, name ${info.executableName}")
        }
    }

    /** Started by a bare name, looked up on a `PATH` the process list does not give. */
    @Test
    @DisabledOnOs(OS.WINDOWS, disabledReason = "the stand-in bpd is a shell script")
    fun `a program started by a bare name is measured by the binary the OS has mapped`() {
        val python = python314()
        val projectBpd = standInBpd(dir.resolve("project-bin"))
        val started = ProcessBuilder(python.fileName.toString(), "-c", SLEEP).apply {
            environment()["PATH"] = python.parent.toString() + java.io.File.pathSeparator + environment()["PATH"]
        }
        runningProcess(started) { info ->
            val offered = offered(info, ByBpdExecutable.Found(besideBy = projectBpd, bundled = null, onPath = null))
            assertEquals(listOf(projectBpd), offered.map { it.bpd }, "command line ${info.commandLine}, binary ${info.executableCannonicalPath}")
        }
    }

    @Test
    fun `lsof's fields are read for the working directory and the first mapped binary`() {
        val printed = "p14289\nfcwd\nn/work/attproj\nftxt\nn/uv/bin/python3.14\nftxt\nn/usr/lib/dyld\n"
        assertEquals(Path.of("/work/attproj") to Path.of("/uv/bin/python3.14"), ByProcessBinary.readLsof(printed))
        assertEquals(null, ByProcessBinary.readLsof("p1\nfcwd\nn/work\n"))
    }

    @Test
    fun `a process that is not a python is offered nothing`() {
        val projectBpd = Path.of("/no/bpd")
        running("sleep", "60") { info ->
            assertEquals(emptyList<Path>(), offered(info, ByBpdExecutable.Found(projectBpd, null, null)).map { it.bpd })
        }
    }

    @Test
    fun `a python with no bpd anywhere is offered nothing`() {
        val python = python314()
        running(python.toString(), "-c", SLEEP) { info ->
            assertEquals(emptyList<Path>(), offered(info, ByBpdExecutable.Found(null, null, null)).map { it.bpd })
        }
    }

    @Test
    fun `an attached session's process detaches on Stop, and ends with the session`() {
        val stopped = ByAttachedProcess().apply { startNotify() }
        assertTrue(stopped.detachIsDefault(), "Stop must give the program back, not ask bpd to end it")
        val ended = ByAttachedProcess().apply { startNotify() }
        ended.ended()
        assertTrue(ended.waitFor(5_000) && ended.isProcessTerminated, "ended with its session")
        ended.ended()
    }

    private fun offered(info: ProcessInfo, found: ByBpdExecutable.Found, venvBin: Path? = null): List<ByAttachDebugger> {
        val holder = UserDataHolderBase().apply {
            putUserData(ByAttachDebuggerProvider.OF_PROJECT, ByAttachDebuggerProvider.OfProject(venvBin, found))
        }
        @Suppress("UNCHECKED_CAST")
        return ByAttachDebuggerProvider().getAvailableDebuggers(project, LocalAttachHost.INSTANCE, info, holder) as List<ByAttachDebugger>
    }

    /** Starts [command], finds it in the platform's process list as the attach dialog would, and ends it. */
    private fun running(vararg command: String, then: (ProcessInfo) -> Unit) = runningProcess(ProcessBuilder(*command), then)

    private fun runningProcess(builder: ProcessBuilder, then: (ProcessInfo) -> Unit) {
        val process = builder.start()
        try {
            val pid = process.pid().toInt()
            var info: ProcessInfo? = null
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (info == null && System.nanoTime() < deadline) {
                info = LocalAttachHost.INSTANCE.getProcessList().firstOrNull { it.pid == pid }
                if (info == null) Thread.sleep(100)
            }
            then(checkNotNull(info) { "pid $pid is not in the process list" })
        } finally {
            process.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
        }
    }

    private fun python314(): Path {
        val named = System.getenv(PYTHON)
        assumeTrue(named != null, "set $PYTHON to a python 3.14 or newer")
        val python = Path.of(named!!)
        assumeTrue(ByAttachablePython.getInstance().canAttach(python.toRealPath()), "$PYTHON is older than 3.14")
        return python
    }

    private fun standInBpd(bin: Path): Path {
        Files.createDirectories(bin)
        val bpd = bin.resolve("bpd")
        Files.writeString(bpd, "#!/bin/sh\nexit 0\n")
        bpd.toFile().setExecutable(true)
        return bpd
    }

    private companion object {
        const val PYTHON = "BASEDPYTHON_PYTHON_UNDER_TEST"
        const val SLEEP = "import time; time.sleep(60)"
    }
}
