package dev.basedpython.pycharm.run.test.node

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import dev.basedpython.pycharm.util.BasedPythonBundle

/**
 * Opens what `by`'s last collection of the project ran and wrote, in a read-only editor tab
 * ([ByTestNodeService.showCollectionOutput]): its command line, how to run it by hand, its exit status,
 * how long it took and when it started, and everything it wrote, `by check`'s report and pytest's
 * `ERRORS` section among it.
 *
 * The tree shows what was collected; this shows *why* that is what was collected. Offered at all times,
 * not only once a collection has failed: it is also the answer to "why does the tree disagree with the
 * `pytest --collect-only` I ran by hand", and says so when no collection has finished yet.
 */
internal class ByShowCollectionOutputAction(private val project: Project) : DumbAwareAction(
    BasedPythonBundle.messagePointer("testNodes.action.viewOutput"),
    BasedPythonBundle.messagePointer("testNodes.action.viewOutput.description"),
    AllIcons.Actions.Show,
) {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun actionPerformed(e: AnActionEvent) = ByTestNodeService.getInstance(project).showCollectionOutput()
}
