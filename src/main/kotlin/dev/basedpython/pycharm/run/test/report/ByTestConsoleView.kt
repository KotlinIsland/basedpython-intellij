package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.testframework.TestConsoleProperties
import com.intellij.execution.testframework.TestFrameworkRunningModel
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.execution.testframework.sm.runner.ui.TestResultsViewer
import com.intellij.execution.testframework.ui.BaseTestsOutputConsoleView
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Disposer
import java.awt.BorderLayout
import javax.swing.JComponent

/**
 * The results of a run `by`'s reporter can speak for: the platform's, with the console's part of them,
 * right of the tree, in a [ByTestReportPanel], which shows the selected test's failure card, or a summary,
 * in its place, and the console itself a click away.
 *
 * The platform builds the results, and takes their right side as the console's component, so the
 * console's part, its text and its toolbar, is moved into the panel once the platform has laid it out.
 * Where that part is not where it is looked for, the results stay the platform's, and say so in the log.
 */
internal class ByTestConsoleView(properties: TestConsoleProperties, splitterProperty: String) :
    SMTRunnerConsoleView(properties, splitterProperty) {

    /** What shows the card, once the results are laid out; null where the console stays as it is. */
    var reportPanel: ByTestReportPanel? = null
        private set

    override fun initUI() {
        super.initUI()
        val run = properties as? ByReportedRun ?: return
        val part = console.component.parent as? JComponent
        val around = part?.parent as? JComponent
        val constraint = (around?.layout as? BorderLayout)?.getConstraints(part)
        if (part == null || around == null || constraint == null) {
            LOG.warn("the console's part of the results is not where it is looked for, so the test card is not shown: ${console.component.parent}")
            return
        }
        val viewer = resultsViewer
        val panel = ByTestReportPanel(properties.project, properties, run.reports, run::file, run::directory, part) { viewer.selectAndNotify(it) }
        Disposer.register(this, panel)
        around.remove(part)
        around.add(panel, constraint)
        around.revalidate()
        reportPanel = panel
        viewer.addEventsListener(object : TestResultsViewer.EventsListener {
            override fun onSelected(selectedTestProxy: SMTestProxy?, viewer: TestResultsViewer, model: TestFrameworkRunningModel) {
                panel.show(selectedTestProxy)
            }
        })
    }

    companion object {
        private val LOG = logger<ByTestConsoleView>()

        /**
         * The console of a run of [framework], attached to [handler]: one that shows the test card where
         * [properties] keep what `by`'s reporter says ([ByReportedRun]), and the platform's own otherwise.
         */
        fun createAndAttach(framework: String, handler: ProcessHandler, properties: TestConsoleProperties): BaseTestsOutputConsoleView {
            if (properties !is ByReportedRun) return SMTestRunnerConnectionUtil.createAndAttachConsole(framework, handler, properties)
            val console = ByTestConsoleView(properties, SMTestRunnerConnectionUtil.getSplitterPropertyName(framework))
            SMTestRunnerConnectionUtil.initConsoleView(console, framework)
            console.attachToProcess(handler)
            return console
        }
    }
}
