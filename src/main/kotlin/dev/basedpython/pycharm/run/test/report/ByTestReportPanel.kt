package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.Location
import com.intellij.execution.testframework.AbstractTestProxy
import com.intellij.execution.testframework.TestConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTRunnerEventsAdapter
import com.intellij.execution.testframework.sm.runner.SMTRunnerEventsListener
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.icons.AllIcons
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.pom.Navigatable
import com.intellij.ui.ScrollPaneFactory
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.JBUI
import dev.basedpython.pycharm.util.BasedPythonBundle
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.Rectangle
import java.awt.datatransfer.StringSelection
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import javax.swing.Scrollable
import javax.swing.SwingConstants

/**
 * The right side of the results of a run `by`'s reporter speaks for: the selected test's failure card
 * ([ByTestCardView]), a summary of the run or the selected suite, or the console, as it has always been,
 * for a test `by` sent no report of, or when Show pytest Output is on.
 *
 * Above it, the actions on what is selected: the platform's own Run and Debug of the test from its
 * location, as the results tree's menu has them, and Jump to Source, then Copy as Text and the switch to
 * the console. A card is drawn again as the test it is of, or a test in the suite it sums up, finishes.
 *
 * @param place the file of the project a path of `by`'s report names
 * @param directory the directory of the project an absolute path of `by`'s report names, as the session's rootdir
 * @param console the console's part of the results, its text and its toolbar, which this takes the place of
 * @param select selects a test in the results tree
 */
