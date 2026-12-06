package dev.basedpython.pycharm.lsp

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.services.ServiceViewContributor
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lang.lsWidget.OpenSettingsAction
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspClientDescriptor
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.platform.lsp.api.lsWidget.LspClientWidgetItem
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.BasedPythonIcons
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.ServerInfo
import java.lang.reflect.Proxy

/**
 * The `by` row in the platform's Language Services popup ([ByLspWidgetItem]), read as the popup reads
 * it, through [LspClientWidgetItem.createWidgetAction], against a client that starts no process.
 */
@TestFixtures
class ByLspWidgetItemTest {

  private val fixture by codeInsightFixture()

  private val project get() = fixture.project

  /** A client in [state] whose one root holds [served]; asked anything else, it fails the test. */
  private fun client(state: LspServerState, served: VirtualFile, version: String? = null): LspClient {
    val descriptor = object : LspClientDescriptor(project, "basedpython", served.parent) {
      override fun isSupportedFile(file: VirtualFile): Boolean = true
      override fun createCommandLine(): GeneralCommandLine = error("not started")
    }
    return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(LspClient::class.java)) { _, method, _ ->
      when (method.name) {
        "getState" -> state
        "getProject" -> project
        "getDescriptor" -> descriptor
        "getProviderClass" -> ByLspServerSupportProvider::class.java
        "getInitializeResult" -> version?.let { InitializeResult(ServerCapabilities(), ServerInfo("ty", it)) }
        "hashCode" -> 0
        "equals" -> false
        "toString" -> "client($state)"
        else -> error("the row asked the client for ${method.name}")
      }
    } as LspClient
  }

  private fun byFile(): VirtualFile = fixture.addFileToProject("module.by", "x = 1\n").virtualFile

  /** The actions on the row, beside its name: inline in the new UI, a submenu in the old. */
  private fun inlineActions(item: LspClientWidgetItem): List<AnAction> {
    val row = item.createWidgetAction()
    return row.templatePresentation.getClientProperty(ActionUtil.INLINE_ACTIONS)
      ?: (row as ActionGroup).getChildren(null).toList()
  }

  @Test
  fun `the row restarts, shows the server log and opens settings, in the platform's order`() = onEdt {
    val file = byFile()
    val item = ByLspServerSupportProvider().createWidgetItem(client(LspServerState.Running, file), file)

    val actions = inlineActions(item)
    assertEquals(3, actions.size, actions.toString())
    val restart = assertInstanceOf(ByLspWidgetItem.AlsoBuff::class.java, actions[0])
    assertEquals(true, restart.restarts)
    assertSame(AllIcons.Actions.StopAndRestart, restart.templatePresentation.icon)
    val log = assertInstanceOf(ShowByServerLogAction::class.java, actions[1])
    assertEquals("Show Server Log", log.templateText)
    assertSame(AllIcons.Toolwindows.ToolWindowMessages, log.templatePresentation.icon)
    assertInstanceOf(OpenSettingsAction::class.java, actions[2])
    assertSame(AllIcons.General.Settings, actions[2].templatePresentation.icon)
  }

  @Test
  fun `a click on the row opens the settings, under the basedpython mark`() = onEdt {
    val file = byFile()
    val item = ByLspServerSupportProvider().createWidgetItem(client(LspServerState.ShutdownNormally, file), file)
    assertInstanceOf(OpenSettingsAction::class.java, item.createWidgetAction())
    assertSame(BasedPythonIcons.Logo, item.statusBarIcon)
  }

  @Test
  fun `the row shows by's version alone, and the tooltip its build`() = onEdt {
    // As by 0.0.5 answers initialize; the whole of it cut the row off mid-hash.
    val file = byFile()
    val item = ByLspWidgetItem(client(LspServerState.Running, file, "0.0.5 (d8dc6224b 2026-12-05)"), file)
    assertEquals("basedpython 0.0.5", item.createWidgetAction().templateText)
    assertEquals("basedpython 0.0.5 (d8dc6224b 2026-12-05)", item.statusBarTooltip)
  }

  /**
   * Whether `buff` is restarted or stopped is decided beside the platform's action, by its rule, which
   * that action does not expose. Each case is checked against what the platform's own row, the
   * unchanged [LspClientWidgetItem], offers for the same client: its restart, its stop, or nothing.
   *
   * Not for a crashed client: the platform's row casts one to its internal `LspClientImpl` for its
   * stderr, which a stand-in cannot be.
   */
  @Test
  fun `buff is restarted where the platform restarts by and stopped where it stops it`() = onEdt {
    val file = byFile()
    val restartText = platformStopOrRestart(client(LspServerState.Running, file), file)!!.templateText
    for (state in LspServerState.entries - LspServerState.ShutdownUnexpectedly) {
      for (currentFile in listOf(file, null)) {
        val c = client(state, file)
        val platform = platformStopOrRestart(c, currentFile)
        val ours = inlineActions(ByLspWidgetItem(c, currentFile)).filterIsInstance<ByLspWidgetItem.AlsoBuff>().singleOrNull()
        val case = "$state, current file ${currentFile?.name}"
        assertEquals(platform?.templateText, ours?.templateText, case)
        if (ours != null) assertEquals(platform!!.templateText == restartText, ours.restarts, case)
      }
    }
  }

  /** The stop or restart the platform's own row offers: its only inline action but a crashed server's stderr. */
  private fun platformStopOrRestart(c: LspClient, currentFile: VirtualFile?): AnAction? =
    inlineActions(LspClientWidgetItem(c, currentFile)).singleOrNull { it.templatePresentation.icon === AllIcons.Actions.StopAndRestart }

  @Test
  fun `the server log is found in the Services tool window by the type of what it lists`() {
    // The platform's contributor is internal, so it is found by its generic signature; one that stops
    // declaring itself a ServiceViewContributor<LspClient> would leave Show Server Log on the fallback.
    val lsp = ServiceViewContributor.CONTRIBUTOR_EP_NAME.extensionList.filter(ByServers::listsLspClients)
    assertEquals(1, lsp.size, ServiceViewContributor.CONTRIBUTOR_EP_NAME.extensionList.joinToString { it.javaClass.name })
    assertEquals("com.intellij.platform.lsp.impl.serviceView.LspServiceViewContributor", lsp.single().javaClass.name)
  }
}
