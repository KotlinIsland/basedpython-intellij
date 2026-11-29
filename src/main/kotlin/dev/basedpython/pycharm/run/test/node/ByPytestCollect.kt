package dev.basedpython.pycharm.run.test.node

import dev.basedpython.pycharm.lsp.ByCommandFlags
import dev.basedpython.pycharm.run.test.ByPytest

/**
 * Something that stopped a test from being collected.
 *
 * @param target the pytest target it happened in, as pytest reports it — the project's `.by` or `.py`
 *   in a run in place, the *transpiled* `.py` in a staged one — or null when nothing narrower than
 *   the run itself is to blame (a `by` diagnostic, a missing binary).
 * @param source how [target] is read, as a [ByCollectedNode]'s is
 * @param line the 0-based line of [target]'s file the error was raised at, where it is known
 * @param summary the one line of [message] that says what went wrong, where `by` picked one: the row
 *   shows it, and the first line of [message] without it
 */
internal data class ByCollectionError(
    val target: String?,
    val message: String,
    val source: ByTestSource = ByTestSource.TRANSPILED,
    val line: Int? = null,
    val summary: String? = null,
)

/**
 * Which pytest run a node id came from, which is the difference between a path that stands for a
 * `.by` source and one that *is* the file on disk, and how the node is run.
 *
 * A `by` whose `by run` takes `--in-place` collects every test of the project in one run: pytest in
 * the project's own directories, `.by` and `.py` test modules alike, each named as the project holds
 * it ([IN_PLACE]). One whose `by run` stages the project needs two, because that tree holds the
 * python of each `.by` and pytest walks it (`by build`: "Transpile all .by files") — a project whose
 * tests live in `.py` files hands it nothing to collect, while plain `pytest` in the project collects
 * them all — so the view collects from both and combines ([TRANSPILED], [PYTHON]).
 */
internal enum class ByTestSource {
    /** From `by run pytest` of a staged tree: the path names a transpiled `.py` standing for a `.by` source. */
    TRANSPILED,

    /** From plain `pytest` in the project: the path names a real `.py` file. */
    PYTHON,

    /** From `by run --in-place pytest`: the path names the project's own file, `.by` or `.py`. */
    IN_PLACE,
}

/** One collected test, and where it was collected from. */
internal data class ByCollectedNode(val nodeId: String, val source: ByTestSource)

/** Everything a `--collect-only` run had to say: the nodes it found, and what went wrong. */
internal data class ByCollection(
    val nodes: List<ByCollectedNode> = emptyList(),
    val errors: List<ByCollectionError> = emptyList(),
    /** The paths of files whose editor text differs from what was collected, as their nodes' targets. */
    val unsavedFiles: Set<String> = emptySet(),
) {
    /** The two runs' results, side by side; neither can shadow the other's tests. */
    operator fun plus(other: ByCollection): ByCollection =
        ByCollection(nodes + other.nodes, errors + other.errors, unsavedFiles + other.unsavedFiles)
}

/**
 * Reads the test tree out of `by run --in-place pytest --collect-only -q`, or of `by run --in-build
 * pytest --collect-only -q` from a `by` whose `by run` stages the project.
 *
 * Quiet mode is what makes this parseable: plain `--collect-only` prints an indented
 * `<Module …>` / `<Class …>` / `<Function …>` listing whose shape varies with pytest's version and
 * plugins, while `-q` prints one node id per line and a `N tests collected` footer. Node ids are
 * also exactly what the run configuration takes as a target, so a line of this output can be handed
 * straight back to [ByPytest] to run it.
 *
 * The output shapes below were taken from a real run (by ruff/0.0.1, pytest 8.4.1):
 *
 * ```
 * tests/test_math.py::test_add
 * tests/test_math.py::test_param[1-2]
 * tests/test_math.py::TestGroup::test_in_class
 *
 * 7 tests collected in 0.00s
 * ```
 *
 * A file that raises while being imported is still an error pytest reports *around* a successful
 * collection of everything else, on stdout, in the short summary:
 *
 * ```
 * ERROR tests/test_pyerr.py - RuntimeError: boom at import
 * ```
 *
 * A project that does not type-check never reaches pytest at all: `by run` transpiles first, and a
 * failure there exits non-zero having written its diagnostics to *stderr* with no node ids on
 * stdout. That is [summarize]'s case.
 */
internal object ByPytestCollect {

    /** Ask pytest to collect without running. */
    const val COLLECT_ONLY: String = "--collect-only"

    /** One node id per line instead of the indented object listing; see the class doc. */
    const val QUIET: String = "-q"

    /**
     * The arguments that follow `by run`, for a `by` whose `by run` runs [inPlace] or not.
     *
     * In place, `--in-place`: collection walks the project, where `by`'s pytest plugin collects each
     * `.by` test module. Otherwise [ByPytest.IN_BUILD], for the same reason a run needs it: collection
     * walks the working directory, and without it that is the project, where every test is still a
     * `.by` — measured, a bare `by run pytest --collect-only` collected 0 items in a src layout and a
     * flat layout alike.
     */
    fun arguments(inPlace: Boolean): List<String> =
        listOf(if (inPlace) ByCommandFlags.IN_PLACE_FLAG else ByPytest.IN_BUILD, ByPytest.MODULE, COLLECT_ONLY, QUIET)

    /**
     * The arguments for the plain-pytest half, run as `python -m pytest` in the project itself.
     *
     * Each of [buildDirectories] is ignored because it holds what `by build` transpiled: collecting
     * there would report every `.by` test a second time, as the generated `.py` it was written to.
     * pytest skips dot-directories (so `.venv`) on its own.
     */
    fun pythonArguments(buildDirectories: List<String>): List<String> =
        listOf("-m", ByPytest.MODULE, COLLECT_ONLY, QUIET) + buildDirectories.map { "--ignore=$it" }

