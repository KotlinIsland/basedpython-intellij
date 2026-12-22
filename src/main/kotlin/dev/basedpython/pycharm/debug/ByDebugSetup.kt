package dev.basedpython.pycharm.debug

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.util.net.NetUtils
import dev.basedpython.pycharm.debug.bpd.ByBpdExecutable
import dev.basedpython.pycharm.debug.bpd.ByBpdLauncher
import dev.basedpython.pycharm.debug.bpd.ByBpdOnTarget
import dev.basedpython.pycharm.debug.bpd.ByBpdWrapper
import dev.basedpython.pycharm.debug.bpd.ByProcessTail
import dev.basedpython.pycharm.debug.bpd.ByDebugBackend
import dev.basedpython.pycharm.env.Executables
import dev.basedpython.pycharm.util.BasedPythonBundle
import kotlinx.coroutines.delay
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * Everything one debug session needs to agree on between the process it launches and the socket it
 * later attaches to: which port the debuggee listens on, where it writes [ByDebuggeeInfo], and the
 * directory holding the `sitecustomize.py` that does both.
 *
 * Created by `ByDapLaunchArgumentsProvider` (the first thing the DAP runner calls, and the only
 * place that knows the port early enough to put it in the `attach` arguments) and handed to
 * `ByDebugAdapterDescriptor` through [ByDebugSetups], which also owns its directory.
 */
