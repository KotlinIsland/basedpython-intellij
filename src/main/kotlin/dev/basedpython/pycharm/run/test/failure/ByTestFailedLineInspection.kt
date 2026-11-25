package dev.basedpython.pycharm.run.test.failure

import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.execution.ExecutorRegistry
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.TestStateStorage
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionUtil
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Iconable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.XDebuggerUtil
import com.intellij.xdebugger.breakpoints.XLineBreakpoint
import com.intellij.xml.util.XmlStringUtil
import dev.basedpython.pycharm.debug.ByBreakpointProperties
import dev.basedpython.pycharm.debug.ByLineBreakpointType
import dev.basedpython.pycharm.lang.dialect.BasedPythonSources
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.declarationOf
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.run.test.tree.ByTestSources
import dev.basedpython.pycharm.run.testmarker.ByTestResults
import dev.basedpython.pycharm.util.BasedPythonBundle
import javax.swing.Icon

/**
 * Marks the line a test failed on, as Kotlin's and Java's `TestFailedLineInspection` does: the statement
 * in the test that failed — its assert, or its call that failed further down — with the first line of
 * what it failed with, all of it on hover, and fixes to run and to debug the test again. And the deepest
 * line of the project's own code it failed in, the assert in a helper of another module, in that file.
 *
 * Read from the record the platform keeps of each test's last run, `TestStateStorage`, under the test's
 * key ([ByTestKeys]), where the run's console properties put the failure's lines ([ByTestStackTraces]);
 * which records have a line in a file is [ByTestFailedLines]', which also keeps each mark on its statement
 * as the file is edited. A test that passed since has a record that says so, and nothing is marked. Nor
 * is a test `by` says the file no longer declares, whose record outlives it.
 *
 * In a file `by` serves, `.by` and a `.py` treated as basedpython; an inspection, so it can be turned
 * off or given another severity, as the platform's is.
 */
internal class ByTestFailedLineInspection : LocalInspectionTool() {

    override fun checkFile(file: PsiFile, manager: InspectionManager, isOnTheFly: Boolean): Array<ProblemDescriptor>? {
        val virtualFile = file.virtualFile ?: return null
        if (!BasedPythonSources.isOwnedSource(virtualFile)) return null
        val project = file.project
        val document = file.viewProvider.document ?: return null
        val lines = ByTestFailedLines.getInstance(project)
        val path = ByTestKeys.pathOf(project, virtualFile)
        val urls = lines.keysFor(path)
        if (urls.isEmpty()) return null
        val storage = TestStateStorage.getInstance(project)
        val track = isOnTheFly && FileEditorManager.getInstance(project).isFileOpen(virtualFile)
        val problems = ArrayList<ProblemDescriptor>()
        for (url in urls) {
            val key = ByTestKeys.parseUrl(url) ?: continue
            val record = storage.getState(url)
            if (record == null || !ByTestResults.failed(record)) {
                lines.ran(url, null, null)
                lines.forget(virtualFile, url)
                continue
            }
            val inTest = key.path == path
            if (!declared(project, key, if (inTest) virtualFile else null)) continue
            val top = ByFailedLine.parseFrameLine(record.topStacktraceLine)?.takeIf { it.first == path }?.second
            val at = lines.linesIn(virtualFile, document, url, record, record.failedLine.takeIf { inTest && it > 0 }, top, track)
            val test = Failure(url, key.id ?: key.path.substringAfterLast('/'), record.errorMessage)
            at.failed?.let { problem(file, manager, isOnTheFly, it, test, deeper = false) }?.let(problems::add)
            at.top?.takeIf { it != at.failed }?.let { problem(file, manager, isOnTheFly, it, test, deeper = !inTest || at.failed != null) }?.let(problems::add)
        }
        return problems.toTypedArray()
    }

    /** A failed test: its key, its name, and what it failed with. */
    private class Failure(val url: String, val name: String, val message: String?)

    /**
     * Whether the test [key] names is still declared, as `by/testItems` says of its file: of [inFile],
     * the file inspected, as it stands, and of another file what the project-wide answer said, which is
     * never waited for. A file `by` has said nothing of keeps its marks: not known is not gone.
     */
    private fun declared(project: Project, key: ByTestKeys.Key, inFile: VirtualFile?): Boolean {
        val id = key.id ?: return true
        val model = ByProgramModel.getInstance(project)
        val items = if (inFile != null) model.testItems(inFile) else ByTestKeys.file(project, key)?.let { model.projectTests()?.byFile?.get(it) }
        return items == null || items.declarationOf(id) != null
    }

    private fun problem(file: PsiFile, manager: InspectionManager, isOnTheFly: Boolean, line: Int, test: Failure, deeper: Boolean): ProblemDescriptor? {
        val document = file.viewProvider.document ?: return null
        val range = ByTestFailedLines.statement(document, line) ?: return null
        val message = test.message?.trim()?.takeIf { it.isNotEmpty() }
        val first = message?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim() ?: BasedPythonBundle.message("testFailedLine.failed")
        val description = if (deeper) BasedPythonBundle.message("testFailedLine.inTest", test.name, first) else first
        // the whole message, its lines and pytest's alignment of them kept
        val shown = (if (deeper) listOf(BasedPythonBundle.message("testFailedLine.inTest.tooltip", test.name)) else emptyList()) +
            (message ?: first).lines()
        val tooltip = XmlStringUtil.wrapInHtml(shown.joinToString("<br>") { XmlStringUtil.escapeString(it).replace(" ", "&nbsp;") })
        val fixes = if (isOnTheFly) arrayOf<LocalQuickFix>(ByRerunFailedTestFix(test.url, test.name, debug = true), ByRerunFailedTestFix(test.url, test.name, debug = false)) else LocalQuickFix.EMPTY_ARRAY
        return manager.createProblemDescriptor(file, range, description, ProblemHighlightType.GENERIC_ERROR_OR_WARNING, tooltip, isOnTheFly, *fixes)
            .apply { setTextAttributes(CodeInsightColors.RUNTIME_ERROR) }
    }
}

