package dev.basedpython.pycharm.run.test.node

import com.intellij.util.system.OS
import dev.basedpython.pycharm.lsp.ext.ByTestCollectionOutput
import dev.basedpython.pycharm.run.model.ByCollectionOutputAnswer
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Renders what `by/testCollectionOutput` said as the text *View Collection Output* opens: how the last
 * collection of the project ran, and everything it wrote.
 *
 * Kept because the tree can only ever be a summary, and the question it cannot answer is the one users
 * have when a collection failed, or found other tests than they expected: *why?* The answer is in this
 * text and nowhere else: `by`'s own staging output, as `by check` writes what it reports, then pytest's
 * report of what it collected, its `ERRORS` section and summary among it, in the order written.
 *
 * Pure, so the rendering is a test's subject; [ByTestNodeService.showCollectionOutput] asks and opens.
 */
internal object ByCollectionOutput {

    /**
     * Name of the read-only tab; also what the user sees in the editor tab strip. A `.txt`, as the
     * plain text it is: IntelliJ IDEA put *This file was explicitly re-assigned to plain text* over a
     * plain-text `.log` (measured in 263.8311.100), and nothing over a `.txt`.
     */
    const val FILE_NAME: String = "basedpython-test-collection.txt"

    /**
     * The tab's text for [answer]. [static] when Settings' *Collect tests with* has `by` read the text,
     * where it collects nothing. [tempDirectory], [windows] and [zone] are where a collection run by hand
     * writes, how its command line is quoted, and the time zone its start is told in.
     */
    fun render(
        answer: ByCollectionOutputAnswer,
        static: Boolean,
        tempDirectory: Path = Path.of(System.getProperty("java.io.tmpdir")),
        windows: Boolean = OS.CURRENT == OS.Windows,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = when (answer) {
        is ByCollectionOutputAnswer.Wrote -> wrote(answer.output, tempDirectory, windows, zone)
        ByCollectionOutputAnswer.NoneYet -> if (static) NONE_STATIC else NONE_YET
        ByCollectionOutputAnswer.NotRunning -> NOT_RUNNING
        ByCollectionOutputAnswer.NotAnswered -> NOT_ANSWERED
        ByCollectionOutputAnswer.Unsupported -> UNSUPPORTED
    }

    private fun wrote(output: ByTestCollectionOutput, tempDirectory: Path, windows: Boolean, zone: ZoneId): String = buildString {
        val command = output.command
        if (command == null) {
            // Never started, as in a workspace the client does not trust: what it wrote is why.
            appendLine("by started no collection${output.cwd?.let { " of $it" }.orEmpty()}:")
            appendLine()
            appendLine(output.output.trimEnd())
            return@buildString
        }
        appendLine("by's last collection${output.cwd?.let { " of $it" }.orEmpty()}")
        output.startedAt?.let { appendLine("  started    ${startedAt(it, zone)}") }
        output.durationMs?.let { appendLine("  took       $it ms") }
        output.exitCode?.let { appendLine("  exit code  $it$EXIT_CODE_NOTE") }
        appendLine()
        appendLine("by ran, in ${output.cwd ?: "the project's root"}:")
        appendLine("  ${quoted(command, windows)}")
        appendLine()
        appendLine(RERUN_NOTE)
        appendLine("  ${quoted(rerunnable(command, tempDirectory), windows)}")
        appendLine()
        appendLine("--- what it wrote ---")
        if (output.cut) appendLine(CUT_NOTE)
        if (output.output.isBlank()) appendLine("(nothing)") else appendLine(output.output.trimEnd())
    }

    /**
     * [command] as it runs by hand: `--out` names a file of the server's, which it removes once read,
     * so the collection writes to one of the user's in [tempDirectory]; `--until-stdin-closes` ends it
     * with the server, which by hand is a shell, so it goes. Everything else as `by` ran it.
     */
    fun rerunnable(command: List<String>, tempDirectory: Path): List<String> {
        val arguments = ArrayList<String>(command.size)
        var index = 0
        while (index < command.size) {
            when (val argument = command[index]) {
                UNTIL_STDIN_CLOSES -> Unit
                OUT -> {
                    arguments += OUT
                    arguments += tempDirectory.resolve(OUT_FILE).toString()
                    index++
                }
                else -> if (argument.startsWith("$OUT=")) arguments += "$OUT=${tempDirectory.resolve(OUT_FILE)}" else arguments += argument
            }
            index++
        }
        return arguments
    }

    /** [arguments] as one line a shell runs as them: POSIX quoting, or cmd's on [windows]. */
    fun quoted(arguments: List<String>, windows: Boolean): String = arguments.joinToString(" ") { argument ->
        when {
            argument.isNotEmpty() && (if (windows) SAFE_ON_WINDOWS else SAFE).matches(argument) -> argument
            windows -> "\"" + argument.replace("\"", "\\\"") + "\""
            else -> "'" + argument.replace("'", "'\"'\"'") + "'"
        }
    }

    /** When it started, in [zone], as `by`'s RFC 3339 instant when it cannot be read as one. */
    private fun startedAt(rfc3339: String, zone: ZoneId): String = try {
        STARTED_AT.format(Instant.parse(rfc3339).atZone(zone))
    } catch (_: DateTimeParseException) {
        rfc3339
    }

    private const val OUT = "--out"
    private const val UNTIL_STDIN_CLOSES = "--until-stdin-closes"
    private const val OUT_FILE = "collected.json"

    /** What a POSIX shell takes as one word, unquoted. */
    private val SAFE = Regex("""[A-Za-z0-9_@%+=:,./-]+""")

    /** And cmd, whose paths hold backslashes and which expands `%`. */
    private val SAFE_ON_WINDOWS = Regex("""[A-Za-z0-9_@+=:,./\\-]+""")

    private val STARTED_AT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS (z)")

    /** The exit status is `by collect-tests`' own, so a 0 must not read as a collection that went well. */
    private const val EXIT_CODE_NOTE = " (by collect-tests' own: 0 whenever it got pytest's answer, errors and all)"

    private const val RERUN_NOTE =
        "To run it by hand, in the same directory: --out names a file by removes once read, so here it is one of yours, " +
            "and --until-stdin-closes, which ends the collection with the server, is left out:"

    private const val CUT_NOTE = "(by kept the start and the end of what it wrote; a line \"… N bytes cut …\" marks where the rest was)"

    private const val NONE_YET =
        "No collection of this project has finished yet. by collects the tests once it has started, and again whenever " +
            "the project changes; Refresh in the basedpython Tests window has it collect them again."

    private const val NONE_STATIC =
        "No collection has run: Settings | Languages & Frameworks | basedpython | Tests | Collect tests with is set to " +
            "by's reading of the text, so by collects nothing. Choose pytest there to have pytest collect the tests."

    private const val NOT_RUNNING = "by is not running, so there is no collection to show."

    private const val NOT_ANSWERED = "by did not answer by/testCollectionOutput; the basedpython log may say why."

    private const val UNSUPPORTED =
        "The running by does not tell what its collection wrote (by/testCollectionOutput); a newer by does."
}