class ByDebugSetup internal constructor(
    val port: Int,
    val bootstrapDir: Path,
    val infoFile: Path,
    /**
     * Which debugger this session is for.
     *
     * The two backends put entirely different things in [bootstrapDir] and reach the debuggee in
     * entirely different ways — one through `PYTHONPATH` and a `sitecustomize.py`, the other
     * through `by run --launcher` and a wrapper — so every later step has to know which one it is
     * looking at.
     */
    val backend: ByDebugBackend = ByDebugBackend.DEBUGPY,
    /**
     * The `bpd`s the IDE found beside `by`, bundled with the plugin and on `PATH`, when [backend]
     * is [ByDebugBackend.BPD].
     *
     * Not the one the session uses: the wrapper chooses between these and the one beside the
     * interpreter `by run` picks, which is not known until `by run` has picked it.
     */
    val bpd: ByBpdExecutable.Found? = null,
    /**
     * For a [ByDebugBackend.BPD] session on a run target: what the target is handed, and the IDE's
     * end of the connection `bpd` dials. Null for a session on this machine.
     */
    internal val onTarget: ByBpdOnTarget? = null,
    /**
     * The `bpd` that is `by run`'s launcher itself, where the wrapper cannot be ([ByBpdLauncher]).
     * Null where the wrapper is.
     */
    internal val launcher: Path? = null,
) {
    /**
     * The end of what `by run` wrote, kept from its first byte for a [ByDebugBackend.BPD] session:
     * when `by run` ends before the wrapper's record is complete, it is the only account of why.
     */
    val said: ByProcessTail = ByProcessTail()

    private val settled = AtomicBoolean(false)

    /**
     * Mark the start as decided — connected, or its failure reported — and answer whether this call
     * was the one that decided it. Two routes can see a start fail, and the user is told once.
     */
    fun settle(): Boolean = settled.compareAndSet(false, true)

    /** The script `by run --launcher` is pointed at, for a [ByDebugBackend.BPD] session without a [launcher]. */
    val wrapper: Path get() = wrapperOf(bootstrapDir)

    /** The `by run` flags and the environment that put `bpd` in front of the program, on this machine. */
    internal fun inFrontOfTheProgram(): Pair<List<String>, Map<String, String>> {
        if (launcher != null) {
            return listOf(BY_LAUNCHER_FLAG, launcher.toString()) to
                mapOf(ByBpdLauncher.ENV to ByBpdLauncher.setup(infoFile, port, bpd?.besideBy))
        }
        return listOf(BY_LAUNCHER_FLAG, wrapper.toString()) to mapOf(
            ByBpdWrapper.ENV_PORT to port.toString(),
            ByBpdWrapper.ENV_RECORD to infoFile.toString(),
            // empty rather than absent, so a variable of the same name in the IDE's own environment
            // cannot stand in for an answer the IDE did not give
            ByBpdWrapper.ENV_BPD to bpd?.besideBy?.toString().orEmpty(),
            ByBpdWrapper.ENV_BPD_FALLBACK to bpd?.fallback?.toString().orEmpty(),
        )
    }

    /** Remove [bootstrapDir] and everything the session wrote into it. */
    fun delete() {
        onTarget?.close()
        if (!FileUtil.delete(bootstrapDir.toFile())) LOG.info("could not delete the debug session's directory $bootstrapDir")
    }

    companion object {
        private val LOG = Logger.getInstance(ByDebugSetup::class.java)

        const val ENV_PORT: String = "BASEDPYTHON_DEBUG_PORT"
        const val ENV_INFO_OUT: String = "BASEDPYTHON_DEBUG_INFO_OUT"

        private const val BY_LAUNCHER_FLAG = "--launcher"

        private const val BOOTSTRAP_RESOURCE = "/debug/sitecustomize.py"

        /** What every session's directory name starts with, before its random part. */
        internal const val SESSION_DIR_PREFIX = "basedpython-debug-"

        /**
         * Allocates a port and unpacks the bootstrap into a fresh temp directory.
         *
         * The bootstrap has to be a real file on disk rather than a `-c` preamble or a `-X`
         * option because `by run` builds the interpreter command line itself: the only thing the
         * IDE controls is the environment, and `PYTHONPATH` plus a `sitecustomize.py` is the one
         * hook that reaches an interpreter you did not launch.
         */
        /**
         * Prepare a `bpd` session: a wrapper script, a port, and a file for the two of them to
         * meet in.
         *
         * `bpd` cannot be handed the program from outside. `by run` transpiles into a temp
         * directory, writes `_by_sourcemap.py` beside the generated python, and deletes the tree
         * when the program ends — so the map lives exactly as long as the program, and the only
         * way for a debugger to be in the picture is to *be* the process `by run` starts. See
         * [ByBpdWrapper].
         */
        @Throws(ExecutionException::class)
        fun forBpd(
            bpd: ByBpdExecutable.Found,
            osName: String = System.getProperty("os.name").orEmpty(),
        ): ByDebugSetup {
            if (!ByBpdWrapper.isSupported(osName)) {
                val launcher = ByBpdLauncher.executable(bpd)
                    ?: throw ExecutionException(BasedPythonBundle.message("debug.bpd.error.noLauncher"))
                val dir = tempDir()
                return ByDebugSetup(
                    port = freePort(),
                    bootstrapDir = dir,
                    infoFile = dir.resolve("bpd-record"),
                    backend = ByDebugBackend.BPD,
                    bpd = bpd,
                    launcher = launcher,
                )
            }
            val dir = tempDir()
            val wrapper = dir.resolve("bpd-python")
            try {
                Files.writeString(wrapper, ByBpdWrapper.script())
            } catch (e: IOException) {
                throw ExecutionException(
                    BasedPythonBundle.message("debug.error.bootstrapFailed", e.message ?: ""),
                    e,
                )
            }
            if (!Executables.makeExecutable(wrapper)) {
                throw ExecutionException(
                    BasedPythonBundle.message("debug.bpd.error.wrapperNotExecutable", wrapper.toString()),
                )
            }
            return ByDebugSetup(
                port = freePort(),
                bootstrapDir = dir,
                infoFile = dir.resolve("bpd-record"),
                backend = ByDebugBackend.BPD,
                bpd = bpd,
            )
        }

        /**
         * Prepare a `bpd` session on a run target: the wrapper and a record directory to hand the
         * target, and a loopback listener for `bpd dap --connect` to dial — see [ByBpdOnTarget].
         * The `bpd` is the target's, so nothing of this machine's is looked for.
         */
        @Throws(ExecutionException::class)
        fun forBpdOnTarget(): ByDebugSetup {
            val dir = tempDir()
            val onTarget = ByBpdOnTarget.create(dir)
            return ByDebugSetup(
                port = onTarget.server.localPort,
                bootstrapDir = dir,
                infoFile = onTarget.recordDir.resolve("bpd-record"),
                backend = ByDebugBackend.BPD,
                onTarget = onTarget,
            )
        }

        /** The wrapper `by run` is pointed at, which only a bpd session has. */
        private fun wrapperOf(dir: Path): Path = dir.resolve("bpd-python")

        /**
         * A directory no other session has ever had, and no other session will be given.
         *
         * `FileUtil.createTempDirectory` names a directory after the first free one of
         * `basedpython-debug`, `basedpython-debug1`, … — so the name of a session whose program has
         * ended, and whose directory was deleted, is the next session's. Anything the ended session
         * left running that still reaches its directory *by path* then reaches the newer session's:
         * the wrapper writes its record with `>` by path, and the JVM-exit deletion `deleteOnExit`
         * registered removes whatever holds the name when the IDE exits. A random name, created
         * atomically, belongs to one session; what outlives the session writes into nothing.
         *
         * Nothing is registered for JVM exit: [ByDebugSetups] deletes the directory when the
         * program ends, and whatever is left when the project closes.
         */
        @Throws(ExecutionException::class)
        private fun tempDir(): Path = try {
            Files.createTempDirectory(Path.of(FileUtil.getTempDirectory()), SESSION_DIR_PREFIX)
        } catch (e: IOException) {
            throw ExecutionException(BasedPythonBundle.message("debug.error.bootstrapFailed", e.message ?: ""), e)
        }

        @Throws(ExecutionException::class)
        private fun freePort(): Int = try {
            NetUtils.findAvailableSocketPort()
        } catch (e: IOException) {
            throw ExecutionException(BasedPythonBundle.message("debug.error.noPort", e.message ?: ""), e)
        }

        @Throws(ExecutionException::class)
        fun create(): ByDebugSetup {
            val dir = tempDir()
            val bootstrap = ByDebugSetup::class.java.getResourceAsStream(BOOTSTRAP_RESOURCE)
                ?: throw ExecutionException(BasedPythonBundle.message("debug.error.bootstrapMissing", BOOTSTRAP_RESOURCE))
            try {
                bootstrap.use { Files.copy(it, dir.resolve("sitecustomize.py")) }
            } catch (e: IOException) {
                throw ExecutionException(BasedPythonBundle.message("debug.error.bootstrapFailed", e.message ?: ""), e)
            }
            return ByDebugSetup(freePort(), dir, dir.resolve("debug-info.json"))
        }
    }
}

