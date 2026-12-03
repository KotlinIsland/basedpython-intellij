package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.testframework.sm.runner.GeneralTestEventsProcessor
import com.intellij.execution.testframework.sm.runner.SMTRunnerEventsAdapter
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * What `by`'s reporter told of each test of one run, beyond what the platform keeps of it: its
 * [ByTestReport], and its captured output taken apart, where the platform keeps it as one text. Kept by
 * the run's console properties, which the console disposes, so nothing of it outlives the run's tab,
 * and nothing of it is put in the platform's own holders: a proxy is the key here, not the holder.
 *
 * The run's converter writes it by node id ([recorder]), as the messages arrive; the run's events
 * processor says which proxy each node id became ([watch]), as it builds the tree.
 */
internal class ByTestRunReports {

    /** Each test's captures, by its node id, as the converter wrote them. */
    private val byNodeId = ConcurrentHashMap<String, ByTestCapture>()

    /** Each test's captures, by the proxy the run's tree made of it. */
    private val byProxy = ConcurrentHashMap<SMTestProxy, ByTestCapture>()

    /** What a test's messages said, by its node id: what the run's converter writes. */
    fun recorder(nodeId: String): ByTestCapture = byNodeId.computeIfAbsent(nodeId) { ByTestCapture() }

    /** What the run told of [proxy], or null for a node it told nothing more of: a suite, or a run with no reporter. */
    fun of(proxy: SMTestProxy): ByTestCapture? = byProxy[proxy]

    /** Whether any test of the run has a report: whether `by`'s reporter speaks for it, and the card can be drawn. */
    val reported: Boolean get() = byNodeId.values.any { it.report != null }

    private val headerText = StringBuffer()

    /** What pytest wrote before its first test: its header, which names the interpreter, pytest, its plugins and the rootdir. */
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
        byNodeId.clear()
        byProxy.clear()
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
 */
internal class ByTestCapture {

    @Volatile
    var report: ByTestReport? = null

    /** pytest's report of the failure, as the test's `testFailed` gave it as `details`. */
    @Volatile
    var details: String? = null

    /**
     * What the test's `testIgnored` said of it, why it was skipped or failed as expected, or its
     * `testFinished`, why `xfail` expected it to fail where it passed.
     */
    @Volatile
    var said: String? = null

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
