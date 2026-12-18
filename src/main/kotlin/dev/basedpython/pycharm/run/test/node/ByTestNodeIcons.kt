package dev.basedpython.pycharm.run.test.node

import com.intellij.icons.AllIcons
import com.intellij.openapi.fileTypes.FileTypeRegistry
import com.intellij.ui.AnimatedIcon
import dev.basedpython.pycharm.BasedPythonIcons
import javax.swing.Icon

/**
 * The icon a row of the test view shows: what the node *is*, until a run has said something about it.
 *
 * A test carries its own outcome; a file, class or directory carries the worst of what is under it,
 * so a collapsed tree still points at the failure. Containers keep their own icon while nothing has
 * run, since a folder of never-run tests is a folder, not a result.
 *
 * Asked by the tree's renderer for every visible row while Swing paints, so it must take no lock:
 * a file's icon is read from its name, never from a `VirtualFile` or the project.
 */
internal object ByTestNodeIcons {

    fun of(node: ByTestNode, state: ByTestState): Icon =
        outcomeIcon(state) ?: structureIcon(node)

    private fun outcomeIcon(state: ByTestState): Icon? = when (state) {
        ByTestState.PASSED -> AllIcons.RunConfigurations.TestPassed
        ByTestState.FAILED -> AllIcons.RunConfigurations.TestFailed
        ByTestState.SKIPPED -> AllIcons.RunConfigurations.TestSkipped
        // The platform's spinner, which paints its own frames — but only in a renderer whose
        // tree opted in with ANIMATION_IN_RENDERER_ALLOWED; without that flag a renderer is
        // assumed to be a stamp and the icon never advances.
        ByTestState.RUNNING -> AnimatedIcon.Default.INSTANCE
        ByTestState.NOT_RUN -> null
    }

    private fun structureIcon(node: ByTestNode): Icon = when (node.kind) {
        ByTestNodeKind.ROOT -> AllIcons.Nodes.TestSourceFolder
        ByTestNodeKind.DIRECTORY -> AllIcons.Nodes.Folder
        ByTestNodeKind.FILE -> fileIcon(node.name)
        ByTestNodeKind.CLASS -> AllIcons.Nodes.Class
        // Not the platform's TestNotRan, which the new UI draws as a 4px dot (expui/run/testNotRunYet)
        // that reads as a speck beside the outcomes' 14px circles: a ring their size.
        ByTestNodeKind.TEST, ByTestNodeKind.CASE -> BasedPythonIcons.TestNotRun
        ByTestNodeKind.ERROR -> AllIcons.General.Error
    }

    /**
     * The icon of the file a row is named as: a file is named as its source ([ByTestNodes.build]),
     * so a `.py` is Python and a `.by` is basedpython, whichever run collected it.
     *
     * Python by its extension rather than its file type, which IntelliJ IDEA without the Python plugin
     * does not have: `AllIcons.Language.Python`, as [dev.basedpython.pycharm.lang.dialect.OwnedPyIcons]
     * draws a `.py` this plugin owns. Anything else pytest collects, a doctest's `.txt` or `.rst`,
     * takes its type's icon.
     */
    private fun fileIcon(name: String): Icon = when (name.substringAfterLast('.', "").lowercase()) {
        "py", "pyi" -> AllIcons.Language.Python
        "by", "byi" -> BasedPythonIcons.Logo
        else -> FileTypeRegistry.getInstance().getFileTypeByFileName(name).icon ?: AllIcons.FileTypes.Any_type
    }
}
