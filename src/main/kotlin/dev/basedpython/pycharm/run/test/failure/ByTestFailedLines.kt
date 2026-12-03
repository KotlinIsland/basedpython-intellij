package dev.basedpython.pycharm.run.test.failure

import com.intellij.execution.TestStateStorage
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.run.testmarker.ByTestResults
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import org.jetbrains.annotations.TestOnly
import java.util.Date

/**
 * Which tests' failures have a line in which file, and where those lines are now in the files open in
 * an editor: what [ByTestFailedLineInspection] marks, kept by the project.
 *
 * Which tests: each failed test's key ([ByTestKeys]), by the file it is in and the file of its deepest
 * frame in the project's own code, as the record the platform keeps of it says ([ByFailedLine]). Told of
 * each test a run stores ([ran]), and read once from the platform's `TestStateStorage` for what earlier
 * sessions stored. The record itself is always read afresh: this only says which records to read.
 *
 * Where: a record's lines are the file's as it was when the test ran. In a file open in an editor each
 * marked line is followed by a range marker on its statement from the first time it is marked, so the
 * mark stays on its statement as lines are typed above it, as Java's does with a smart pointer
 * (`TestFailedLineManagerImpl`), and goes when the statement is deleted. When the file is saved or its
 * last editor closes, the lines it has moved to are written back to the record, as long as it is still
 * the one the run wrote, so the mark is in the right place the next time the file is opened, in this
 * session or the next. A newer run's record starts over from that run's lines.
 *
 * The markers are this service's, kept by file and disposed of when the file closes, the record changes,
 * or the project does: nothing of this plugin is put in a file's or a document's user data.
 */
@Service(Service.Level.PROJECT)
internal class ByTestFailedLines(private val project: Project, private val scope: CoroutineScope) : Disposable {

    /** A failed test's files, as its key writes them: the test's, and its deepest own frame's. */
    private class Indexed(val testPath: String, val topPath: String?)

    /** A failure's lines in one open file, followed from the [date] of the record they are of. */
    private class Tracked(val date: Date, val failed: RangeMarker?, val top: RangeMarker?) {
        fun dispose() {
            failed?.dispose()
            top?.dispose()
        }
    }

    /** The lines of a failure in a file now, 1-based, null where there is none. */
    data class Lines(val failed: Int?, val top: Int?)

    private val lock = Any()

    private val index = HashMap<String, Indexed>()

    private var loaded = false

    private val tracked = HashMap<VirtualFile, HashMap<String, Tracked>>()

    private val writes = ArrayList<Job>()

