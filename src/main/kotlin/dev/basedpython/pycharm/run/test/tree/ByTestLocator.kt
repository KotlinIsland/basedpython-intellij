package dev.basedpython.pycharm.run.test.tree

import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.testframework.sm.FileUrlProvider
import com.intellij.execution.testframework.sm.runner.SMTestLocator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import java.nio.file.Path

/**
 * Makes test-tree nodes navigable: resolves the `by_test_item://` keys a run gives its tests and
 * suites ([ByTestKeys]), the `by_test://` URLs the parser attaches to those whose file it could not
 * place, and the `file://` URLs `by`'s test reporter writes, back to the source file and declaration
 * they came from.
 *
 * A `by_test_item://` key names the project's file and the test's `by/testItems` id, and is resolved
 * from them alone, whatever run it came from: one in the test history is resolved the same. A subtest's
 * `by_subtest://` location is its test's key, and opens its test.
 *
 * A `by_test://` URL carries the node id pytest reported. Which file that names, and where the test is
 * declared in it, is `by`'s answer — see [ByTestSources.locate]. A `file://` URL is the reporter's own
 * answer, the `.by` file and the line of the `def` or `class`, and [FileUrlProvider] reads it as it
 * reads any test framework's.
 *
 * Every failure degrades to "not navigable" rather than throwing: a node the IDE cannot open is a
 * missing convenience, an exception during tree building is a broken run.
 */
class ByTestLocator(
    /**
     * Whether the run's node ids name the project's own files — pytest run in the project, by
     * `by run --in-place` or plainly — rather than files of the tree `by run` stages.
     */
    private val projectPaths: Boolean,
) : SMTestLocator {

    companion object {
        const val PROTOCOL: String = "by_test"

        /** The protocol of the locations `by`'s test reporter writes, `file://<path>:<line>`. */
        private const val FILE_PROTOCOL: String = "file"
    }

    override fun getLocation(
        protocol: String,
        path: String,
        project: Project,
        scope: GlobalSearchScope,
    ): List<Location<*>> {
        if (protocol == FILE_PROTOCOL) return FileUrlProvider.INSTANCE.getLocation(protocol, path, project, scope)
        val place = when (protocol) {
            // the project's file itself, whichever run it was, and the test `by/testItems` gives the id;
            // a subtest's test, as its location is its test's key
            ByTestKeys.PROTOCOL, ByTestKeys.SUBTEST_PROTOCOL -> {
                val key = ByTestKeys.parse(path)
                ByTestKeys.file(project, key)?.let { ByTestSources.place(project, it, key.id) }
            }
            // The URL does not say which kind of run reported it; the run does. One of a staged tree
            // looks for a staged file first, and the project's file after it, as it always has.
            PROTOCOL -> ByTestSources.locate(project, path, staged = if (projectPaths) false else null)
            else -> null
        } ?: return emptyList()
        val psiFile = PsiManager.getInstance(project).findFile(place.file) ?: return emptyList()
        val element: PsiElement = psiFile.findElementAt(place.offset)?.takeIf { place.offset > 0 } ?: psiFile
        return listOf(PsiLocation.fromPsiElement(element))
    }
}

/**
 * [ByTestLocator] for a run on a run target, where `by`'s test reporter writes the target's paths:
 * `file:///opt/project/tests/test_shapes.by:4` from a Docker target whose project is at
 * `/opt/project` (measured). [fromTarget] says which of the project's files such a path is; a path
 * outside the project, which was never uploaded, is not navigable. A `by_test://` URL carries a node
 * id, relative to the tree pytest ran in, and is resolved as on this machine.
 */
class ByTargetTestLocator(
    /** What resolves a node id, which names a path relative to where pytest ran rather than the target's. */
    private val nodeIds: ByTestLocator,
    private val fromTarget: (String) -> Path?,
) : SMTestLocator {

    override fun getLocation(
        protocol: String,
        path: String,
        project: Project,
        scope: GlobalSearchScope,
    ): List<Location<*>> {
        if (protocol != FILE_PROTOCOL) return nodeIds.getLocation(protocol, path, project, scope)
        val (file, position) = splitPosition(path)
        val local = fromTarget(file) ?: return emptyList()
        return FileUrlProvider.INSTANCE.getLocation(protocol, FileUtil.toSystemIndependentName(local.toString()) + position, project, scope)
    }

    private companion object {
        const val FILE_PROTOCOL: String = "file"
    }
}

/**
 * A `file://` URL's path as the file and its `:line` or `:line:column` suffix, split where
 * [FileUrlProvider] splits it: the suffix is what follows the last one or two colons, when it is a
 * number.
 */
internal fun splitPosition(path: String): Pair<String, String> {
    var end = path.length
    repeat(2) {
        val colon = path.lastIndexOf(':', end - 1)
        if (colon <= 0 || path.substring(colon + 1, end).toIntOrNull() == null) return path.substring(0, end) to path.substring(end)
        end = colon
    }
    return path.substring(0, end) to path.substring(end)
}
