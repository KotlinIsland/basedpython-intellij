package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.testframework.sm.runner.GeneralTestEventsProcessor
import com.intellij.execution.testframework.sm.runner.SMTRunnerEventsAdapter
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.vfs.VirtualFile
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import com.intellij.util.concurrency.annotations.RequiresReadLock

/**
 * What `by`'s reporter told of each test of one run, beyond what the platform keeps of it: its
 * [ByTestReport], and its captured output taken apart, where the platform keeps it as one text. Kept by
 * the run's console properties, which the console disposes, so nothing of it outlives the run's tab,
 * and nothing of it is put in the platform's own holders: a proxy is the key here, not the holder.
 *
 * The run's converter writes it by node id ([recorder]), as the messages arrive; the run's events
 * processor says which proxy each node id became ([watch]), as it builds the tree.
 *
 * Where a report says where the expected value of a failed `==` is written, it is anchored in the file
 * [place] finds for its path as the report arrives ([reported]), for Accept Actual ([ByAcceptActual]);
 * what an accept moved of the lines of a file the reports name is read from those ([line]).
 *
 * @param place the file of the project a path of a report names, null to anchor nothing
 */
internal class ByTestRunReports(private val place: ((String) -> VirtualFile?)? = null) {

    /** Each test's captures, by its node id, as the converter wrote them. */
    private val byNodeId = ConcurrentHashMap<String, ByTestCapture>()

    /** Each test's captures, by the proxy the run's tree made of it. */
    private val byProxy = ConcurrentHashMap<SMTestProxy, ByTestCapture>()

    /** What a test's messages said, by its node id: what the run's converter writes. */
    fun recorder(nodeId: String): ByTestCapture = byNodeId.computeIfAbsent(nodeId) { ByTestCapture(this) }

    /**
     * [report] is the report of the test [nodeId]: kept, and the place of the expected value of its
     * failed `==`, where it says, anchored at once, before anything else can edit the file.
     */
    fun reported(nodeId: String, report: ByTestReport?) {
        val capture = recorder(nodeId)
        capture.report = report
        val range = report?.exception?.comparison?.rightRange ?: return
        val place = place ?: return
        capture.expected?.dispose()
        capture.expected = ByExpectedAnchor.anchor(range, place)
    }

    /** Every test's captures. */
    fun captures(): Sequence<ByTestCapture> = byNodeId.values.asSequence()

    /**
     * Whether a test of the run other than [capture]'s failed a `==` whose right side `by` said is where
     * [capture]'s is, [range]: the one assertion two tests ran, with different values, as a helper two
     * tests call does.
     */
    fun shares(capture: ByTestCapture, range: ByTestReport.SourceRange): Boolean = byNodeId.values.any { other ->
        val theirs = other.report?.exception?.comparison?.rightRange
        other !== capture && theirs != null && theirs.file == range.file && theirs.line == range.line &&
            theirs.endLine == range.endLine && theirs.start == range.start && theirs.end == range.end
    }

    /**
     * The 1-based [line] of the file a report names as [path], as it is now that accepts may have moved
     * it: each expected value before it holding what an accept wrote moves it by as many lines as that
     * has more than what the run left there, and back again once an undo puts that back.
     */
    @RequiresReadLock
    fun line(path: String, line: Int): Int {
        var moved = line
        for (capture in byNodeId.values) {
            ProgressManager.checkCanceled()
            val anchor = capture.expected?.takeIf { it.reported.file == path && it.reported.endLine < line } ?: continue
            moved += anchor.addedLines()
        }
        return moved
    }

    /** What the run told of [proxy], or null for a node it told nothing more of: a suite, or a run with no reporter. */
    fun of(proxy: SMTestProxy): ByTestCapture? = byProxy[proxy]

    /** Whether any test of the run has a report: whether `by`'s reporter speaks for it, and the card can be drawn. */
    val reported: Boolean get() = byNodeId.values.any { it.report != null }

