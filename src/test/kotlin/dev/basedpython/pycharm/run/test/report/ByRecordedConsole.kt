package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.TestStateStorage
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.filters.HyperlinkInfo
import com.intellij.execution.process.NopProcessHandler
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.testframework.Printable
import com.intellij.execution.testframework.Printer
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.util.ui.UIUtil
import dev.basedpython.pycharm.run.ByProcessHandler
import dev.basedpython.pycharm.run.model.ByReplies
import dev.basedpython.pycharm.run.test.ByTestConfiguration
import dev.basedpython.pycharm.run.test.ByTestConfigurationType
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import java.awt.Component
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.Files
import com.intellij.ui.components.ActionLink
import javax.swing.JEditorPane
import javax.swing.JLabel
import javax.swing.text.JTextComponent

/**
 * A recorded run of `by`'s reporter ([ByReplies.pytestReport]) through the test configuration's own
 * console, as a run of it would go: the probe's files in [fixture]'s project, the run's output fed to
 * the console the configuration builds, until the platform has kept each test's result.
 */
internal class ByRecordedConsole(
    private val fixture: CodeInsightTestFixture,
    val recording: ByReplies.TeamcityRun = ByReplies.pytestReport(),
    private val testFilePath: String = TEST_FILE,
    private val lastFilePath: String = testFilePath,
    private val sources: (String) -> Boolean = { it.endsWith(".py") },
    /** The charset each file the probe holds in one of its own is written in, as the recording names it; UTF-8 otherwise. */
    private val charsets: Map<String, Charset> = emptyMap(),
) {

    private val project get() = fixture.project

    val configuration by lazy {
        ByTestConfigurationType.getInstance().configurationFactories.single().createTemplateConfiguration(project) as ByTestConfiguration
    }

    lateinit var console: SMTRunnerConsoleView
        private set

    lateinit var testFile: VirtualFile
        private set

    /** The probe's files, by the paths the run named them by. */
    lateinit var files: Map<String, VirtualFile>
        private set

    /** The run's reports, as its console properties keep them. */
    val reports: ByTestRunReports get() = (console.properties as ByReportedRun).reports

    /** The probe's files, at the paths the run named them by. */
    fun addProbe() {
        files = recording.files.filterKeys(sources).mapValues { (path, text) ->
            val file = fixture.addFileToProject(path, text).virtualFile
            charsets[path]?.let { charset ->
                // its bytes as the run read them, which the platform then reads as the file's own charset says
                WriteAction.runAndWait<IOException> { file.setBinaryContent(text.toByteArray(charset)) }
                FileDocumentManager.getInstance().reloadFiles(file)
            }
            file
        }
        testFile = files.getValue(testFilePath)
    }

    /**
     * [output], what the run wrote with the project's root at `/probe`, through a console the
     * configuration made, until the platform has kept [last]'s result; [edit] changes each line first.
     *
     * [fromProcess]: as a process writes it, its bytes UTF-8, as `by` writes them, read by the process
     * handler a `by` run has ([ByProcessHandler]) in the charset `by`'s command line has, UTF-8
     * ([dev.basedpython.pycharm.run.byCommandLine]); otherwise each line is handed to the console as text.
     */
    fun run(
        output: (String) -> String = recording::output,
        last: String = LAST_TEST,
        edit: (String) -> String = { it },
        console: (SMTRunnerConsoleView) -> SMTRunnerConsoleView = { it },
        fromProcess: Boolean = false,
    ): SMTestProxy.SMRootTestProxy {
        val root = testFile.path.removeSuffix("/$testFilePath")
        val properties = configuration.testConsoleProperties(configuration, DefaultRunExecutor.getRunExecutorInstance(), null, projectPaths = true)
        val lines = output(root).lineSequence().map { edit(it) + "\n" }
        val handler = if (fromProcess) {
            val written = Files.createTempFile("by-run", ".txt")
            Disposer.register(fixture.testRootDisposable) { Files.deleteIfExists(written) }
            Files.write(written, lines.joinToString("").toByteArray(Charsets.UTF_8))
            ByProcessHandler(GeneralCommandLine("cat", written.toString()).withCharset(Charsets.UTF_8), finishesOnItsOwn = { true })
        } else {
            NopProcessHandler()
        }
        this.console = console(ByTestConsoleView.createAndAttach("pytest (by)", handler, properties) as SMTRunnerConsoleView)
        Disposer.register(fixture.testRootDisposable, this.console)
        handler.startNotify()
        if (handler is NopProcessHandler) {
            for (line in lines) handler.notifyTextAvailable(line, ProcessOutputTypes.STDOUT)
            handler.destroyProcess()
        }
        val tree = this.console.resultsViewer.testsRootNode
        val storage = TestStateStorage.getInstance(project)
        val key = ByTestKeys.of(project, files.getValue(lastFilePath), last)
        PlatformTestUtil.waitWithEventsDispatching("the run's results should be kept", { !tree.isInProgress && storage.getState(key) != null }, 10)
        return tree
    }

    /**
     * Selects [proxy] in the results tree, as a click does, until [shown]: again while the results select
     * another of themselves, as they do as the run ends.
     */
    fun select(proxy: SMTestProxy, shown: () -> Boolean) {
        val viewer = console.resultsViewer
        var polls = 0
        viewer.selectAndNotify(proxy)
        PlatformTestUtil.waitWithEventsDispatching("the selection should be shown", {
            // a card is drawn a while after it is selected, so another selection is not made at once
            if (!shown() && ++polls % RESELECT_EVERY == 0) viewer.selectAndNotify(proxy)
            shown()
        }, 10)
    }

    /** Forgets what the platform kept of the probe's tests: the light project, and so its storage, outlives a test. */
    fun forget() {
        val storage = TestStateStorage.getInstance(project)
        if (!::files.isInitialized) return
        val names = files.keys.map { it.substringAfterLast('/') }
        storage.keys.filter { key -> names.any { it in key } }.forEach(storage::removeState)
    }

    companion object {
        const val TEST_FILE = "tests/test_report.py"

        /** The last test of the report's probe, whose result the platform keeps last. */
        const val LAST_TEST = "test_sub_kinds"

        /** How many polls a selection is given to be drawn before it is made again. */
        private const val RESELECT_EVERY = 50

        /**
         * The text of each text component of the card drawn now, its explanations, notes and diff, but not of
         * the console it hides: a comment's as its document reads, without the lines around it.
         */
        fun ByTestReportPanel.drawnTexts(): List<String> =
            UIUtil.uiTraverser(this).traverse().filter(JTextComponent::class.java)
                .filter { text -> generateSequence<Component>(text) { it.parent }.takeWhile { it !== this }.all { it.isVisible } }
                .map { text -> text.document.getText(0, text.document.length).let { if (text is JEditorPane) it.trim() else it } }
                .toList()

        /** Each component of the card drawn now of [type] that shows, but not of the console it hides. */
        private fun <T : Component> ByTestReportPanel.drawn(type: Class<T>): List<T> =
            UIUtil.uiTraverser(this).traverse().filter(type)
                .filter { component -> generateSequence<Component>(component) { it.parent }.takeWhile { it !== this }.all { it.isVisible } }
                .toList()

        /** The text of each label of the card drawn now: a chip's, a title's, a value's. */
        fun ByTestReportPanel.drawnLabels(): List<String> = drawn(JLabel::class.java).mapNotNull { it.text }

        /** The label of the card drawn now that says [text]. */
        fun ByTestReportPanel.drawnLabel(text: String): JLabel = drawn(JLabel::class.java).single { it.text == text }

        /** The text of each link of the card drawn now. */
        fun ByTestReportPanel.drawnLinks(): List<String> = drawn(ActionLink::class.java).map { it.text }

        fun SMTestProxy.find(name: String): SMTestProxy = allTests.filterIsInstance<SMTestProxy>().single { it.name == name }

        /** What the console shows of [this] when it is selected. */
        fun SMTestProxy.printed(): String {
            val out = StringBuilder()
            printOn(object : Printer {
                override fun print(text: String, contentType: ConsoleViewContentType) {
                    out.append(text)
                }

                override fun onNewAvailable(printable: Printable) = printable.printOn(this)
                override fun printHyperlink(text: String, info: HyperlinkInfo?) {
                    out.append(text)
                }

                override fun mark() = Unit
            })
            return out.toString()
        }
    }
}
