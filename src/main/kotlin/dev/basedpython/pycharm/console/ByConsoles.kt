package dev.basedpython.pycharm.console

import com.intellij.execution.ExecutionException
import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentFactory
import dev.basedpython.pycharm.lsp.startByServer
import dev.basedpython.pycharm.util.BasedPythonBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The project's basedpython consoles: each a tab of the *basedpython Console* tool window, each its
 * own `by repl` session ([ByConsoleSession]).
 *
 * A project service, so the coroutines a console's Enter runs in ([scope]) and every session go with
 * the project or with the plugin.
 */
@Service(Service.Level.PROJECT)
internal class ByConsoles(private val project: Project, val scope: CoroutineScope) {

    private val sessions = CopyOnWriteArrayList<ByConsoleSession>()

    /** Which tab holds which session; the tabs are this tool window's, the map this service's. */
    private val tabs = WeakHashMap<Content, ByConsoleSession>()

    /** What each tab's session was started with, so Rerun starts the same kind again. */
    private val setups = WeakHashMap<Content, ByConsoleSetup>()

    /** Keeps [session], one a run started in its own tab, among the project's: its Enter and completion are found here. */
    fun adopt(session: ByConsoleSession) {
        sessions += session
        Disposer.register(session) { sessions -= session }
    }

    /** The session whose console input [file] is, for completion in it. */
    fun sessionFor(file: VirtualFile): ByConsoleSession? = sessions.firstOrNull { it.inputFile == file }

