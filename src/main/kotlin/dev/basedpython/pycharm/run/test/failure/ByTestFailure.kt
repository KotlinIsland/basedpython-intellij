package dev.basedpython.pycharm.run.test.failure

import com.intellij.execution.testframework.sm.runner.SMTestProxy

/**
 * One frame of a failed test's traceback: the file as the run wrote it — relative to the directory
 * pytest ran in, or absolute — its 1-based [line], and the [function] it is in, when the traceback
 * says.
 *
 * @property fromProject whether a relative [path] is from the project's directory, as `by`'s report
 *   writes it, rather than from the directory pytest ran in, as its traceback does
 */
internal data class ByTestFrame(val path: String, val line: Int, val function: String?, val fromProject: Boolean = false)

/** What a test's failure says: its [message], and its [frames], the outermost first. */
internal data class ByTestFailure(val message: String?, val frames: List<ByTestFrame>)

/**
 * Where a finished test's failure is read from: the one seam between how a run reports a failure and
 * what is kept of it ([ByFailedLine]) and marked in the editor ([ByTestFailedLineInspection]).
 *
 * A test `by`'s reporter sent a `byTestReport` of has its frames read from that, as data
 * ([ByReportedFailures]); any other, as of plain pytest or of Django's runner, from the traceback text
 * the runner writes, pytest's or unittest's ([ByTracebackText]).
 */
internal fun interface ByTestFailureSource {
    /** [proxy]'s failure, or null when it did not fail or says nothing of how. */
    fun failure(proxy: SMTestProxy): ByTestFailure?
}

/** A failure read from the test's traceback, which the SM runner keeps as its stack trace. */
internal object ByTracebackText : ByTestFailureSource {

    override fun failure(proxy: SMTestProxy): ByTestFailure? {
        val details = proxy.stacktrace
        val message = proxy.errorMessage?.takeIf { it.isNotBlank() }
        if (details.isNullOrBlank()) return message?.let { ByTestFailure(it, emptyList()) }
        return ByTestFailure(message ?: ByTracebacks.errorLine(details), ByTracebacks.frames(details))
    }
}

/**
 * Reads the frames of a Python traceback as the test runners write it, in any of pytest's `--tb`
 * styles and Python's own:
 *  - `long`, pytest's default: each entry is the function's source up to the line that ran, marked
 *    `>`, then `path:line: ` — or `path:line: ExceptionName` for the last — with entries apart by a
 *    `_ _ _` line; the function is the `def` its source starts with, after any decorators;
 *  - `short`, and the middle entries of `auto`: `path:line: in function`, then the line;
 *  - `line`: the one `path:line: message` of where it was raised;
 *  - `native`, and unittest's: `File "path", line N, in function`.
 *
 * Of an exception raised while another was handled only the last traceback counts, the one the test
 * failed with; and nothing after the traceback, such as a captured output section, is read, nor the
 * report of another phase after it: `by` sends a test whose call failed and whose teardown then failed
 * too as the call's failure, with the teardown's report after it under `_____ ERROR at teardown of
 * test_x _____`, and the test failed where its call did.
 */
internal object ByTracebacks {

    /** `tests/test_x.by:12: ` and `tests/test_x.by:12: AssertionError` (long), `x.py:3: in f` (short). */
    private val LOCATION = Regex("""^(\S.*?):(\d+):(?: (.*))?$""")

    private val NATIVE = Regex("""^\s*File "(.+)", line (\d+), in (.+)$""")

    private val DEF = Regex("""^\s*(?:async\s+)?def\s+([A-Za-z_]\w*)""")

    /** What parts a long traceback's entries. */
    private val SEPARATOR = Regex("""^(?:_ )+_?\s*$""")

    /** What a traceback of an exception raised while handling another follows. */
    private val CHAINED = setOf(
        "The above exception was the direct cause of the following exception:",
        "During handling of the above exception, another exception occurred:",
    )

    /** `----- Captured stdout call -----`, which pytest puts after a traceback. */
    private val SECTION = Regex("""^-{3,} .*Captured.* -{3,}$""")

    /** `_____ ERROR at teardown of test_x _____`: pytest's heading of a report, which starts another one. */
    private val HEADING = Regex("""^_{3,} \S.* _{3,}$""")

    /** The marker of the lines pytest writes the exception on. */
    private const val ERROR_LINE = "E "

    fun frames(text: String): List<ByTestFrame> {
        val frames = ArrayList<ByTestFrame>()
        // the function a long entry's source starts with, once it has been seen
        var function: String? = null
        // a short entry's line is no source of a long one's function
        var inShortEntry = false
        for (line in report(text)) {
            when {
                line.trim() in CHAINED -> {
                    frames.clear()
                    function = null
                    inShortEntry = false
                }
                SEPARATOR.matches(line) -> {
                    function = null
                    inShortEntry = false
                }
                else -> {
                    val native = NATIVE.matchEntire(line)
                    if (native != null) {
                        frames += ByTestFrame(native.groupValues[1], native.groupValues[2].toInt(), native.groupValues[3].trim())
                        continue
                    }
                    val location = LOCATION.matchEntire(line)?.takeIf { plausible(it.groupValues[1]) }
                    if (location != null) {
                        val rest = location.groupValues[3]
                        val short = rest.startsWith("in ")
                        val named = if (short) rest.removePrefix("in ").trim() else function
                        frames += ByTestFrame(location.groupValues[1], location.groupValues[2].toInt(), named)
                        function = null
                        inShortEntry = short
                        continue
                    }
                    if (function == null && !inShortEntry) DEF.find(line)?.let { function = it.groupValues[1] }
                }
            }
        }
        return frames
    }

    /** The first line pytest wrote the exception on, `E       AssertionError: …`, for a failure with no message. */
    fun errorLine(text: String): String? =
        report(text).firstOrNull { it.startsWith(ERROR_LINE) }?.removePrefix(ERROR_LINE)?.trim()?.takeIf { it.isNotEmpty() }

    /** The lines of [text] that are the failure's own report: up to a section, or another report, after it. */
    private fun report(text: String): Sequence<String> =
        text.lineSequence().takeWhile { !SECTION.matches(it) && !HEADING.matches(it) }

    /**
     * Whether what a line starts with can be a frame's path: not the line an exception or the
     * running line is written on, nor an argument's value, `x = 'a:1: b'`.
     */
    private fun plausible(path: String): Boolean =
        !path.startsWith(ERROR_LINE) && !path.startsWith(">") && !path.contains(" = ")
}
