package dev.basedpython.pycharm.lsp

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil
import dev.basedpython.pycharm.env.ByLaunch
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/** Where the project's `by` was last found, if it has been looked for. */
internal data class ServerSnapshot(
    /** The full command that would run `by`, or `null` where none was found. */
    val byPath: String?,
    /** Whether the binaries have been looked for yet; until they have, [byPath] means nothing. */
    val resolved: Boolean,
) {
    /** Whether the binaries were looked for and no runnable `by` was among them. */
    val byMissing: Boolean
        get() = resolved && byPath == null
}

/**
 * Whether the project's `by` binary can be found, cheap enough to read anywhere: [ByServerStatus]
 * reads it to say why no server is running, which the test tree shows.
 *
 * Which binary would run is not cheap to work out — resolving one walks the file system for a
 * `.venv`, asks for the project's SDK and searches `PATH` — so it is resolved off the EDT by
 * [refresh], whenever something happens that could change the answer (a server starting or
 * stopping, the project's trust, Settings), and [snapshot] reads what was found last.
 */
@Service(Service.Level.PROJECT)
internal class LspServerStateService(private val project: Project) : Disposable {

    /** What [refresh] last found, or `null` before it first has. */
    @Volatile private var binaries: Binaries? = null

    private class Binaries(val by: ByLaunch?)

    /** What was found last. Reads no disk, starts no process: safe on the EDT. */
    fun snapshot(): ServerSnapshot {
        val found = binaries
        // The full command, not just the exe: for a uv launch the exe alone reads as "uv".
        return ServerSnapshot(byPath = found?.by?.describe(), resolved = found != null)
    }

    /** What asked [refresh] to be told, until a look finishes. */
    private val waiting = CopyOnWriteArrayList<() -> Unit>()

    /**
     * Looks for the binaries again in the background, then runs [then] on the EDT.
     *
     * Looks made close together are one, which runs every [then] it stands for: a look coalesced into a
     * later one is cancelled, and its [then] would otherwise never run, so two callers asking when a server
     * starts would each miss what the other asked for.
     */
    fun refresh(then: () -> Unit) {
        waiting += then
        ReadAction.nonBlocking<Binaries> {
            Binaries(executable(BasedPythonBinaries.launchBy(project)))
        }
            .coalesceBy(this)
            .expireWith(this)
            .finishOnUiThread(ModalityState.any()) {
                binaries = it
                val told = waiting.toList()
                waiting.removeAll(told)
                told.forEach { it() }
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    /** Absent, or present and not executable, is a binary that cannot run. */
    private fun executable(launch: ByLaunch?): ByLaunch? = launch?.takeIf { Files.isExecutable(it.exe) }

    override fun dispose() {}

    companion object {
        fun getInstance(project: Project): LspServerStateService = project.service()
    }
}
