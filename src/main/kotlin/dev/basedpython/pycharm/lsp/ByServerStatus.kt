package dev.basedpython.pycharm.lsp

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.project.Project
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.api.LspServerState
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.statusbar.LspServerStateService

/**
 * Where the project's `by` is, for a view that has nothing from it yet and has to say why: on its way,
 * running, or kept from running and by what.
 *
 * The platform starts no server in a project that is not trusted, nor one switched off or with no
 * binary, and says nothing of it, so a view waiting on an answer would wait for good; these are told
 * apart here so it can say which, as [awaitByServer] does for a request.
 */
internal enum class ByServerStatus {
    /** Switched off in Settings for this project. */
    SWITCHED_OFF,

    /** The project is not trusted, and the IDE starts no language server in it. */
    UNTRUSTED,

    /** No `by` binary was found to start. */
    NO_BINARY,

    /** Starting, or about to be: the start asked for as the project opened has not come up yet. */
    STARTING,

    /** Running and answering. */
    RUNNING,

    /** Stopped on its own. The platform holds the crashed server, and starts none beside it until restarted. */
    CRASHED,

    /** Stopped, as asked to. */
    STOPPED,
    ;

    companion object {
        /**
         * The status of a `by` [enabled] in Settings, in a project [trusted] or not, whose binary is
         * [binaryMissing], as the platform's [state] of its server, null before it made one, has it.
         * A server that is up says so whatever else holds, since it is the one answering.
         */
        fun of(enabled: Boolean, trusted: Boolean, binaryMissing: Boolean, state: LspServerState?): ByServerStatus = when {
            state == LspServerState.Running -> RUNNING
            !enabled -> SWITCHED_OFF
            !trusted -> UNTRUSTED
            state == LspServerState.Initializing -> STARTING
            state == LspServerState.ShutdownUnexpectedly -> CRASHED
            binaryMissing -> NO_BINARY
            state == LspServerState.ShutdownNormally -> STOPPED
            else -> STARTING
        }

        /**
         * The status of [project]'s `by` now. Starts nothing and reads no disk: whether the binary is
         * missing is what [LspServerStateService] last found, nothing until it has looked
         * ([LspServerStateService.refresh]). Any thread.
         */
        fun of(project: Project): ByServerStatus = of(
            enabled = BasedPythonSettings.getInstance(project).byEnabled,
            trusted = TrustedProjects.isProjectTrusted(project),
            binaryMissing = LspServerStateService.getInstance(project).snapshot().byMissing,
            state = LspClientManager.getInstance(project).getClients(ByLspServerSupportProvider::class.java).let { clients ->
                clients.firstOrNull { it.state == LspServerState.Running }?.state ?: clients.firstOrNull()?.state
            },
        )
    }
}