internal class ByTestReportPanel(
    private val project: Project,
    private val properties: TestConsoleProperties,
    private val reports: ByTestRunReports,
    private val place: (String) -> VirtualFile?,
    private val directory: (String) -> VirtualFile?,
    console: JComponent,
    private val select: (SMTestProxy) -> Unit,
) : JPanel(BorderLayout()), UiDataProvider, Disposable {

    private val pages = CardLayout()
    private val body = JPanel(pages)
    private val content = Track(BorderLayout())
    private val toolbar = ActionManager.getInstance().createActionToolbar(TOOLBAR_PLACE, actions(), true)

    /** The node the right side is of; read as each test of any run finishes. */
    @Volatile
    private var selected: SMTestProxy? = null

    /** What the card shows now, as text: what Copy as Text copies. */
    private var shown: String? = null

    /** What the card drawn now holds that has to be let go of. */
    private var drawn: Disposable? = null

    private var showOutput = false
    private val redrawPending = AtomicBoolean()

    @Volatile
    private var disposed = false

    init {
        toolbar.targetComponent = this
        toolbar.component.border = JBUI.Borders.customLineBottom(JBUI.CurrentTheme.ToolWindow.borderColor())
        add(toolbar.component, BorderLayout.NORTH)
        body.add(ScrollPaneFactory.createScrollPane(content, true).apply {
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        }, CARD)
        body.add(console, CONSOLE)
        add(body, BorderLayout.CENTER)
        toolbar.component.isVisible = false
        pages.show(body, CONSOLE)
        project.messageBus.connect(this).subscribe(SMTRunnerEventsListener.TEST_STATUS, object : SMTRunnerEventsAdapter() {
            override fun onTestFinished(test: SMTestProxy) = finished(test)
            override fun onSuiteFinished(suite: SMTestProxy) = finished(suite)
            override fun onTestingFinished(testsRoot: SMTestProxy.SMRootTestProxy) = finished(testsRoot)
        })
        // an actual value accepted, from the card or from the platform's diff, changes what the card offers and where its lines are
        project.messageBus.connect(this).subscribe(ByAcceptActual.ACCEPTED, ByAcceptActual.Listener { capture ->
            val selected = selected ?: return@Listener
            if (reports.of(selected) === capture) redrawLater()
        })
    }

    /** Whether the card, or a summary, is shown, rather than the console. */
    val showsCard: Boolean get() = shown != null

    /** The card, or the summary, shown, as Copy as Text copies it; null while the console is. */
    val shownText: String? get() = shown

    /** Turns Show pytest Output on or off, as its button does. */
    @RequiresEdt
    fun showOutput(on: Boolean) {
        showOutput = on
        redraw()
    }

    /** Shows what there is of [proxy]: its card, its summary, or the console. */
    @RequiresEdt
    fun show(proxy: SMTestProxy?) {
        selected = proxy
        redraw()
    }

    @RequiresEdt
    private fun redraw() {
        drawn?.let(Disposer::dispose)
        drawn = null
        shown = null
        val proxy = selected
        val reported = reports.reported
        toolbar.component.isVisible = reported
        if (proxy == null || showOutput || !reported) {
            showConsole()
            return
        }
        val disposable = Disposer.newDisposable(this, "basedpython test card")
        drawn = disposable
        val capture = reports.of(proxy)
        // the model reads the project's files, which the EDT must not wait for
        ReadAction.nonBlocking<Any?> {
            when {
                capture != null -> ByTestCardModel.of(proxy, capture, ByAcceptActual.getInstance(project), place)
                proxy.isSuite || proxy.parent == null -> ByTestSummaryModel.of(proxy, reports, place, directory)
                else -> null
            }
        }
            // whether the actual value can be accepted is read off the file's tree
            .withDocumentsCommitted(project)
            .expireWith(disposable)
            .finishOnUiThread(ModalityState.any()) { model -> draw(model, disposable, capture) }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    /** Accepts the actual value of [capture]'s failed `==`, as the card's link does; the card is drawn again as it is written. */
    @RequiresEdt
    fun acceptActual(capture: ByTestCapture) {
        ByAcceptActual.getInstance(project).accept(capture)
    }

    private fun showConsole() {
        content.removeAll()
        pages.show(body, CONSOLE)
        toolbar.updateActionsAsync()
    }

    /** [model], a card or a summary, or the console where it is neither. */
    private fun draw(model: Any?, disposable: Disposable, capture: ByTestCapture?) {
        val view = ByTestCardView(project, disposable, select) { capture?.let(::acceptActual) }
        val card = when (model) {
            is ByTestCardModel -> view.card(model).also { shown = model.text() }
            is ByTestSummaryModel -> view.summary(model).also { shown = model.text() }
            else -> null
        }
        if (card == null) {
            showConsole()
            return
        }
        content.removeAll()
        content.add(card.apply { border = JBUI.Borders.empty(CARD_INSETS) }, BorderLayout.NORTH)
        pages.show(body, CARD)
        content.revalidate()
        content.repaint()
        toolbar.updateActionsAsync()
    }

    /** Draws the card again when [node], or a node under what it is of, finished: it has more to show. */
    private fun finished(node: SMTestProxy) {
        val selected = selected ?: return
        var at: SMTestProxy? = node
        while (at != null && at !== selected) at = at.parent
        if (at == null) return
        redrawLater()
    }

    /** Draws the card again, once however often it is asked for before it is. */
    private fun redrawLater() {
        if (!redrawPending.compareAndSet(false, true)) return
        ApplicationManager.getApplication().invokeLater({
            redrawPending.set(false)
            redraw()
        }, { disposed })
    }

    override fun uiDataSnapshot(sink: DataSink) {
        val proxy = selected ?: return
        sink[AbstractTestProxy.DATA_KEY] = proxy
        sink[CommonDataKeys.PROJECT] = project
        sink.lazy(Location.DATA_KEY) { proxy.getLocation(project, properties.scope) }
        sink.lazy(CommonDataKeys.NAVIGATABLE) { proxy.getLocation(project, properties.scope)?.openFileDescriptor as? Navigatable }
    }

    private fun actions(): DefaultActionGroup {
        val manager = ActionManager.getInstance()
        val group = DefaultActionGroup()
        // the platform's own, as the results tree's menu has them: a configuration from the test's location
        listOfNotNull(manager.getAction(RUN_CONTEXT), manager.getAction(DEBUG_CONTEXT), manager.getAction(IdeActions.ACTION_EDIT_SOURCE)).forEach(group::add)
        group.addSeparator()
        group.add(CopyAsText())
        group.add(ShowOutput())
        return group
    }

    private inner class CopyAsText : DumbAwareAction(
        BasedPythonBundle.messagePointer("card.copy"),
        BasedPythonBundle.messagePointer("card.copy.description"),
        AllIcons.Actions.Copy,
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = shown != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            shown?.let { CopyPasteManager.getInstance().setContents(StringSelection(it)) }
        }
    }

    private inner class ShowOutput : DumbAwareToggleAction(
        BasedPythonBundle.messagePointer("card.showOutput"),
        BasedPythonBundle.messagePointer("card.showOutput.description"),
        AllIcons.Debugger.Console,
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = showOutput

        override fun setSelected(e: AnActionEvent, state: Boolean) = showOutput(state)
    }

    override fun dispose() {
        disposed = true
        drawn?.let(Disposer::dispose)
        drawn = null
    }

    /** A panel as wide as the scroll pane it is in, and as tall as it needs, so the card's text wraps to it. */
    private class Track(layout: BorderLayout) : JPanel(layout), Scrollable {
        override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
        override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = JBUI.scale(UNIT_INCREMENT)
        override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
            if (orientation == SwingConstants.VERTICAL) visibleRect.height else visibleRect.width

        override fun getScrollableTracksViewportWidth(): Boolean = true
        override fun getScrollableTracksViewportHeight(): Boolean = false
    }

    companion object {
        const val TOOLBAR_PLACE = "BasedPythonTestCard"
        private const val CARD = "card"
        private const val CONSOLE = "console"
        private const val CARD_INSETS = 8
        private const val UNIT_INCREMENT = 16

        /** The platform's Run and Debug of the configuration a context makes, as the results tree's menu has them. */
        private const val RUN_CONTEXT = "RunClass"
        private const val DEBUG_CONTEXT = "DebugClass"
    }
}
