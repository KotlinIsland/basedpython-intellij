package dev.basedpython.pycharm.run.testmarker

import com.intellij.concurrency.ConcurrentCollectionFactory
import com.intellij.execution.TestStateStorage
import com.intellij.execution.lineMarker.ExecutorAction
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import dev.basedpython.pycharm.lang.dialect.BasedPythonSources
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByTestItem
import dev.basedpython.pycharm.run.model.walk
import dev.basedpython.pycharm.run.test.ByTestRunner
import dev.basedpython.pycharm.run.test.ByTestRunners
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.util.BasedPythonBundle
import javax.swing.Icon

/**
 * Puts a "run test" gutter icon next to the tests in a file `by` serves — `.by`, and a `.py` treated as
 * basedpython — showing how each last ran, and says how many tests each icon would run.
 *
 * What counts as a test is `by/testItems`' answer ([ByProgramModel.testItems]): the checker's static
 * model of pytest's collection rules. So a `def test_helper` nested in a function gets no icon, nor
 * does a method of a `Test` class with its own `__init__`, while a `unittest.TestCase` method gets
 * one whatever it is called — and none of it runs pytest, which would import, and so execute, the
 * test modules just to draw an icon.
 *
 * A case of a parametrized test `by` gives a row to — a `parametrize` row, a `pytest.param(...)` — has an
 * icon of its own at the start of that row, running that case alone; a case with no row is in the
 * test tree only. Items of a kind this plugin does not know, `error` among them, have none
 * ([ByTestItem.runnable]).
 *
 * The icon is the last result's, as Java's and Kotlin's are: the platform keeps each test's in
 * `TestStateStorage` under its location URL, which a run gives a test as its key ([ByTestKeys]), and
 * that key is computed here from the file and the test's `by/testItems` id, so it is found however
 * the lines have moved since. A class, and a test whose cases `by` named, shows the worst of what is
 * under it, as the results tree does, since running one of its tests leaves the others' standing; and
 * its own result only when none of those has one. The platform redraws the file once a run's results
 * are stored.
 *
 * Clicking runs the item on that line through [dev.basedpython.pycharm.run.ByTestFromFileProducer]
 * (resolved via [ExecutorAction.getActions]), which reads the same answer.
 *
 * The PSI is flat (token leaves only), so an icon goes on the first non-whitespace leaf of the line
 * the item's name is on, and on no other leaf of it; a case's, on the leaf its row starts with, so the
 * cases of a one-line `parametrize` each have one.
 */
class ByTestRunLineMarkerContributor : RunLineMarkerContributor() {

    override fun getInfo(element: PsiElement): Info? {
        // Only fire on real leaves (no children) to mirror the per-leaf contract.
        if (element.firstChild != null) return null

        // a file `by` serves, a `.py` treated as basedpython too; a `.py` the Python plugin owns is its own
        val file = element.containingFile ?: return null
        val virtualFile = file.virtualFile ?: return null
        if (!BasedPythonSources.isOwnedSource(virtualFile)) return null

        val project = element.project
        val document = PsiDocumentManager.getInstance(project).getDocument(file) ?: return null
        val offset = element.textRange.startOffset
        if (offset >= document.textLength) return null

        val items = ByProgramModel.getInstance(project).testItems(virtualFile) ?: return null
        val item = ByTestLines.of(items).at(document, offset) ?: return null

        return Info(icon(project, virtualFile, item), ExecutorAction.getActions(0)) {
            tooltip(item, ByTestRunners.forFile(project, virtualFile, item.holdsUnittest))
        }
    }

    /**
     * A count only earns its place when running the line means running more than the one thing it
     * names: a class is its tests, a parametrized test its cases. The runner is named, as it is what
     * the click starts.
     */
    private fun tooltip(item: ByTestItem, runner: ByTestRunner): String {
        val name = when (runner) {
            ByTestRunner.PYTEST -> BasedPythonBundle.message("testMarker.runner.pytest")
            ByTestRunner.DJANGO -> BasedPythonBundle.message("testMarker.runner.django")
        }
        return when {
            item.testCount > 1 -> BasedPythonBundle.message("testMarker.runTests", item.testCount, name)
            else -> BasedPythonBundle.message("testMarker.run", name)
        }
    }

