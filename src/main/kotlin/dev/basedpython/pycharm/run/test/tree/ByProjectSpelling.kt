package dev.basedpython.pycharm.run.test.tree

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/**
 * A path a run wrote, under the project's directory as the project names that directory. `by` writes a
 * path from the working directory the system gives it, whose links are resolved — `/private/tmp/p` for
 * a project opened as `/tmp/p` — and the editor names a file by the project's own spelling, which the
 * VFS keeps apart from the other: the test a run reports and the frames of its failure are found by it.
 */
internal object ByProjectSpelling {

    /** [path], absolute and `/`-separated, spelled through the project's directory when it is under it; itself otherwise. */
    fun of(project: Project, path: String): String {
        val base = project.basePath?.trimEnd('/') ?: return path
        if (path.startsWith("$base/")) return path
        val real = realPath(path) ?: return path
        val realBase = realPath(base) ?: return path
        if (!real.startsWith(realBase) || real == realBase) return path
        return base + "/" + realBase.relativize(real).invariantSeparatorsPathString
    }

    /** The file at [path] with its links resolved, or null when there is none there. */
    private fun realPath(path: String): Path? {
        val file = LocalFileSystem.getInstance().findFileByPath(path) ?: return null
        return runCatching { file.toNioPath().toRealPath() }.getOrNull()
    }
}
