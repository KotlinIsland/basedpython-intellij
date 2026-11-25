package dev.basedpython.pycharm.lsp.vision

import com.intellij.codeInsight.codeVision.CodeVisionAnchorKind
import com.intellij.codeInsight.codeVision.CodeVisionEntry
import com.intellij.codeInsight.codeVision.CodeVisionProvider
import com.intellij.codeInsight.codeVision.CodeVisionRelativeOrdering
import com.intellij.codeInsight.codeVision.CodeVisionState
import com.intellij.codeInsight.codeVision.settings.CodeVisionGroupSettingProvider
import com.intellij.codeInsight.codeVision.ui.model.TextCodeVisionEntry
import com.intellij.execution.testframework.TestConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.execution.ui.RunContentManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.util.BaseListPopupStep
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.util.getRangeInDocument
import com.intellij.ui.awt.RelativePoint
import dev.basedpython.pycharm.lang.dialect.BasedPythonSources
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByTestItem
import dev.basedpython.pycharm.run.model.walk
import dev.basedpython.pycharm.run.test.history.ByRunUntilFailure
import dev.basedpython.pycharm.run.test.history.ByTestHistory
import dev.basedpython.pycharm.run.test.history.ByTestHistoryTexts
import dev.basedpython.pycharm.run.test.history.ByTestRun
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.util.BasedPythonBundle
import org.jetbrains.annotations.Nls
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo

/**
 * The code vision above each test of a file `by` serves, drawn from the IDE's own runs of it
 * ([ByTestHistory]), saying only what its gutter icon cannot: *12 ms, 2 min ago*, how long its last run
 * took and when ([ByLastRunCodeVisionProvider]), and *failed 3 of last 10 · run until it fails* for a
 * test whose recent runs both passed and failed ([ByFlakyCodeVisionProvider]). A test never run here has
 * neither. A parametrized test's line sums its cases, run by run, and a case has none of its own.
 *
 * Not daemon-bound, unlike `by`'s counts ([ByCountsCodeVisionProvider]): what it says changes when a run
 * ends and as time passes, neither of which edits anything, and the platform runs a daemon-bound provider
 * only in a highlighting pass. So [ByTestHistory] has the code vision host work out these two again when a
 * run ends and as the ages go stale, which asks nothing of `by` nor of the other providers.
 *
 * First on the line, the run before what applies to the test, as the agreed mockup has it:
 * `12 ms, 2 min ago   failed 3 of last 10 · run until it fails   autouse: …`. Both under one switch,
 * *Test run history* under *Settings | Editor | Inlay Hints | Code vision* ([ByTestHistoryCodeVisionSettings]).
 *
 * As with the counts, an entry is the platform's own [TextCodeVisionEntry], holding only platform objects,
 * since the platform keeps it after this plugin unloads; its text is worked out here, never while painting.
 */
internal sealed class ByTestHistoryCodeVisionProvider : CodeVisionProvider<Unit> {

    override val defaultAnchor: CodeVisionAnchorKind get() = CodeVisionAnchorKind.Default
    override val groupId: String get() = ByTestHistoryCodeVision.GROUP_ID

    override fun precomputeOnUiThread(editor: Editor) = Unit

    override fun computeCodeVision(editor: Editor, uiData: Unit): CodeVisionState {
        val project = editor.project ?: return READY_EMPTY
        if (project.isDefault) return READY_EMPTY
        val history = ByTestHistory.getInstance(project)
        // nothing has run: nothing to say, and no reason to ask `by` where the tests are
        if (history.isEmpty) return READY_EMPTY
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return READY_EMPTY
        if (!BasedPythonSources.isOwnedSource(file)) return READY_EMPTY
        // waited for here, off the EDT and outside a read action
        val items = ByProgramModel.getInstance(project).testItems(file) ?: return READY_EMPTY
        val now = System.currentTimeMillis()
        return CodeVisionState.Ready(runReadActionBlocking { entries(project, file, editor.document, items, now) })
    }

    /** An entry over each test of [items] in [file] that has something to say, as [document] is now. */
    internal fun entries(project: Project, file: VirtualFile, document: Document, items: List<ByTestItem>, now: Long): List<Pair<TextRange, CodeVisionEntry>> {
        val history = ByTestHistory.getInstance(project)
        // what of the file has run, asked once for all its tests
        val ran = history.keysUnder(ByTestKeys.of(project, file, null) + "::")
        if (ran.isEmpty()) return emptyList()
        return items.walk().filter { !it.isClass && !it.isCase }.mapNotNull { test ->
            val range = test.range?.let { getRangeInDocument(document, it) } ?: return@mapNotNull null
            val key = ByTestKeys.of(project, file, test.id)
            val keys = listOf(key) + casesOf(test, key, ran) { ByTestKeys.of(project, file, it.id) }
            val runs = history.runsOf(keys)
            val entry = entry(project, key, runs, now) ?: return@mapNotNull null
            entry.putUserData(TEST_NAME, test.name)
            entry.putUserData(TEST_KEYS, keys)
            test.selectionRange?.let { getRangeInDocument(document, it) }?.let { entry.putUserData(NAME_MARKER, document.createRangeMarker(it)) }
            range to entry
        }.toList()
    }