    private fun icon(project: Project, file: VirtualFile, item: ByTestItem): Icon {
        val storage = TestStateStorage.getInstance(project)
        val last = ByTestResults.last(item, ByTestResults::severity) { storage.getState(ByTestKeys.of(project, file, it.id)) }
        return getTestStateIcon(last, item.isClass)
    }
}

/**
 * The icon the platform draws for a result, `RunLineMarkerContributor.getTestStateIcon`, which it gives
 * to its contributors only. Never registered: it marks nothing itself.
 */
private class ByTestStateIcons : RunLineMarkerContributor() {
    override fun getInfo(element: PsiElement): Info? = null

    fun of(record: TestStateStorage.Record): Icon = getTestStateIcon(record, false)
}

/** What the last run said of a test, as the gutter draws it. */
internal object ByTestResults {

    private val icons = ByTestStateIcons()

    /**
     * How much a result asks to be looked at, in the order the gutter draws it: a failure red, a pass
     * green, and anything else — skipped, stopped, never finished — as though it had not run. Read off
     * the icon the platform's `getTestStateIcon` draws for it, since what a record's magnitude means is
     * the platform's internal `TestStateInfo`.
     */
    fun severity(record: TestStateStorage.Record): Int = when (icons.of(record)) {
        AllIcons.RunConfigurations.TestState.Red2 -> 2
        AllIcons.RunConfigurations.TestState.Green2 -> 1
        else -> 0
    }

    /** Whether a result is a failure or an error, which the gutter draws red. */
    fun failed(record: TestStateStorage.Record): Boolean = severity(record) == 2

    /**
     * What the last run said of [item]: the worst of what it said of the tests and cases under it, by
     * [state] and ranked by [severity], and when it said nothing of them, of [item] itself.
     */
    fun last(
        item: ByTestItem,
        severity: (TestStateStorage.Record) -> Int,
        state: (ByTestItem) -> TestStateStorage.Record?,
    ): TestStateStorage.Record? =
        item.runnableChildren.mapNotNull { last(it, severity, state) }.maxByOrNull(severity) ?: state(item)
}

/** Where a file's tests and cases have their icons: each item with a name to point at, by the line of it. */
internal class ByTestLines private constructor(items: List<ByTestItem>) {

    companion object {
        /**
         * Where each of a file's items has its icon, worked out once per answer: the contributor is asked
         * about every leaf of the file, on each pass. Weakly keyed by the answer's list, which a new
         * answer replaces.
         */
        private val known = ConcurrentCollectionFactory.createConcurrentWeakIdentityMap<List<ByTestItem>, ByTestLines>()

        fun of(items: List<ByTestItem>): ByTestLines = known.computeIfAbsent(items) { ByTestLines(it) }
    }

    /** An item, and the column its name, or its row, starts at. */
    private class Named(val item: ByTestItem, val column: Int)

    private val byLine: Map<Int, List<Named>> = items.walk()
        .mapNotNull { item -> item.selectionRange?.start?.let { it.line to Named(item, it.character) } }
        .groupBy({ it.first }, { it.second })

    /**
     * The item whose icon goes on the leaf at [offset] of [document]: a test or class whose name is on
     * its line, when the leaf is the line's first, or a case whose row starts at the leaf.
     */
    fun at(document: Document, offset: Int): ByTestItem? {
        val line = document.getLineNumber(offset)
        val here = byLine[line] ?: return null
        val lineStart = document.getLineStartOffset(line)
        here.firstOrNull { it.item.isCase && lineStart + it.column == offset }?.let { return it.item }
        val declared = here.firstOrNull { !it.item.isCase }?.item ?: return null
        val text = document.charsSequence
        var first = lineStart
        val end = document.getLineEndOffset(line)
        while (first < end && text[first].isWhitespace()) first++
        return declared.takeIf { first < end && first == offset }
    }
}
