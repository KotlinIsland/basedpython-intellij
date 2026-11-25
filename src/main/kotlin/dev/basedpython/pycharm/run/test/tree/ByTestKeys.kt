package dev.basedpython.pycharm.run.test.tree

import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile

/**
 * The one name a test or suite of the project goes by, whoever asks: the location URL a run gives it
 * in the results tree, and so the key the platform's `TestStateStorage` keeps its last result by and
 * test history records it under, and what the editor computes to find that result for a test
 * `by/testItems` describes.
 *
 * `by_test_item://<file>::<id>`: the project's own file the test is declared in — the `.by` or `.py`,
 * never the python a run stages — by its path from the project's directory, or by its absolute path
 * when it is outside it; and `<id>`, the test's node id after the file, which is the `id`
 * `by/testItems` gives it: `tests/test_calc.by::TestAdd::test_x[two]`. A file, a test that failed to be
 * collected, is the path alone; a class is its id, `tests/test_calc.by::TestAdd`.
 *
 * Neither part moves when lines do, so a result is found again after an edit, which a `file://` URL
 * with the test's line was not. Neither depends on how the run was made: pytest names a file from its
 * rootdir, which need not be the project's directory, a run that stages the project names the staged
 * python, and a run target names its own paths, while this names the file the project holds, in place,
 * staged or on a target alike.
 */
internal object ByTestKeys {

    const val PROTOCOL: String = "by_test_item"

    private const val PREFIX = "$PROTOCOL://"

    /** What separates a node id's file from the names after it. */
    private const val NAMES = "::"

    /** A key taken apart: the file's [path], as the key writes it, and the test's [id], null for the file itself. */
    data class Key(val path: String, val id: String?)

    /**
     * The key of the test `by/testItems` gives [id] in [file] — or of [file] itself when [id] is null —
     * as a location URL.
     */
    fun of(project: Project, file: VirtualFile, id: String?): String = ofPath(project, file.path, id)

    /** [of] for the file at [path], absolute and `/`-separated, as a VFS path is. */
    fun ofPath(project: Project, path: String, id: String?): String =
        PREFIX + filePart(project, path.replace('\\', '/')) + (id?.takeIf { it.isNotEmpty() }?.let { NAMES + it } ?: "")

    /** The path of a key's location URL taken apart; [urlPath] is what follows `by_test_item://`. */
    fun parse(urlPath: String): Key {
        val separator = urlPath.indexOf(NAMES)
        if (separator < 0) return Key(urlPath, null)
        return Key(urlPath.substring(0, separator), urlPath.substring(separator + NAMES.length).takeIf { it.isNotEmpty() })
    }

    /**
     * The file a key names, or null when there is none there: on disk, or under a content root of the
     * project that is not, as an in-memory project's are.
     */
    fun file(project: Project, key: Key): VirtualFile? {
        val path = if (isAbsolute(key.path)) key.path else project.basePath?.let { "$it/${key.path}" } ?: return null
        LocalFileSystem.getInstance().findFileByPath(path)?.takeIf { !it.isDirectory }?.let { return it }
        for (root in ProjectRootManager.getInstance(project).contentRoots) {
            val relative = path.removePrefix(root.path.trimEnd('/') + "/").takeIf { it != path } ?: continue
            root.findFileByRelativePath(relative)?.takeIf { !it.isDirectory }?.let { return it }
        }
        return null
    }

    /** A pytest node id's names after its file, `TestA::test_b[1]`; null for a node id of a file alone. */
    fun idOf(nodeId: String): String? = nodeId.substringAfter(NAMES, "").takeIf { it.isNotEmpty() }

    /** [path] from the project's directory when it is inside it, and itself otherwise. */
    private fun filePart(project: Project, path: String): String {
        // `/`-separated already, as a VFS path is
        val base = project.basePath?.trimEnd('/') ?: return path
        return if (path.startsWith("$base/")) path.substring(base.length + 1) else path
    }

    /** `/p/x.by`, or `C:/p/x.by` on Windows. */
    private fun isAbsolute(path: String): Boolean =
        path.startsWith("/") || (path.length > 2 && path[1] == ':' && path[2] == '/')
}