    /**
     * Shows the tool window and hands [then] the console in its selected tab, starting a session when
     * that one has ended or there is none, once `by repl` waits for its first input
     * ([ByConsoleSession.whenReady]). On the EDT.
     */
    fun show(then: (ByConsoleSession) -> Unit = {}) {
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID) ?: return
        toolWindow.activate(null)
        val selected = toolWindow.contentManager.selectedContent?.let { synchronized(tabs) { tabs[it] } }
        if (selected != null && selected.isRunning) selected.whenReady { then(selected) } else start(toolWindow, then = then)
    }

    /**
     * Shows a running session started with [setup] — the selected tab's when it is one, a new tab's
     * otherwise — as the *Django Console* is shown: a plain console beside it stays a plain one.
     */
    fun show(setup: ByConsoleSetup) {
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID) ?: return
        toolWindow.activate(null)
        val running = synchronized(tabs) {
            toolWindow.contentManager.contents.firstOrNull { setups[it] == setup && tabs[it]?.isRunning == true }
        }
        if (running != null) toolWindow.contentManager.setSelectedContent(running, true) else start(toolWindow, setup = setup)
    }

    /**
     * Starts a session in a new tab of [toolWindow], in place of [replacing] when it is given, and hands
     * it to [then] once `by repl` waits for its first input.
     */
    fun start(toolWindow: ToolWindow, replacing: Content? = null, setup: ByConsoleSetup = ByConsoleSetup.PLAIN, then: (ByConsoleSession) -> Unit = {}) {
        scope.launch {
            val process = try {
                withContext(Dispatchers.IO) { ByConsoleSession.startProcess(project, fileEnvironment = setup.environment) }
            } catch (e: ExecutionException) {
                NotificationGroupManager.getInstance().getNotificationGroup("basedpython")
                    .createNotification(BasedPythonBundle.message("console.notStarted", e.message.orEmpty()), NotificationType.ERROR)
                    .notify(project)
                return@launch
            }
            withContext(Dispatchers.EDT) {
                if (project.isDisposed) return@withContext process.handler.destroyProcess().also { process.events?.close() }
                val session = ByConsoleSession.build(project, process)
                sessions += session
                Disposer.register(session) { sessions -= session }
                val content = ContentFactory.getInstance().createContent(panel(session, toolWindow), title(toolWindow, setup), false)
                content.setDisposer(session)
                content.preferredFocusableComponent = session.console.preferredFocusableComponent
                synchronized(tabs) {
                    tabs[content] = session
                    setups[content] = setup
                }
                val manager = toolWindow.contentManager
                manager.addContent(content, replacing?.let(manager::getIndexOfContent) ?: -1)
                replacing?.let { manager.removeContent(it, true) }
                manager.setSelectedContent(content, true)
                // Enter and completion ask `by`; it is started here so it is up by the first Enter
                startByServer(project)
                setup.startup?.let { startup -> session.whenReady { session.execute(startup) } }
                // not before `by repl` first waits for an input: an input run before then reached it
                // twice on one line, once unframed (measured in 263.8311 with Execute Selection
                // starting the console, against by 4220896d8)
                session.whenReady { then(session) }
            }
        }
    }

    private fun title(toolWindow: ToolWindow, setup: ByConsoleSetup): String {
        val taken = toolWindow.contentManager.contents.map { it.displayName }.toSet()
        val base = setup.title ?: BasedPythonBundle.message("console.tab")
        return generateSequence(1) { it + 1 }
            .map { if (it == 1) base else BasedPythonBundle.message("console.tab.numbered", base, it) }
            .first { it !in taken }
    }

    /** The tab's component: the console under its toolbar. */
    private fun panel(session: ByConsoleSession, toolWindow: ToolWindow): SimpleToolWindowPanel {
        val panel = SimpleToolWindowPanel(false, true)
        val actions = DefaultActionGroup(
            Rerun(session, toolWindow),
            Interrupt(session),
            Stop(session),
        )
        actions.addSeparator()
        actions.addAll(*session.console.createConsoleActions())
        val toolbar = ActionManager.getInstance().createActionToolbar(TOOLBAR_PLACE, actions, false)
        toolbar.targetComponent = session.console.component
        panel.toolbar = toolbar.component
        panel.setContent(session.console.component)
        return panel
    }

    /** Ends the session and starts another in its tab. */
    private inner class Rerun(private val session: ByConsoleSession, private val toolWindow: ToolWindow) :
        DumbAwareAction(BasedPythonBundle.message("console.rerun"), null, AllIcons.Actions.Restart) {
        override fun actionPerformed(e: AnActionEvent) {
            session.stop()
            val content = synchronized(tabs) { tabs.entries.firstOrNull { it.value === session }?.key }
            val setup = synchronized(tabs) { content?.let(setups::get) } ?: ByConsoleSetup.PLAIN
            start(toolWindow, replacing = content, setup = setup)
        }
        override fun getActionUpdateThread() = ActionUpdateThread.BGT
    }

    private class Interrupt(private val session: ByConsoleSession) :
        DumbAwareAction(BasedPythonBundle.message("console.interrupt"), BasedPythonBundle.message("console.interrupt.description"), AllIcons.Actions.Pause) {
        override fun actionPerformed(e: AnActionEvent) = session.interrupt()
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = session.canInterrupt
        }
        override fun getActionUpdateThread() = ActionUpdateThread.BGT
    }

    private class Stop(private val session: ByConsoleSession) :
        DumbAwareAction(BasedPythonBundle.message("console.stop"), null, AllIcons.Actions.Suspend) {
        override fun actionPerformed(e: AnActionEvent) = session.stop()
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = session.isRunning
        }
        override fun getActionUpdateThread() = ActionUpdateThread.BGT
    }

    companion object {
        const val TOOL_WINDOW_ID = "basedpython Console"
        private const val TOOLBAR_PLACE = "basedpythonConsole"

        fun getInstance(project: Project): ByConsoles = project.service()
    }
}

/**
 * What a console's `by repl` is started with: the tab's [title] (the plain console's when null), the
 * [environment] it gets beside the project's, and a [startup] statement run as the first input, as
 * the *Django Console* sets `DJANGO_SETTINGS_MODULE` and runs `django.setup()`.
 */
internal data class ByConsoleSetup(
    val title: String? = null,
    val environment: Map<String, String> = emptyMap(),
    val startup: String? = null,
) {
    companion object {
        val PLAIN = ByConsoleSetup()
    }
}
