package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.TestStateStorage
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
import dev.basedpython.pycharm.run.model.ByReplies
import dev.basedpython.pycharm.run.test.ByTestConfiguration
import dev.basedpython.pycharm.run.test.ByTestConfigurationType
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import java.io.IOException
import java.nio.charset.Charset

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
     */
    fun run(
        output: (String) -> String = recording::output,
        last: String = LAST_TEST,
        edit: (String) -> String = { it },
        console: (SMTRunnerConsoleView) -> SMTRunnerConsoleView = { it },
    ): SMTestProxy.SMRootTestProxy {
        val root = testFile.path.removeSuffix("/$testFilePath")
        val properties = configuration.testConsoleProperties(configuration, DefaultRunExecutor.getRunExecutorInstance(), null, projectPaths = true)
        val handler = NopProcessHandler()
        this.console = console(ByTestConsoleView.createAndAttach("pytest (by)", handler, properties) as SMTRunnerConsoleView)
        Disposer.register(fixture.testRootDisposable, this.console)
        handler.startNotify()
        for (line in output(root).lineSequence()) handler.notifyTextAvailable(edit(line) + "\n", ProcessOutputTypes.STDOUT)
        handler.destroyProcess()
        val tree = this.console.resultsViewer.testsRootNode
        val storage = TestStateStorage.getInstance(project)
        val key = ByTestKeys.of(project, files.getValue(lastFilePath), last)
        PlatformTestUtil.waitWithEventsDispatching("the run's results should be kept", { !tree.isInProgress && storage.getState(key) != null }, 10)
        return tree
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
        const val LAST_TEST = "test_call_and_cut_teardown"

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
