package dev.basedpython.pycharm.run.test.failure

import com.intellij.execution.Location
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.ui.TestStackTraceParser
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.pom.Navigatable
import com.intellij.util.concurrency.annotations.RequiresReadLock
import dev.basedpython.pycharm.run.test.tree.ByProjectSpelling
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.run.test.tree.ByTestSources
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.invariantSeparatorsPathString

/**
 * What a run's console properties tell the platform of each test it is about to store, as their
 * `SMStacktraceParser`: the platform writes the test's `TestStateStorage` record from what
 * [parser] gives, once the run ends, and reads Java's `\tat` frames when nobody gives anything, so
 * without this no pytest failure's line was ever kept.
 *
 * The failure comes from [source] ([ByTestFailureSource]), and is kept as [ByFailedLine] says, with its
 * frames placed in the project by [places]. Each test's result is also told to [ByTestFailedLines], so
 * the editor knows which files a failure is to be marked in.
 */
internal class ByTestStackTraces(
    private val places: ByFramePlaces,
    private val source: ByTestFailureSource = ByTracebackText,
) {

    @RequiresReadLock
    fun parser(url: String, proxy: SMTestProxy, project: Project): TestStackTraceParser {
        val failure = if (proxy.isDefect) failureOf(proxy) else null
        val key = ByTestKeys.parseUrl(url)
        val failed = when {
            failure == null -> ByFailedLine.unplaced(proxy.errorMessage)
            key == null -> ByFailedLine.unplaced(failure.message)
            else -> ByFailedLine.of(failure, ByTestKeys.file(project, key), key.id, places::place)
        }
        if (key != null && !project.isDisposed) {
            ByTestFailedLines.getInstance(project).ran(url, key.path.takeIf { failure != null }, failed.topPath)
        }
        return ByTestStackTraceParser(failed)
    }

    /**
     * [proxy]'s failure: its own, or, for a test that failed for its subtests and says nothing of where
     * (`contains 1 failed subtest`), its first failed subtest's, named by it, since a subtest has no
     * record of its own and is where the test failed: the line its test is marked on.
     */
    private fun failureOf(proxy: SMTestProxy): ByTestFailure? {
        val own = source.failure(proxy)
        if (proxy.isSuite || own?.frames?.isNotEmpty() == true) return own
        for (subtest in proxy.children) {
            if (!subtest.isDefect || subtest.isIgnored) continue
            val failure = source.failure(subtest)?.takeIf { it.frames.isNotEmpty() } ?: continue
            return ByTestFailure(failure.message?.let { "${subtest.name}: $it" } ?: own?.message, failure.frames)
        }
        return own
    }

    /**
     * Where the results tree opens a failed test when it is set to open the failed line: the deepest
     * frame of the test's failure in its own file. The platform passes the text of the failure alone:
     * the frames are the report's of the test that failed with it, where `by` sent one, and otherwise
     * read from the text.
     */
    fun navigatable(project: Project, location: Location<*>, stacktrace: String): Navigatable? {
        val file = location.virtualFile ?: return null
        val frame = ReadAction.computeBlocking<ByTestFrame?, RuntimeException> {
            val frames = (source as? ByReportedFailures)?.frames(stacktrace) ?: ByTracebacks.frames(stacktrace)
            frames.lastOrNull { places.file(it) == file }
        } ?: return null
        return OpenFileDescriptor(project, file, frame.line - 1, 0)
    }
}

/** The platform's record of a test, as [failed] says to keep it. */
private class ByTestStackTraceParser(failed: ByFailedLine) :
    TestStackTraceParser(failed.failedLine, failed.failedMethod, failed.errorMessage, failed.topLine)

/**
 * Places the frames a run wrote in the project.
 *
 * A frame names its file as pytest does: relative to the directory it ran in, [workingDir] for a run
 * of the project's own files — or, in `by`'s report, relative to the project's directory — or absolute — which a run on a run target writes as its own path, made
 * this machine's by [fromTarget], and `by` as the path the system gives it, spelled here as the project
 * spells its directory ([ByProjectSpelling]). A relative path not found there is a node id's file, which
 * [ByTestSources.sourceFile] finds as the run's tests are found, in the tree a `by run` stages when
 * [staged] allows it.
 *
 * A frame whose file is found under another extension — the python a `by run` staged for a `.by` — is
 * not placed: its lines are another text's. `by` writes a `.by`'s own lines for its frames.
 */
internal class ByFramePlaces(
    private val project: Project,
    private val workingDir: String?,
    private val staged: Boolean?,
    private val fromTarget: ((String) -> Path?)?,
) {

    /** Each path a run wrote, as the file it is, and whether it was from the project; a run writes the same few again and again. */
    private val files = ConcurrentHashMap<Pair<String, Boolean>, Found>()

    private class Found(val file: VirtualFile?)

    @RequiresReadLock
    fun place(frame: ByTestFrame): ByPlacedFrame? {
        val file = file(frame) ?: return null
        return ByPlacedFrame(file, ByTestKeys.pathOf(project, file), isOwn(file))
    }

    /** The file of the project [frame]'s path names, or null when it names none. */
    fun file(frame: ByTestFrame): VirtualFile? = file(frame.path, frame.fromProject)

    /**
     * The file of the project [path] names, or null when it names none; a relative one from the
     * project's directory when [fromProject], as `by`'s report writes it, and otherwise from the directory
     * pytest ran in, as its traceback does.
     */
    fun file(path: String, fromProject: Boolean = false): VirtualFile? =
        files.computeIfAbsent(path to fromProject) { (path, fromProject) -> Found(find(path, fromProject)) }.file?.takeIf { it.isValid }

    private fun find(reported: String, fromProject: Boolean): VirtualFile? {
        val path = reported.replace('\\', '/')
        val file = when {
            ByTestKeys.isAbsolute(path) -> {
                val here = if (fromTarget == null) path else fromTarget(reported)?.invariantSeparatorsPathString ?: return null
                at(here)
            }
            fromProject -> ByTestSources.findSourceFile(project, path)
            else -> workingDir?.let { at("${it.trimEnd('/')}/$path") } ?: ByTestSources.sourceFile(project, path, staged)
        }
        return file?.takeIf { it.extension.equals(path.substringAfterLast('/').substringAfterLast('.', ""), ignoreCase = true) }
    }

    /**
     * The directory the absolute [path] a run wrote names, as the project spells it, on disk or as a content
     * root or under one ([ByTestKeys.directoryAt]); null for a relative one, or where there is none.
     */
    fun directory(path: String): VirtualFile? {
        val reported = path.replace('\\', '/')
        if (!ByTestKeys.isAbsolute(reported)) return null
        val here = if (fromTarget == null) reported else fromTarget(path)?.invariantSeparatorsPathString ?: return null
        return ByTestKeys.directoryAt(project, ByProjectSpelling.of(project, here))?.takeIf { it.isValid }
    }

    /** The file at the absolute [path], as the project spells it, on disk or under a content root ([ByTestKeys.fileAt]). */
    private fun at(path: String): VirtualFile? = ByTestKeys.fileAt(project, ByProjectSpelling.of(project, path))

    /**
     * Whether [file] is the project's own code, which a failure is marked in: in its content, and not
     * a library's — an environment inside the project's directory, `.venv`, may be content where nothing
     * excludes it, and its `site-packages` is still a library.
     */
    private fun isOwn(file: VirtualFile): Boolean {
        val index = ProjectFileIndex.getInstance(project)
        if (!index.isInContent(file) || index.isInLibrary(file) || index.isExcluded(file)) return false
        return file.path.split('/').none { it == "site-packages" || it == "dist-packages" }
    }
}