    /**
     * The keys of [test]'s cases: those `by` names, and any case of it that ran, `<key>[…]`, which is what
     * pytest names a case whether or not `by` named it (measured: a `by` from main gave a parametrized
     * function of a `.py` no cases, and its run reported `test_cases[1]` and `test_cases[2]`).
     */
    private fun casesOf(test: ByTestItem, key: String, ran: List<String>, keyOf: (ByTestItem) -> String): List<String> {
        val named = test.runnableChildren.filter { it.isCase }.map(keyOf)
        val run = ran.filter { it.startsWith("$key[") }
        return (named + run).distinct()
    }

    /** What this provider says of the test [key] names, run [runs] times, oldest first; null for nothing. */
    protected abstract fun entry(project: Project, key: String, runs: List<ByTestRun>, now: Long): TextCodeVisionEntry?

    companion object {
        private val READY_EMPTY = CodeVisionState.Ready(emptyList())

        internal val TEST_NAME = Key.create<String>("basedpython.testHistory.name")

        /** The test's key, then its cases'. */
        internal val TEST_KEYS = Key.create<List<String>>("basedpython.testHistory.keys")

        /** Where the test's name is, as edits move it: what a run of it starts from. */
        internal val NAME_MARKER = Key.create<RangeMarker>("basedpython.testHistory.nameMarker")

        /** The run the last-run entry tells of. */
        internal val RUN_ID = Key.create<Long>("basedpython.testHistory.runId")
    }
}

/**
 * *12 ms, 2 min ago* above a test that has run here. A click selects the test in that run's tab when the
 * tab is still open, and lists its recent runs when it is not.
 */
internal class ByLastRunCodeVisionProvider : ByTestHistoryCodeVisionProvider() {

    override val id: String get() = ByTestHistoryCodeVision.LAST_RUN_ID
    override val name: String get() = BasedPythonBundle.message("code.vision.testHistory.lastRun.name")
    /**
     * First, and before `by`'s usages by name: the platform's sort gives *first* no hold over a provider
     * with no ordering of its own, and *no usages* came first on a test's line with *first* alone
     * (measured in IntelliJ IDEA 263.8311.30).
     */
    override val relativeOrderings: List<CodeVisionRelativeOrdering>
        get() = listOf(
            CodeVisionRelativeOrdering.CodeVisionRelativeOrderingFirst,
            CodeVisionRelativeOrdering.CodeVisionRelativeOrderingBefore(ByUsagesCodeVisionProvider.ID),
        )

    override fun entry(project: Project, key: String, runs: List<ByTestRun>, now: Long): TextCodeVisionEntry? {
        val last = runs.lastOrNull() ?: return null
        return TextCodeVisionEntry(ByTestHistoryTexts.lastRun(last, now), id).also { it.putUserData(RUN_ID, last.runId) }
    }

    override fun handleClick(editor: Editor, textRange: TextRange, entry: CodeVisionEntry) {
        val project = editor.project ?: return
        val keys = entry.getUserData(TEST_KEYS) ?: return
        val name = entry.getUserData(TEST_NAME) ?: return
        val runId = entry.getUserData(RUN_ID)
        if (runId != null && selectInTab(project, runId, keys)) return
        showRuns(editor, name, ByTestHistory.getInstance(project).runsOf(keys))
    }

    /**
     * Selects the test [keys] name — the test, else the first of its cases the tab shows — in the tab of
     * run [runId], and brings that tab forward; false when no open tab holds that run, or the tab hides
     * all of them.
     *
     * The results tree hides passed tests unless *Show Passed* is on, and it is off by default (measured
     * in IntelliJ IDEA 263.8311.30: a passing test asked for was not selected, the root stayed). So a
     * test that passed is selected only where the tab shows passed tests, and its recent runs are listed
     * where it does not, rather than a tab with nothing selected.
     */
    private fun selectInTab(project: Project, runId: Long, keys: List<String>): Boolean {
        val root = ByTestHistory.getInstance(project).rootOf(runId) ?: return false
        val manager = RunContentManager.getInstance(project)
        for (descriptor in manager.allDescriptors) {
            val viewer = (descriptor.executionConsole as? SMTRunnerConsoleView)?.resultsViewer ?: continue
            if (viewer.testsRootNode !== root) continue
            val tests = root.allTests
            val proxy = keys.asSequence()
                .flatMap { key -> tests.asSequence().filter { it.locationUrl == key } }
                .firstOrNull { shown(it, viewer.properties) }
                ?: return false
            val toolWindow = manager.getToolWindowByDescriptor(descriptor)
            manager.selectRunContent(descriptor)
            toolWindow?.activate(null)
            viewer.selectAndNotify(proxy)
            return true
        }
        return false
    }