    /** The session, as `by`'s `bySession` told of it, which the root's summary shows; null until it does, and where it never does. */
    @Volatile
    var session: ByTestSession? = null

    /** The workers pytest-xdist started, as `by`'s `byWorkers` told of them, which the root's summary shows; null until it does, and where it never does. */
    @Volatile
    var workers: ByTestWorkers? = null

    private val headerText = StringBuffer()

    /**
     * What pytest wrote before its first test: its header, which names the interpreter, pytest, its plugins
     * and the rootdir; what the root's summary shows of a session `by` sent no [session] of.
     */
    val header: String get() = headerText.toString()

    fun header(text: String) {
        headerText.append(text)
    }

    /**
     * The captures whose failure the platform keeps as [stacktrace], the details of its `testFailed`: what
     * the results tree hands over, alone, to open a failed test at its line.
     */
    fun ofStacktrace(stacktrace: String): ByTestCapture? =
        byNodeId.values.firstOrNull { it.details != null && it.details == stacktrace }

    /** Has [processor] say which proxy each test's node id became. */
    fun watch(processor: GeneralTestEventsProcessor) {
        processor.addEventsListener(object : SMTRunnerEventsAdapter() {
            override fun onTestStarted(test: SMTestProxy, nodeId: String?, parentNodeId: String?) {
                if (nodeId != null) byProxy[test] = recorder(nodeId)
            }
        })
    }

    fun clear() {
        byNodeId.values.forEach { it.expected?.dispose() }
        byNodeId.clear()
        byProxy.clear()
        session = null
        workers = null
        headerText.setLength(0)
    }
}

/**
 * What a test's messages said beyond the platform's record: its [report], once it has finished, and its
 * output taken apart. Written by the run's converter, read by the card as it draws.
 *
 * pytest's captured log, its warnings and any other report section `by` sends as a `testStdErr` of its
 * own, starting with its heading and marked `bySection`; what the test wrote to its standard error
 * itself never is. So [stderr] is the test's own, and each section is in [sections].
 *
 * @property runs the run's reports this is one of, null for one of none
 */
internal class ByTestCapture(val runs: ByTestRunReports? = null) {

    @Volatile
    var report: ByTestReport? = null

    /** Where the expected value of the test's failed `==` is, anchored as its report arrived; see [ByAcceptActual]. */
    @Volatile
    var expected: ByExpectedAnchor? = null

    /** Whether it is a subtest, a test in its test, as its `testStarted` said (`subtest='true'`). */
    @Volatile
    var subtest: Boolean = false

    /** Whether its actual value has been accepted. */
    @Volatile
    var accepted: Boolean = false

    /** pytest's report of the failure, as the test's `testFailed` gave it as `details`. */
    @Volatile
    var details: String? = null

    private val out = StringBuffer()
    private val err = StringBuffer()
    private val sectionList = Collections.synchronizedList(ArrayList<Section>())

    /** What the test wrote to its standard output. */
    val stdout: String get() = out.toString()

    /** What the test wrote to its standard error, without the sections `by` sends there. */
    val stderr: String get() = err.toString()

    /** Each section `by` sent, in order: the live log one record a message, each of them its own. */
    val sections: List<Section> get() = synchronized(sectionList) { sectionList.toList() }

    fun stdout(text: String) {
        out.append(text)
    }

    fun stderr(text: String) {
        err.append(text)
    }

    fun section(key: String, phase: String?, text: String) {
        sectionList += Section(key, phase, text)
    }

    /**
     * A section `by` sent of the test: its [key], `log`, `warnings`, `live log` or what pytest titled
     * another with, the [phase] it is of, where it is of one, and its [text], heading and all.
     */
    data class Section(val key: String, val phase: String?, val text: String) {
        companion object {
            const val LOG = "log"
            const val LIVE_LOG = "live log"
            const val WARNINGS = "warnings"
        }
    }
}
