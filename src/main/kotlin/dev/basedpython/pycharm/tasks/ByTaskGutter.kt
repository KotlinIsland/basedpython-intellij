package dev.basedpython.pycharm.tasks

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import java.util.concurrent.ConcurrentHashMap
import javax.swing.Icon

/**
 * Which task a line of a configuration file declares, for the gutter and for a run from the editor.
 *
 * Read from the editor's text rather than taken from [ByTaskService]'s scan: the scan is of the saved
 * file, deliberately (see its `scan`), while a gutter icon is drawn beside the line as it is now. A
 * hook typed a moment ago gets its icon before the file is saved, and one moved down by an edit keeps
 * its icon on the line it moved to.
 *
 * One parse per file per document change, kept here: the line marker pass asks about every leaf of
 * the file, and parsing the file for each would make a long `.pre-commit-config.yaml` quadratic. The
 * cache is keyed by file name, which is enough because only the configuration files at the project
 * root are read ([touchesTaskConfig]), and there are nine of those names at most. It holds only this
 * plugin's own data and goes with the service, so nothing is left in a holder the platform owns.
 */
@Service(Service.Level.PROJECT)
internal class ByTaskGutter(private val project: Project) : Disposable {

    private class Parsed(val stamp: Long, val byLine: Map<Int, ByTaskNode>)

    private val parsed = ConcurrentHashMap<String, Parsed>()

    init {
        // An icon shows how its task last ran, and which pre-commit it runs under comes from the
        // scan; either changing has to redraw the files that show them.
        val tasks = ByTaskService.getInstance(project)
        tasks.addOutcomeListener(this, ::redraw)
        tasks.addListener(this, ::redraw)
    }

    override fun dispose() = parsed.clear()

    /**
     * The task declared on the line [element] is on, or null when there is none — or when [element]
     * is not in a configuration file at the project root.
     *
     * With [atLineStart], only when [element] is also the first thing on its line, which is how the
     * gutter puts one icon on a line rather than one per leaf of it.
     */
    fun taskAt(element: PsiElement, atLineStart: Boolean): ByTaskNode? {
        val file = element.containingFile ?: return null
        val virtualFile = file.viewProvider.virtualFile
        // The name first: this is asked about every leaf of every file of three languages.
        if (!ByTaskScan.isConfigFile(virtualFile.name)) return null
        val base = project.basePath ?: return null
        if (!touchesTaskConfig(listOf(virtualFile.path), base)) return null
        val document = PsiDocumentManager.getInstance(project).getDocument(file) ?: return null
        val offset = element.textRange.startOffset
        if (offset > document.textLength) return null
        val line = document.getLineNumber(offset)
        if (atLineStart && firstOnLine(document, line) != offset) return null
        return taskAt(virtualFile.name, document, line)
    }

    /** The task on [line] of [document], the configuration file called [name]. */
    fun taskAt(name: String, document: Document, line: Int): ByTaskNode? {
        val stamp = document.modificationStamp
        val current = parsed[name]?.takeIf { it.stamp == stamp }
            ?: Parsed(stamp, tasksByLine(name, document.immutableCharSequence.toString())).also { parsed[name] = it }
        val node = current.byLine[line] ?: return null
        // pre-commit or prek is decided by which is installed, which the scan found out; looking it up
        // here would walk the venv and PATH from the line marker pass.
        val runner = ByTaskService.getInstance(project).files.firstOrNull { it.path == name }?.runner
        return if (runner == null || runner == node.runner) node else node.withRunner(runner)
    }

    /** The icon for [node]: how it last ran, as the test gutter draws a test's. */
    fun icon(node: ByTaskNode): Icon {
        val state = ByTaskStates.of(listOf(node), ByTaskService.getInstance(project).outcomes)[node]
        return when (state) {
            ByTaskState.PASSED -> AllIcons.RunConfigurations.TestState.Green2
            ByTaskState.FAILED -> AllIcons.RunConfigurations.TestState.Red2
            else -> AllIcons.RunConfigurations.TestState.Run
        }
    }

    private fun redraw() {
        if (project.isDisposed) return
        val base = project.basePath ?: return
        val psi = PsiManager.getInstance(project)
        val daemon = DaemonCodeAnalyzer.getInstance(project)
        FileEditorManager.getInstance(project).openFiles
            .filter { touchesTaskConfig(listOf(it.path), base) }
            .forEach { file -> psi.findFile(file)?.let { daemon.restart(it, REDRAW_REASON) } }
    }

    companion object {
        fun getInstance(project: Project): ByTaskGutter = project.service()

        private const val REDRAW_REASON = "basedpython task state changed"

        /**
         * Every task of the file called [name] whose line has something to run, by its 0-based line.
         *
         * The file's own node is left out: its line is the top of the file, which says nothing about
         * running all of it and may be a task's own line. A grouping row is kept when its runner can
         * be pointed at it — a lefthook hook is `lefthook run pre-commit` — as a test class gets an
         * icon of its own. Where two tasks share a line, the first declared keeps it.
         */
        internal fun tasksByLine(name: String, text: String): Map<Int, ByTaskNode> {
            val root = ByTaskScan.parse(name, text) ?: return emptyMap()
            val byLine = LinkedHashMap<Int, ByTaskNode>()
            fun visit(node: ByTaskNode) {
                if (node.kind != ByTaskKind.FILE && ByTaskCommands.arguments(node, allFiles = false) != null) {
                    byLine.putIfAbsent(node.line, node)
                }
                node.children.forEach(::visit)
            }
            visit(root)
            return byLine
        }

        private fun firstOnLine(document: Document, line: Int): Int {
            val text = document.immutableCharSequence
            var offset = document.getLineStartOffset(line)
            val end = document.getLineEndOffset(line)
            while (offset < end && (text[offset] == ' ' || text[offset] == '\t')) offset++
            return offset
        }
    }
}
