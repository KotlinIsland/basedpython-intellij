package dev.basedpython.pycharm.tasks

import com.intellij.execution.lineMarker.ExecutorAction
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.openapi.project.DumbAware
import com.intellij.psi.PsiElement

/**
 * A run icon beside each task a configuration file at the project root declares: a pre-commit
 * `- id:`, a lefthook hook, command, script or job, a pyprojectx alias.
 *
 * The same tasks the task tool window lists ([ByTaskGutter.tasksByLine] reads the file with the same
 * parsers), drawn as the test gutter draws a test: green or red for how it last ran, from the same
 * record the tool window colours its rows by. A pre-commit repo has no icon, as it has no Run in the
 * tool window: neither pre-commit nor prek can be pointed at one.
 *
 * Clicking runs through [ByTaskRunConfigurationProducer], so the icon, the editor's context menu and
 * the tool window make one run configuration of a task, and a second run of it reuses the first.
 *
 * Registered for YAML (when its plugin is there), for plain text (a `.yaml` without that plugin),
 * and for TOML; the file's name and place are what decide, not its language. Dumb aware, as the
 * producer is: an icon needs the document's text and no index, so it is there while indexing runs.
 */
internal class ByTaskRunLineMarkerContributor : RunLineMarkerContributor(), DumbAware {

    override fun getInfo(element: PsiElement): Info? {
        if (element.firstChild != null) return null
        val gutter = ByTaskGutter.getInstance(element.project)
        val node = gutter.taskAt(element, atLineStart = true) ?: return null
        return Info(gutter.icon(node), ExecutorAction.getActions(0))
    }
}