    /**
     * A node id line: a path ending in `.py`, or `.by` in a run in place, optionally followed by
     * `::`-separated names.
     *
     * The path may not contain whitespace, but everything after `::` may — a parametrized case is
     * `test_add[1 - 2]` whenever the parameters render with spaces. Anchoring at both ends is what
     * keeps the lines of a failure report out: `_____ ERROR collecting tests/test_x.py _____` and
     * `tests/test_x.py:6: in <module>` both carry a `.py`, and neither is one of these.
     */
    private val NODE_ID = Regex("""^(\S+\.(?:py|by))(?:::(.+))?$""")

    /** A short-summary error line: `ERROR tests/test_x.py - RuntimeError: boom`. */
    private val ERROR_LINE = Regex("""^ERROR\s+(\S+?)(?:\s+-\s+(.*))?$""")

    /** A `by` diagnostic's first line: `error[unresolved-import]: Cannot resolve …`. */
    private val BY_DIAGNOSTIC = Regex("""^error(\[[^]]*])?:.*""")

    /** The location line under a `by` diagnostic: ` --> tests/test_x.by:1:8`. */
    private val BY_LOCATION = Regex("""^-->\s*(\S+)""")

    /** `by`'s footer when it refuses to run: `Found 398 diagnostics` / `Found 1 diagnostic`. */
    private val DIAGNOSTIC_COUNT = Regex("""Found (\d+) diagnostics?""")

    /**
     * What [stdout] and [stderr] of one collection run amount to.
     *
     * pytest writes both the node ids and its own error summary to stdout; [stderr] carries `by`'s
     * diagnostics, and is only consulted when the run failed without collecting anything, since a
     * successful collection can still print warnings there.
     */
    fun parse(
        stdout: String,
        stderr: String,
        exitCode: Int,
        source: ByTestSource = ByTestSource.TRANSPILED,
    ): ByCollection {
        val nodeIds = ArrayList<String>()
        val errors = ArrayList<ByCollectionError>()
        for (raw in stdout.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (NODE_ID.matches(line)) {
                nodeIds += line
                continue
            }
            val error = ERROR_LINE.matchEntire(line) ?: continue
            errors += ByCollectionError(
                target = error.groupValues[1],
                message = error.groupValues[2].ifBlank { COLLECTION_FAILED },
            )
        }
        if (nodeIds.isEmpty() && errors.isEmpty() && exitCode != 0 && exitCode != NO_TESTS_COLLECTED) {
            errors += ByCollectionError(null, summarize(stderr, stdout, exitCode))
        }
        return ByCollection(nodeIds.distinct().map { ByCollectedNode(it, source) }, errors)
    }

    /**
     * One line describing a run that produced no tests and no pytest error of its own.
     *
     * `by run` type-checks the project and refuses to run anything while it has diagnostics —
     * pytest is never reached, so *every* test disappears from the view because of code that may
     * have nothing to do with the tests. That is by far the most confusing way for this to fail,
     * and the one users hit when the IDE disagrees with the `pytest --collect-only` they just ran
     * by hand, so it is reported as what it is. Its own count is the summary: quoting the first of
     * 398 diagnostics would suggest that one is special.
     *
     * A single diagnostic is worth quoting, though: the first `error:` line says what is wrong and
     * the ` --> ` line under it says where, while the pages of `info:` context that follow are
     * dropped. Anything else falls back to the first line of output there is, and to the exit code
     * when there is none. The whole report is in *View Collection Output* either way.
     */
    private fun summarize(stderr: String, stdout: String, exitCode: Int): String {
        val lines = (stderr.lineSequence() + stdout.lineSequence())
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val diagnostics = lines.firstNotNullOfOrNull { DIAGNOSTIC_COUNT.matchEntire(it) }
            ?.groupValues?.get(1)?.toIntOrNull()
        if (diagnostics != null && diagnostics > 1) {
            return "by run stopped on $diagnostics diagnostics, so no tests were collected — " +
                "the project has to type-check before its tests can run"
        }
        val diagnostic = lines.indexOfFirst { BY_DIAGNOSTIC.matches(it) }
        if (diagnostic >= 0) {
            val message = lines[diagnostic]
            val where = lines.getOrNull(diagnostic + 1)?.let { BY_LOCATION.find(it)?.groupValues?.get(1) }
            return if (where == null) message else "$message ($where)"
        }
        return lines.firstOrNull() ?: "by run pytest --collect-only exited with code $exitCode"
    }

    /**
     * True when [output] is an interpreter saying it has no pytest.
     *
     * The plain-pytest half is best-effort: a project whose tests are all `.by` need not have pytest
     * importable by the interpreter *this* half picks, and reporting that as a collection error
     * would put a red node under every such project for a run that had nothing to contribute.
     */
    fun isPytestMissing(output: String): Boolean = NO_PYTEST.containsMatchIn(output)

    private val NO_PYTEST = Regex("No module named pytest", RegexOption.IGNORE_CASE)

    private const val COLLECTION_FAILED = "collection failed"

    /**
     * pytest's exit code for "collection ran fine and found nothing", which `by run` passes
     * through unchanged (observed: a project with no test file exits 5 having printed
     * `no tests collected in 0.00s`). An empty tree already says this; an error node would be
     * saying it twice, in red.
     */
    private const val NO_TESTS_COLLECTED = 5
}
