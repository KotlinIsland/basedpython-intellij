package dev.basedpython.pycharm.lsp

import com.intellij.execution.services.ServiceViewContributor
import com.intellij.execution.services.ServiceViewManager
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.project.Project
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.api.LspIntegrationProvider
import dev.basedpython.pycharm.ui.log.BasedPythonLog
import java.lang.reflect.ParameterizedType

/**
 * What a user does to the project's language servers as one: `by` and `buff`, which runs beside it
 * as part of it and resolves from where `by` did. Restarting `by` alone after its path changed would
 * leave `buff` running from the old one; stopping `by` alone would leave `buff`'s lints and
 * formatting up with nothing beside them.
 */
internal object ByServers {
  private val PROVIDERS: List<Class<out LspIntegrationProvider>> =
    listOf(ByLspServerSupportProvider::class.java, BuffLspServerSupportProvider::class.java)

  /** Stops both and starts each again for the files open that it serves. EDT. */
  fun restart(project: Project) {
    val manager = LspClientManager.getInstance(project)
    PROVIDERS.forEach(manager::stopAndRestartClientsIfNeeded)
  }

  /** Stops both until restarted, or until a file one serves is opened. EDT. */
  fun stop(project: Project) {
    val manager = LspClientManager.getInstance(project)
    PROVIDERS.forEach(manager::stopClients)
  }

  /**
   * Shows [client]'s server log: its console in the Services tool window, which the platform keeps
   * for every client it runs (stderr, `window/logMessage` and, when traced, the traffic), selected as
   * the platform's own *Show Server Log* selects it. That action is reached only through
   * `LspWidgetInternalService`, which is `@ApiStatus.Internal` and has no `createShowServerLogAction`
   * in 263.7307, so the console is found here through the Services API, which is public.
   *
   * The popup that offers this is built when it opens, so [client] may have been restarted since; the
   * client that replaced it is shown then. Where there is no console to show — no Services tool window
   * (it is a plugin), or no client — the basedpython tool window is, which has both servers' stderr.
   */
  fun showLog(project: Project, client: LspClient) {
    val manager = project.serviceOrNull<ServiceViewManager>()
    val live = liveClient(project, client)
    val contributor = live?.let { lspContributor(project, it) }
    if (manager == null || live == null || contributor == null) {
      BasedPythonLog.show(project)
      return
    }
    manager.select(live, contributor.javaClass, true, true)
  }

  private fun liveClient(project: Project, client: LspClient): LspClient? {
    val clients = LspClientManager.getInstance(project).getClients(client.providerClass)
    return client.takeIf { it in clients } ?: clients.firstOrNull()
  }

  /**
   * The Services contributor that lists [client]: one declared as a `ServiceViewContributor<LspClient>`,
   * by its class's generic signature rather than its name, which is the platform's internal class,
   * so that no other contributor is asked for its services, some of which do work to list them.
   */
  internal fun lspContributor(project: Project, client: LspClient): ServiceViewContributor<*>? =
    ServiceViewContributor.CONTRIBUTOR_EP_NAME.extensionList.firstOrNull { contributor ->
      listsLspClients(contributor) && client in contributor.getServices(project)
    }

  internal fun listsLspClients(contributor: ServiceViewContributor<*>): Boolean =
    contributor.javaClass.genericInterfaces.any { type ->
      type is ParameterizedType &&
        type.rawType == ServiceViewContributor::class.java &&
        type.actualTypeArguments.singleOrNull() == LspClient::class.java
    }
}
