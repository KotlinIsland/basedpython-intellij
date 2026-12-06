package dev.basedpython.pycharm.lsp

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.AnActionWrapper
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lang.lsWidget.LanguageServicePopupSection.ForCurrentFile
import com.intellij.platform.lang.lsWidget.OpenSettingsAction
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.platform.lsp.api.lsWidget.LspClientWidgetItem
import dev.basedpython.pycharm.BasedPythonIcons
import dev.basedpython.pycharm.settings.ui.BasedPythonConfigurable
import dev.basedpython.pycharm.util.BasedPythonBundle

/**
 * The `by` row in the platform's Language Services popup: restart (or stop), *Show Server Log* and
 * settings, as the rows of the IDE's own servers have, and a click on the row opening the settings.
 *
 * The icon is the file type's ([dev.basedpython.pycharm.lang.BasedPythonFileType], via
 * [BasedPythonIcons.Logo]) rather than the `{}` the platform gives an integration that names none:
 * the row names the server that owns `.by` files, and the popup is where a user goes looking for it
 * by that mark.
 *
 * `buff` has no row (see [BuffLspServerSupportProvider.createWidgetItem]), so this one stands for it:
 * its restart and stop act on `buff` too, as [ByServers] says why, and a `buff` that died marks this
 * row as an error, says so in its label, and has *Restart* and *Show Server Log* act on it, since the
 * platform raises nothing for a crashed server.
 */
internal class ByLspWidgetItem(lspClient: LspClient, currentFile: VirtualFile?) :
  LspClientWidgetItem(lspClient, currentFile, BasedPythonIcons.Logo, BasedPythonConfigurable::class.java) {

  /** `buff`'s client, if it stopped on its own. */
  private val crashedBuff: LspClient? =
    LspClientManager.getInstance(lspClient.project).getClients(BuffLspServerSupportProvider::class.java)
      .firstOrNull { it.state == LspServerState.ShutdownUnexpectedly }

  override val isError: Boolean
    get() = super.isError || crashedBuff != null

  /**
   * The version alone, ` 0.0.5`, as other servers' rows show theirs: `by` reports
   * `0.0.5 (d8dc6224b 2026-12-05)`, which the popup cut off mid-hash (measured in 263.8311.195).
   */
  override val versionPostfix: String
    get() = lspClient.initializeResult?.serverInfo?.version?.substringBefore(' ')?.let { " $it" } ?: ""

  /** The full version, build and date included, which is what tells two builds of one version apart. */
  override val statusBarTooltip: String
    get() = lspClient.descriptor.presentableName + (lspClient.initializeResult?.serverInfo?.version?.let { " $it" } ?: "")

  override val itemLabel: String
    get() = if (crashedBuff == null) super.itemLabel
    else BasedPythonBundle.message("lsp.widget.buff.crashed", super.itemLabel)

  /**
   * The platform's order, with *Show Server Log* before the settings as its own rows put it: the
   * stderr action a crashed server gets, restart or stop, the log, the settings.
   */
  override fun createWidgetInlineActions(): List<AnAction> = buildList {
    addAll(createAdditionalInlineActions())
    createStopOrRestartAction()?.let(::add)
    add(ShowByServerLogAction(crashedBuff ?: lspClient))
    add(OpenSettingsAction(BasedPythonConfigurable::class.java))
  }

  /**
   * The platform's action, which also notifies and counts the use, followed by the same for `buff`.
   * Whether it restarts or stops is the platform's rule, which its actions do not expose: restart for
   * the current file's server and a crashed one, stop otherwise, nothing for one already stopped.
   * With `buff` crashed, both are restarted, wherever the row is.
   */
  override fun createStopOrRestartAction(): AnAction? {
    if (crashedBuff != null) return RestartByServersAction(lspClient.project)
    val platform = super.createStopOrRestartAction() ?: return null
    val restarts = widgetActionLocation == ForCurrentFile || lspClient.state == LspServerState.ShutdownUnexpectedly
    return AlsoBuff(platform, restarts, lspClient.project)
  }

  internal class AlsoBuff(delegate: AnAction, internal val restarts: Boolean, private val project: Project) :
    AnActionWrapper(delegate) {
    override fun actionPerformed(e: AnActionEvent) {
      super.actionPerformed(e)
      if (project.isDisposed) return
      val manager = LspClientManager.getInstance(project)
      if (restarts) manager.stopAndRestartClientsIfNeeded(BuffLspServerSupportProvider::class.java)
      else manager.stopClients(BuffLspServerSupportProvider::class.java)
    }
  }
}

/** Shows [client]'s server log; see [ByServers.showLog]. */
internal class ShowByServerLogAction(private val client: LspClient) :
  AnAction(
    BasedPythonBundle.messagePointer("lsp.widget.show.server.log"),
    AllIcons.Toolwindows.ToolWindowMessages,
  ),
  DumbAware {
  override fun actionPerformed(e: AnActionEvent) {
    ByServers.showLog(client.project, client)
  }
}

/** Restarts `by` and `buff`; see [ByServers.restart]. */
internal class RestartByServersAction(private val project: Project) :
  AnAction(BasedPythonBundle.messagePointer("lsp.widget.restart"), AllIcons.Actions.StopAndRestart),
  DumbAware {
  override fun actionPerformed(e: AnActionEvent) {
    if (!project.isDisposed) ByServers.restart(project)
  }
}
