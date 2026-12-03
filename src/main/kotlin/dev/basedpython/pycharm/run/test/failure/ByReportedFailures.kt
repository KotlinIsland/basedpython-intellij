package dev.basedpython.pycharm.run.test.failure

import com.intellij.execution.testframework.sm.runner.SMTestProxy
import dev.basedpython.pycharm.run.test.report.ByTestReport
import dev.basedpython.pycharm.run.test.report.ByTestRunReports

/**
 * A failure read from the `byTestReport` `by`'s reporter sent of the test: its frames as data, each at
 * its project file's line, the `.by`'s of a `.by` test, with nothing of pytest's text read. A test the
 * run sent no report of — a run of plain pytest, of Django's runner, or of a `by` without the report —
 * is read by [fallback].
 *
 * The message is the one the platform keeps of the test, its `testFailed`'s, as the traceback's reader
 * gives it too; pytest's line of the exception where that has none.
 *
 * A test whose call failed and whose teardown then raised too has the call's frames, the ones its report
 * holds, as its failure is the call's.
 */
internal class ByReportedFailures(
    private val reports: ByTestRunReports,
    private val fallback: ByTestFailureSource = ByTracebackText,
) : ByTestFailureSource {

    override fun failure(proxy: SMTestProxy): ByTestFailure? {
        val report = reports.of(proxy)?.report ?: return fallback.failure(proxy)
        val message = proxy.errorMessage?.takeIf { it.isNotBlank() } ?: report.exception?.let(::line)
        if (message == null && report.frames.isEmpty()) return null
        return ByTestFailure(message, frames(report.frames))
    }

    /**
     * The frames the results tree opens a failed test at, given only the text the platform keeps of its
     * failure: the report's, of the test that failed with [stacktrace], or null for a test the run sent
     * no report of.
     */
    fun frames(stacktrace: String): List<ByTestFrame>? = reports.ofStacktrace(stacktrace)?.report?.let { frames(it.frames) }

    /** [frames], each at its line as it is now that Accept Actual may have moved it ([ByTestRunReports.line]). */
    private fun frames(frames: List<ByTestReport.Frame>): List<ByTestFrame> =
        frames.map { ByTestFrame(it.file, reports.line(it.file, it.line), it.function, fromProject = true) }

    private fun line(raised: ByTestReport.Raised): String = raised.message?.let { "${raised.type}: $it" } ?: raised.type
}