    /** Whether the results tree shows [test], as its *Show Passed* and *Show Ignored* filters leave it. */
    private fun shown(test: SMTestProxy, properties: TestConsoleProperties): Boolean = when {
        test.isDefect -> true
        test.isIgnored -> !TestConsoleProperties.HIDE_IGNORED_TEST.value(properties)
        else -> !TestConsoleProperties.HIDE_PASSED_TESTS.value(properties)
    }

    /** The test's recent runs, newest first, where it was clicked. */
    private fun showRuns(editor: Editor, name: String, runs: List<ByTestRun>) {
        if (runs.isEmpty()) return
        val now = System.currentTimeMillis()
        val lines = runs.reversed().map { ByTestHistoryTexts.listed(it, now) }
        val step = object : BaseListPopupStep<String>(BasedPythonBundle.message("testHistory.runs.title", name), lines) {
            override fun isSelectable(value: String?): Boolean = false
        }
        val popup = JBPopupFactory.getInstance().createListPopup(step)
        val pointer = if (GraphicsEnvironment.isHeadless()) null else MouseInfo.getPointerInfo()?.location
        if (pointer != null) popup.show(RelativePoint.fromScreen(pointer)) else popup.showInBestPositionFor(editor)
    }
}

/**
 * *failed 3 of last 10 · run until it fails* above a test whose recent runs both passed and failed; and,
 * while it is being run until it fails, which run it is on, *run 4 of 100 until it fails · stop*. A click
 * starts that, or stops it.
 */
internal class ByFlakyCodeVisionProvider : ByTestHistoryCodeVisionProvider() {

    override val id: String get() = ByTestHistoryCodeVision.FLAKY_ID
    override val name: String get() = BasedPythonBundle.message("code.vision.testHistory.flaky.name")
    override val relativeOrderings: List<CodeVisionRelativeOrdering>
        get() = listOf(CodeVisionRelativeOrdering.CodeVisionRelativeOrderingAfter(ByTestHistoryCodeVision.LAST_RUN_ID))

    override fun entry(project: Project, key: String, runs: List<ByTestRun>, now: Long): TextCodeVisionEntry? {
        val repeat = ByRunUntilFailure.getInstance(project).repeating(key)
        val text = if (repeat != null) {
            ByTestHistoryTexts.repeating(repeat.run.coerceAtLeast(1), ByRunUntilFailure.CAP)
        } else {
            ByTestHistoryTexts.flaky(runs) ?: return null
        }
        return TextCodeVisionEntry(text, id)
    }

    override fun handleClick(editor: Editor, textRange: TextRange, entry: CodeVisionEntry) {
        val project = editor.project ?: return
        val key = entry.getUserData(TEST_KEYS)?.firstOrNull() ?: return
        val name = entry.getUserData(TEST_NAME) ?: return
        val marker = entry.getUserData(NAME_MARKER)?.takeIf { it.isValid } ?: return
        val repeats = ByRunUntilFailure.getInstance(project)
        if (repeats.repeating(key) != null) repeats.stop(key) else repeats.start(key, name, marker)
    }
}

/** *Test run history* in the code vision settings: one switch for both lines. */
internal class ByTestHistoryCodeVisionSettings : CodeVisionGroupSettingProvider {
    override val groupId: String get() = ByTestHistoryCodeVision.GROUP_ID
    override val groupName: @Nls String get() = BasedPythonBundle.message("code.vision.testHistory.group")
    override val description: @Nls String get() = BasedPythonBundle.message("code.vision.testHistory.description")
}

internal object ByTestHistoryCodeVision {
    const val GROUP_ID: String = "basedpython.testHistory"
    const val LAST_RUN_ID: String = "basedpython.testHistory.lastRun"
    const val FLAKY_ID: String = "basedpython.testHistory.flaky"

    /** Both providers, which a run's end and the passing of time have work out again. */
    val IDS: List<String> = listOf(LAST_RUN_ID, FLAKY_ID)
}
