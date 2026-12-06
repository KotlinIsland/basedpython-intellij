package dev.basedpython.pycharm.lsp

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import dev.basedpython.pycharm.lang.dialect.BasedPythonProjectDetector

/**
 * Stops and (if needed) restarts both basedpython LSP servers (`by`, `buff`).
 *
 * Registered as `basedpython.RestartLsp` in plugin.xml.
 */
internal class RestartLspAction : AnAction() {

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = e.project?.let(BasedPythonProjectDetector::hasBasedPython) == true
  }

  override fun actionPerformed(e: AnActionEvent) {
    ByServers.restart(e.project ?: return)
  }
}
