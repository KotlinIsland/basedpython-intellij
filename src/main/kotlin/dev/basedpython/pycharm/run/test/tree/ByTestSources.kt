package dev.basedpython.pycharm.run.test.tree

import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.declarationOf

/**
 * Finds the source a pytest node id came from, and the place in it.
 *
 * Shared by everything that turns a node id into a place in the project: the test tree of a run
 * ([ByTestLocator]) and the collected node view
 * ([dev.basedpython.pycharm.run.test.node.ByTestNodeActions]). Splitting it out is what lets the node
 * view navigate without touching the SM test runner, which is an optional dependency of this plugin.
 */
internal object ByTestSources {

    private const val BY_EXTENSION = ".by"

    /** A file, and the offset of a test's name in it — `0` for the file itself. */
    data class Place(val file: VirtualFile, val offset: Int)

    /**
     * Where [nodeId] was declared, or null when it names no file this project holds: in
     * [sourceFile]'s file, at the name `by/testItems` gave the test whose names the node id carries
     * ([place]).
     *
     * @param staged see [sourceFile]
     */
    fun locate(project: Project, nodeId: String, staged: Boolean?): Place? {
        val file = sourceFile(project, nodeId, staged) ?: return null
        return place(project, file, ByTestKeys.idOf(nodeId))
    }

    /**
     * The project's file [nodeId] names, or null when it names no file this project holds.
     *
     * The one `by` says `by run` stages at the node id's path ([ByProgramModel.stagedFile]) when [staged]
     * allows it, and otherwise the file at that path in the project — what plain pytest and `by run
     * --in-place pytest` collect, `.by` and `.py` alike. A node id naming a `.by` is always the project's:
     * a staged tree holds the python of each `.by` and no `.by` at all.
     *
     * @param staged true for a node id from a `by run pytest` of a staged tree, false for one that
     *   names the project's files — plain pytest, or `by run` in place — and null when the caller
     *   cannot tell, when a staged file is looked for first
     * @param rootdir the directory pytest named its files from, as its header said, when that is known:
     *   pytest names a file from its rootdir, which need not be the project's directory, so a file of the
     *   project's directory there comes before one at the same path from a content root
     */
    fun sourceFile(project: Project, nodeId: String, staged: Boolean?, rootdir: String? = null): VirtualFile? {
        val location = ByTestLocations.parse(nodeId) ?: return null
        val inTree = staged != false && !location.file.endsWith(BY_EXTENSION, ignoreCase = true)
        val inProject = staged != true || !inTree
        return (if (inTree) ByProgramModel.getInstance(project).stagedFile(location.file) else null)
            ?: (if (inProject) rootdir?.let { underBase(project, "$it/${location.file}") } else null)
            ?: (if (inProject) findSourceFile(project, location.file) else null)
    }

    /**
     * Where the test `by/testItems` gives [id] is declared in [file]: its name, or a case's row; for a
     * case with no row, or one `by` does not name, its function's name
     * ([dev.basedpython.pycharm.run.model.declarationOf]). The checker knows which of two `def test_x`
     * pytest collects, a search of the text does not. The file itself for a null [id], or a test `by`
     * has not described.
     */
    fun place(project: Project, file: VirtualFile, id: String?): Place {
        if (id == null) return Place(file, 0)
        val model = ByProgramModel.getInstance(project)
        // Waits for the file's current answer off the EDT; on it, an answer for an older revision is
        // still better than none, and its offset is clamped to the document below.
        val items = model.testItems(file) ?: model.projectTests()?.byFile?.get(file) ?: return Place(file, 0)
        val start = items.declarationOf(id)?.selectionRange?.start ?: return Place(file, 0)
        val document = FileDocumentManager.getInstance().getDocument(file) ?: return Place(file, 0)
        if (start.line >= document.lineCount) return Place(file, 0)
        val offset = document.getLineStartOffset(start.line) + start.character
        return Place(file, offset.coerceAtMost(document.getLineEndOffset(start.line)))
    }

    /**
     * The file at [path] when the project's directory holds it: a rootdir outside it is the tree a `by
     * run` staged, whose files are not the project's.
     */
    private fun underBase(project: Project, path: String): VirtualFile? {
        val base = project.basePath?.let { LocalFileSystem.getInstance().findFileByPath(it) } ?: return null
        val file = LocalFileSystem.getInstance().findFileByPath(path)?.takeIf { !it.isDirectory } ?: return null
        return file.takeIf { VfsUtilCore.isAncestor(base, it, true) }
    }

    /**
     * The file at [relativePath] under some content root, or the project base.
     *
     * Content roots first and in order, because a node id plain pytest reports is relative to its
     * rootdir and a multi-root project can hold the same relative path more than once; the base path
     * is the fallback for a project whose roots are not registered.
     */
    fun findSourceFile(project: Project, relativePath: String): VirtualFile? {
        for (root in ProjectRootManager.getInstance(project).contentRoots) {
            root.findFileByRelativePath(relativePath)?.takeIf { !it.isDirectory }?.let { return it }
        }
        val base = project.basePath ?: return null
        return LocalFileSystem.getInstance().findFileByPath("$base/$relativePath")
            ?.takeIf { !it.isDirectory }
    }

    /**
     * The path [file] is known by inside a node id plain pytest reports — the inverse of
     * [findSourceFile].
     *
     * Relative to the project base first, because that is where plain pytest runs and so the root
     * every such node id is written against; content roots are the fallback for a file that lives
     * outside the base directory. Null when [file] is under neither.
     */
    fun relativePath(project: Project, file: VirtualFile): String? {
        project.basePath
            ?.let { LocalFileSystem.getInstance().findFileByPath(it) }
            ?.let { base -> VfsUtilCore.getRelativePath(file, base, '/') }
            ?.let { return it }
        for (root in ProjectRootManager.getInstance(project).contentRoots) {
            VfsUtilCore.getRelativePath(file, root, '/')?.let { return it }
        }
        return null
    }
}