/**
 * Runs, or debugs, a failed test again, through the configuration its gutter icon runs it by: what the
 * producers make of the test's own name ([dev.basedpython.pycharm.run.ByTestFromFileProducer]), an
 * existing configuration when there is one, a temporary one otherwise. A case `by` names no row for runs
 * as its function, as its icon does.
 *
 * Debugging also puts a line breakpoint on the line marked, as Java's does, when there is none there, so
 * the run stops where it failed.
 */
private class ByRerunFailedTestFix(private val url: String, private val testName: String, private val debug: Boolean) : LocalQuickFix, Iconable {

    private val executorId: String get() = if (debug) DefaultDebugExecutor.EXECUTOR_ID else DefaultRunExecutor.EXECUTOR_ID

    override fun getName(): String =
        BasedPythonBundle.message(if (debug) "testFailedLine.debug" else "testFailedLine.run", testName)

    override fun getFamilyName(): String =
        BasedPythonBundle.message(if (debug) "testFailedLine.debug.family" else "testFailedLine.run.family")

    override fun startInWriteAction(): Boolean = false

    override fun getIcon(flags: Int): Icon? = ExecutorRegistry.getInstance().getExecutorById(executorId)?.icon

    override fun generatePreview(project: Project, previewDescriptor: ProblemDescriptor): IntentionPreviewInfo =
        IntentionPreviewInfo.Html(BasedPythonBundle.message(if (debug) "testFailedLine.debug.preview" else "testFailedLine.run.preview"))

    /**
     * What to run is asked of every producer, the JVM's too, which read indexes: in the background, as
     * the gutter's action asks them, and only the run itself on the EDT.
     */
    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
        val executor = ExecutorRegistry.getInstance().getExecutorById(executorId) ?: return
        val file = descriptor.psiElement?.containingFile?.virtualFile
        val line = descriptor.lineNumber
        ReadAction.nonBlocking<Prepared?> {
            val run = ByFailedTestRuns.find(project, url) ?: return@nonBlocking null
            val type = XDebuggerUtil.getInstance().findBreakpointType(ByLineBreakpointType::class.java)
            Prepared(run, file?.takeIf { debug && type.canPutAt(it, line, project) })
        }
            .expireWith(ByTestFailedLines.getInstance(project))
            .finishOnUiThread(ModalityState.nonModal()) { prepared ->
                prepared ?: return@finishOnUiThread
                if (prepared.run.made) RunManager.getInstance(project).setTemporaryConfiguration(prepared.run.settings)
                prepared.breakAt?.let { breakpoint(project, it, line) }
                ExecutionUtil.runConfiguration(prepared.run.settings, executor)
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    /** What a fix runs, and the file to stop in at the line marked, when it debugs and a breakpoint can go there. */
    private class Prepared(val run: ByFailedTestRuns.Run, val breakAt: VirtualFile?)

    private fun breakpoint(project: Project, file: VirtualFile, line: Int) {
        val type = XDebuggerUtil.getInstance().findBreakpointType(ByLineBreakpointType::class.java)
        val breakpoints = XDebuggerManager.getInstance(project).breakpointManager
        val there = breakpoints.findBreakpointsAtLine<XLineBreakpoint<ByBreakpointProperties>, ByBreakpointProperties>(type, file, line)
        if (there.isEmpty()) breakpoints.addLineBreakpoint(type, file.url, line, type.createBreakpointProperties(file, line))
    }
}

/** How a failed test is run again. */
internal object ByFailedTestRuns {

    /** A configuration to run, and whether it was [made] for this rather than found. */
    class Run(val settings: RunnerAndConfigurationSettings, val made: Boolean)

    /**
     * The configuration that runs the test [url] names, from a context at its name as its gutter icon
     * makes it: an existing one when there is one, else one made now. Asks every producer, so not on
     * the EDT.
     */
    @RequiresBackgroundThread
    @RequiresReadLock
    fun find(project: Project, url: String): Run? {
        val context = context(project, url) ?: return null
        context.findExisting()?.let { return Run(it, made = false) }
        return context.configuration?.let { Run(it, made = true) }
    }

    /** A context at the name of the test [url] names, where its gutter icon is. */
    fun context(project: Project, url: String): ConfigurationContext? {
        val key = ByTestKeys.parseUrl(url) ?: return null
        val file = ByTestKeys.file(project, key) ?: return null
        val psiFile = PsiManager.getInstance(project).findFile(file) ?: return null
        val place = ByTestSources.place(project, file, key.id)
        return ConfigurationContext(psiFile.findElementAt(place.offset) ?: psiFile)
    }
}