    init {
        project.messageBus.connect(this).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
                if (!source.isFileOpen(file)) writeBack(file, close = true)
            }
        })
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(FileDocumentManagerListener.TOPIC, object : FileDocumentManagerListener {
            override fun beforeDocumentSaving(document: Document) {
                FileDocumentManager.getInstance().getFile(document)?.let { writeBack(it, close = false) }
            }
        })
    }

    /**
     * A run is storing the test [url]: failed in the file at [testPath], with its deepest own frame in
     * the file at [topPath]; [testPath] null for a test that did not fail.
     */
    fun ran(url: String, testPath: String?, topPath: String?) {
        synchronized(lock) {
            if (testPath == null) index.remove(url) else index[url] = Indexed(testPath, topPath)
        }
    }

    /** The keys of the failed tests that may have a line in the file a key writes as [path]. */
    fun keysFor(path: String): List<String> {
        load()
        synchronized(lock) {
            return index.entries.filter { it.value.testPath == path || it.value.topPath == path }.map { it.key }
        }
    }

    /**
     * Reads which tests failed as `TestStateStorage` has them, once: what earlier sessions stored. What a
     * run has told since stands; its record may not be written yet.
     */
    private fun load() {
        synchronized(lock) { if (loaded) return }
        val storage = TestStateStorage.getInstance(project)
        val found = HashMap<String, Indexed>()
        for (url in storage.keys) {
            ProgressManager.checkCanceled()
            val key = ByTestKeys.parseUrl(url) ?: continue
            val record = storage.getState(url) ?: continue
            if (!ByTestResults.failed(record)) continue
            found[url] = Indexed(key.path, ByFailedLine.parseFrameLine(record.topStacktraceLine)?.first)
        }
        synchronized(lock) {
            if (loaded) return
            for ((url, indexed) in found) index.putIfAbsent(url, indexed)
            loaded = true
        }
    }

    /**
     * Where the failure [record] of the test [url] is in [file] now: [failedLine] and [topLine], the
     * record's lines in this file, followed from the first time they are asked for while [track], for a
     * file open in an editor; as the record has them otherwise.
     */
    fun linesIn(file: VirtualFile, document: Document, url: String, record: TestStateStorage.Record, failedLine: Int?, topLine: Int?, track: Boolean): Lines {
        synchronized(lock) {
            val known = tracked[file]?.get(url)
            if (known != null && known.date == record.date) return Lines(known.failed?.let { lineOf(document, it) }, known.top?.let { lineOf(document, it) })
            known?.dispose()
            tracked[file]?.remove(url)
            if (!track) return Lines(failedLine?.takeIf { statement(document, it) != null }, topLine?.takeIf { statement(document, it) != null })
            val follow = Tracked(record.date, failedLine?.let { marker(document, it) }, topLine?.let { marker(document, it) })
            tracked.getOrPut(file, ::HashMap)[url] = follow
            return Lines(follow.failed?.let { lineOf(document, it) }, follow.top?.let { lineOf(document, it) })
        }
    }

    /**
     * The lines [record], the record of the test [key] names, has in the file a key writes as [path]: its
     * failed line where the test is in that file, and its deepest own frame's where that is.
     */
    fun recordLines(key: ByTestKeys.Key, path: String, record: TestStateStorage.Record): Lines = Lines(
        failed = record.failedLine.takeIf { key.path == path && it > 0 },
        top = ByFailedLine.parseFrameLine(record.topStacktraceLine)?.takeIf { it.first == path }?.second,
    )

    /**
     * Follows the lines of every failure in [file], whose document is [document], as for a file open in
     * an editor: what an edit about to be made in it moves, so the marks stay on their statements. A
     * file no editor shows has them written back by [writeBack] once it is made.
     */
    fun follow(file: VirtualFile, document: Document) {
        val path = ByTestKeys.pathOf(project, file)
        val storage = TestStateStorage.getInstance(project)
        for (url in keysFor(path)) {
            val key = ByTestKeys.parseUrl(url) ?: continue
            val record = storage.getState(url)?.takeIf { ByTestResults.failed(it) } ?: continue
            val lines = recordLines(key, path, record)
            linesIn(file, document, url, record, lines.failed, lines.top, track = true)
        }
    }

    /** Stops following the test [url]'s lines in [file]: it passed, or is no longer there. */
    fun forget(file: VirtualFile, url: String) {
        synchronized(lock) { tracked[file]?.remove(url) }?.dispose()
    }

    /**
     * Writes the lines [file]'s failures have moved to back to their records, when it is saved or its
     * last editor closes ([close]), which stops following them. Written off the EDT.
     */
    fun writeBack(file: VirtualFile, close: Boolean): Job? {
        val following = synchronized(lock) { if (close) tracked.remove(file) else tracked[file]?.toMap() } ?: return null
        if (following.isEmpty()) return null
        val path = ByTestKeys.pathOf(project, file)
        val document = FileDocumentManager.getInstance().getCachedDocument(file)
        val moves = following.map { (url, follow) ->
            Moved(
                url,
                follow.date,
                follow.failed?.let { marker -> document?.let { lineOf(it, marker) } ?: -1 },
                follow.top?.let { marker -> document?.let { lineOf(it, marker) }?.let { ByFailedLine.frameLine(path, it) } ?: "" },
            )
        }
        if (close) following.values.forEach(Tracked::dispose)
        val job = scope.launch(Dispatchers.IO) { moves.forEach(::write) }
        synchronized(lock) {
            writes.removeAll { it.isCompleted }
            writes += job
        }
        return job
    }

    /** The lines a failure has moved to in one file: null for a line not in it, -1 or empty for one gone. */
    private class Moved(val url: String, val date: Date, val failedLine: Int?, val topLine: String?)

    private fun write(moved: Moved) {
        val storage = TestStateStorage.getInstance(project)
        val record = storage.getState(moved.url) ?: return
        // a newer run's record has lines of its own
        if (record.date != moved.date) return
        val failedLine = moved.failedLine ?: record.failedLine
        val topLine = moved.topLine ?: record.topStacktraceLine
        if (failedLine == record.failedLine && topLine == record.topStacktraceLine) return
        storage.writeState(
            moved.url,
            TestStateStorage.Record(record.magnitude, record.date, record.configurationHash, failedLine, record.failedMethod, record.errorMessage, topLine),
        )
    }

    @TestOnly
    suspend fun awaitWrites() {
        synchronized(lock) { writes.toList() }.joinAll()
    }

    override fun dispose() {
        synchronized(lock) {
            tracked.values.forEach { it.values.forEach(Tracked::dispose) }
            tracked.clear()
        }
    }

    companion object {
        fun getInstance(project: Project): ByTestFailedLines = project.service()

        /**
         * The statement on the 1-based [line] of [document], as a failure marks it: the line without its
         * indentation and trailing blanks; null for a line not in it, or a blank one.
         */
        fun statement(document: Document, line: Int): TextRange? {
            if (line < 1 || line > document.lineCount) return null
            val start = document.getLineStartOffset(line - 1)
            val end = document.getLineEndOffset(line - 1)
            val text = document.charsSequence
            var first = start
            while (first < end && text[first].isWhitespace()) first++
            var last = end
            while (last > first && text[last - 1].isWhitespace()) last--
            return if (first < last) TextRange(first, last) else null
        }

        private fun marker(document: Document, line: Int): RangeMarker? =
            statement(document, line)?.let { document.createRangeMarker(it) }

        private fun lineOf(document: Document, marker: RangeMarker): Int? =
            if (marker.isValid && marker.startOffset < marker.endOffset) document.getLineNumber(marker.startOffset) + 1 else null
    }
}