/**
 * Where a [ByDebugSetup] waits between the two hooks of one debug start, and who deletes its
 * directory.
 *
 * The launch-arguments provider and the adapter descriptor are separate objects the platform calls
 * in turn, with the run profile the only thing both are handed. The setup used to wait on the
 * profile's user data — a plugin class on a platform object that lives as long as the run
 * configuration, left there whenever the start failed between the two hooks. Here it waits in a
 * plugin service, keyed weakly by the profile.
 *
 * Its directory lives exactly as long as the program that reads it: the bootstrap and the wrapper
 * are read when the interpreter starts, and the record for as long as the session runs. So it is
 * deleted when the process ends, when a newer start for the same profile replaces a setup that
 * was never taken, and — for anything still here — when the plugin is unloaded or the project
 * closes.
 */
@Service(Service.Level.PROJECT)
internal class ByDebugSetups : Disposable {

    private val lock = Any()

    /** Setups made for a start and not yet taken by its descriptor. Under [lock]. */
    private val waiting = WeakHashMap<RunProfile, ByDebugSetup>()

    /** Setups taken, whose program has not ended yet, each with what watches for its end. Under [lock]. */
    private val running = HashMap<ByDebugSetup, Disposable>()

    /** [setup] is for the start of [profile] that is under way. */
    fun offer(profile: RunProfile, setup: ByDebugSetup) {
        synchronized(lock) { waiting.put(profile, setup) }?.delete()
    }

    /** The setup [offer]ed for [profile], which is the caller's to [releaseWith] from here. */
    fun take(profile: RunProfile): ByDebugSetup? = synchronized(lock) { waiting.remove(profile) }

    /** The setup offered for [profile], left for [take]: what a runner that prepares a target reads first. */
    fun peek(profile: RunProfile): ByDebugSetup? = synchronized(lock) { waiting[profile] }

    /**
     * Delete [setup]'s directory when [process] ends, or at once if it already has. A session with
     * no process of the IDE's to watch keeps its directory until this service goes.
     */
    fun releaseWith(setup: ByDebugSetup, process: ProcessHandler?) {
        val watch = Disposer.newDisposable(this, "basedpython debug setup of ${setup.bootstrapDir}")
        synchronized(lock) { running[setup] = watch }
        if (process == null) return
        process.addProcessListener(
            object : ProcessListener {
                override fun processTerminated(event: ProcessEvent) = release(setup)
            },
            watch,
        )
        if (process.isProcessTerminated) release(setup)
    }

    private fun release(setup: ByDebugSetup) {
        val watch = synchronized(lock) { running.remove(setup) } ?: return
        Disposer.dispose(watch)
        setup.delete()
    }

    override fun dispose() {
        val left = synchronized(lock) {
            (waiting.values + running.keys).also {
                waiting.clear()
                running.clear()
            }
        }
        left.forEach(ByDebugSetup::delete)
    }

    companion object {
        fun getInstance(project: Project): ByDebugSetups = project.service()
    }
}

/** How long to wait for the debuggee to report in before giving up. */
private val READY_TIMEOUT: Duration = 3.minutes
private val POLL_INTERVAL: Duration = 100.milliseconds

/**
 * Waits for the bootstrap to write [infoFile], polling until [processAlive] goes false or
 * [timeout] elapses.
 *
 * Waiting on the file rather than on the port is deliberate. `by run` transpiles the whole project
 * before the interpreter ever starts, which can take far longer than any reasonable connect-retry
 * budget, and a debuggee that failed to import `debugpy` would never open a port at all — polling
 * the socket could only ever report "timed out", while the file carries the actual reason.
 *
 * One last read happens after the process dies: a bootstrap that reported an error does not block,
 * so the program runs on and exits normally with the file already in place.
 */
suspend fun awaitDebuggeeInfo(
    infoFile: Path,
    timeout: Duration = READY_TIMEOUT,
    processAlive: () -> Boolean,
): ByDebuggeeInfo? {
    var waited = Duration.ZERO
    while (true) {
        readDebuggeeInfo(infoFile)?.let { return it }
        if (!processAlive()) return readDebuggeeInfo(infoFile)
        if (waited >= timeout) return null
        delay(POLL_INTERVAL)
        waited += POLL_INTERVAL
    }
}

/**
 * The bootstrap writes through a temp file and a rename, so a readable file is a complete one —
 * but a rename is only atomic within a filesystem, and an unparsable read is treated as "not there
 * yet" rather than as a failure so the next poll can pick it up.
 */
private fun readDebuggeeInfo(infoFile: Path): ByDebuggeeInfo? =
    try {
        if (Files.isRegularFile(infoFile)) ByDebuggeeInfo.parse(Files.readString(infoFile)) else null
    } catch (_: IOException) {
        null
    }
