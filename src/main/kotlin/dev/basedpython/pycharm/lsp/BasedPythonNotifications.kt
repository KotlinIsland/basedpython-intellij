package dev.basedpython.pycharm.lsp

import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.project.Project
import dev.basedpython.pycharm.settings.ui.BasedPythonSettingsPage
import dev.basedpython.pycharm.util.BasedPythonBundle
import java.util.concurrent.ConcurrentHashMap

/**
 * Surfaces user-visible warnings for the basedpython plugin via the `basedpython`
 * notification group (registered in plugin.xml).
 *
 * Each `(project, key)` pair only fires once per IDE session to avoid balloon spam
 * (e.g. one warning per file opened when a binary is missing).
 */
internal object BasedPythonNotifications {
  private const val GROUP_ID = "basedpython"

  /** *Download Prebuilt by* (plugin.xml), which installs `buff` beside it. */
  private const val DOWNLOAD_ACTION_ID = "dev.basedpython.pycharm.env.download.DownloadBinaries"

  private val shown = ConcurrentHashMap.newKeySet<String>()

  /**
   * [binaryMissing], once per project in an IDE session: what a server start says.
   *
   * Once per project rather than per binary: opening one `.by` file starts both servers, and with
   * neither installed that was two balloons saying the same thing.
   */
  fun warnBinaryMissing(project: Project, binary: String) {
    if (!shown.add(project.locationHash)) return
    binaryMissing(project, binary).notify(project)
  }

  /**
   * That [binary] was not found, with the two ways out as actions: point Settings at `by`, or
   * download it. Shared by a server that could not start and a command that could not run, which
   * used to say this in two different wordings, one naming a settings page that does not exist and
   * neither offering to do anything about it.
   *
   * `buff` is looked for only beside `by` ([BasedPythonBinaries.buffBeside]), so without a `by` it is
   * `by` that is missing, and with one it is the `buff` installed beside it, which is what is said.
   */
  fun binaryMissing(project: Project, binary: String): Notification {
    val by = if (binary == BasedPythonBinaries.BIN_BUFF) BasedPythonBinaries.launchBy(project) else null
    val (title, content) = if (by == null) {
      BasedPythonBundle.message("notification.lspBinaryMissing.title", BasedPythonBinaries.BIN_BY) to
        BasedPythonBundle.message("notification.lspBinaryMissing.content")
    } else {
      BasedPythonBundle.message("notification.buffMissing.title") to
        BasedPythonBundle.message("notification.buffMissing.content", by.describe())
    }
    val notification = NotificationGroupManager.getInstance()
      .getNotificationGroup(GROUP_ID)
      .createNotification(title, content, NotificationType.WARNING)
      .addAction(NotificationAction.createSimpleExpiring(BasedPythonBundle.message("notification.action.configure")) {
        BasedPythonSettingsPage.show(project)
      })
    val download = ActionManager.getInstance().getAction(DOWNLOAD_ACTION_ID)
    if (download != null) {
      notification.addAction(NotificationAction.createSimpleExpiring(BasedPythonBundle.message("notification.action.download")) {
        val event = AnActionEvent.createEvent(
          download, SimpleDataContext.getProjectContext(project), null, ActionPlaces.NOTIFICATION, ActionUiKind.POPUP, null,
        )
        ActionUtil.performAction(download, event)
      })
    }
    return notification
  }
}
