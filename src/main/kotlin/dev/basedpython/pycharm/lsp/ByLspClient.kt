package dev.basedpython.pycharm.lsp

import com.intellij.openapi.project.Project
import com.intellij.platform.lsp.api.Lsp4jClient
import com.intellij.platform.lsp.api.LspServerNotificationsHandler
import dev.basedpython.pycharm.lsp.ext.ByTestItemsChangedParams
import dev.basedpython.pycharm.lsp.inlay.ByInlayRefresh
import dev.basedpython.pycharm.run.model.ByProgramModel
import org.eclipse.lsp4j.jsonrpc.services.JsonNotification

/**
 * The lsp4j client the platform builds for `by`: LSP's requests through [ByInlayRefresh.Handler], and
 * the notifications `by` adds, each a method lsp4j finds by its annotation and calls on the platform's
 * listener thread.
 *
 * A subclass rather than an `Lsp4jClient` constructed outright: its constructor is
 * `@ApiStatus.OverrideOnly`, and the plugin verifier reports invoking it from anywhere but a subclass.
 * It is also where the platform says a custom notification is heard (`Lsp4jClient`'s own docs).
 */
internal class ByLspClient(
    private val project: Project,
    platform: LspServerNotificationsHandler,
) : Lsp4jClient(ByInlayRefresh.Handler(project, platform)) {

    /**
     * `by/testItemsChanged`: what `by/testItems` answers about a file, or with no `uri` about the
     * project, changed, after the revision that changed it and whether or not the file is open. Sent by
     * a `by` that advertises [ByExperimental.TEST_ITEMS_CHANGED]. Only asks for the answer again,
     * later and off this thread.
     */
    @JsonNotification("by/testItemsChanged")
    fun testItemsChanged(params: ByTestItemsChangedParams?) {
        if (project.isDisposed) return
        ByProgramModel.getInstance(project).testItemsChanged(params?.uri)
    }
}
