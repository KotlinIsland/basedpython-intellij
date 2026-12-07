package dev.basedpython.pycharm.run.model

import com.google.gson.Gson
import com.google.gson.JsonObject
import dev.basedpython.pycharm.lsp.ext.ByEntryPointResponse
import dev.basedpython.pycharm.lsp.ext.ByTestCollectionOutput
import dev.basedpython.pycharm.lsp.ext.ByTestItemReply
import dev.basedpython.pycharm.lsp.ext.ByTestItemsResponse
import dev.basedpython.pycharm.run.main.ByMainFunction
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler

/**
 * What a real `by server` answered to `by/entryPoint` and `by/testItems` about a set of sources,
 * recorded in `by-replies/program-model.json`.
 *
 * Recorded rather than written by hand, because the point of asking the server is that the plugin no
 * longer has its own idea of what a signature means: a reply typed out here would be exactly that
 * idea again. Each entry holds the source text a file was given and the reply the server sent for
 * it, taken by opening a workspace of those files in `by server` and sending the two requests; to
 * cover a new source, add it and record again.
 */
internal object ByReplies {

    private val recorded: JsonObject by lazy {
        val stream = checkNotNull(ByReplies::class.java.getResourceAsStream("/by-replies/program-model.json")) {
            "by-replies/program-model.json missing from the test classpath"
        }
        stream.reader().use { Gson().fromJson(it, JsonObject::class.java) }
    }

    /** The reply to `by/entryPoint` for a file holding exactly [source]. */
    fun entryPoint(source: String, extension: String = "by"): ByEntryPointResponse {
        val entry = recorded.getAsJsonArray("entryPoints")
            .map { it.asJsonObject }
            .firstOrNull { it["source"].asString == source && it["extension"].asString == extension }
            ?: error("no recorded by/entryPoint reply for a .$extension holding:\n$source")
        return Gson().fromJson(entry["reply"], ByEntryPointResponse::class.java)
    }

    /** The reply to `by/testItems` for a test file holding exactly [source]. */
    fun testItems(source: String): List<ByTestItem> {
        val entry = recorded.getAsJsonArray("testItems")
            .map { it.asJsonObject }
            .firstOrNull { it["source"].asString == source }
            ?: error("no recorded by/testItems reply for a file holding:\n$source")
        return Gson().fromJson(entry["tests"], Array<ByTestItemReply>::class.java).map(ByTestItem::of)
    }

    /** The command line of `def main([signature]): ...`, as the server reads it. */
    fun main(signature: String): ByMainFunction =
        ByMainFunction.of(checkNotNull(entryPoint("def main($signature): ...\n").main) { "no main in $signature" })

    private val errorProbes: JsonObject by lazy {
        val stream = checkNotNull(ByReplies::class.java.getResourceAsStream("/by-replies/test-items-errors.json")) {
            "by-replies/test-items-errors.json missing from the test classpath"
        }
        stream.reader().use { Gson().fromJson(it, JsonObject::class.java) }
    }

    /**
     * A project whose tests pytest refuses in each way it can, and what a real `by` answered to
     * `by/testItems` about the whole of it, recorded in `by-replies/test-items-errors.json`: the files
     * by their paths from the project's root, and the answer, read as lsp4j reads it off the wire.
     * The project's root is `/probe` in the answer, and the home directory `/home/me`; the rest is as
     * `by` sent it.
     */
    class ErrorProbe(val files: Map<String, String>, val answer: ByTestItemsResponse) {
        /** The path from the project's root of the file a `file:///probe/…` URI of the answer names. */
        fun pathOf(uri: String): String = uri.removePrefix(PROBE_ROOT).also { check(it != uri) { "$uri is not the probe's" } }
    }

    /** The probe recorded as [name]. */
    fun errorProbe(name: String): ErrorProbe {
        val entry = errorProbes.getAsJsonArray("probes").map { it.asJsonObject }.firstOrNull { it["name"].asString == name }
            ?: error("no recorded probe $name")
        return ErrorProbe(
            files = entry.getAsJsonObject("files").entrySet().associate { (path, text) -> path to text.asString },
            answer = MessageJsonHandler(emptyMap()).gson.fromJson(entry["answer"], ByTestItemsResponse::class.java),
        )
    }

    /** The version of `by` the probes were recorded with. */
    val errorProbesBy: String get() = errorProbes["by"].asString

    private val outputProbes: JsonObject by lazy {
        val stream = checkNotNull(ByReplies::class.java.getResourceAsStream("/by-replies/test-collection-output.json")) {
            "by-replies/test-collection-output.json missing from the test classpath"
        }
        stream.reader().use { Gson().fromJson(it, JsonObject::class.java) }
    }

    /**
     * A project and what a real `by` answered about its collection, recorded in
     * `by-replies/test-collection-output.json` from `by` main at `69ec4b6c6` with pytest 9.2.0: [items],
     * `by/testItems` for the whole project once it was not collecting; [output], `by/testCollectionOutput`
     * with the project's uri then; [before], its answer before any collection had finished. Read as lsp4j
     * reads them off the wire, the project's root written `/probe`, the interpreter's directory `/python`
     * and the temporary directory `/tmp`.
     */
    class OutputProbe(
        val files: Map<String, String>,
        val items: ByTestItemsResponse,
        val output: ByTestCollectionOutput,
        val before: ByTestCollectionOutput?,
    ) {
        /** The path from the project's root of the file a `file:///probe/…` URI of the answer names. */
        fun pathOf(uri: String): String = uri.removePrefix(PROBE_ROOT).also { check(it != uri) { "$uri is not the probe's" } }
    }

    /**
     * The probe recorded as [name]: `clean`, `broken-conftest` (a `conftest.by` that does not parse),
     * `broken-import` (a test module using a `.by` that does not parse), `check-error` (a `by check` error
     * that transpiles), `cut` (more than 256 KiB of `by check`'s report) or `untrusted`.
     */
    fun outputProbe(name: String): OutputProbe {
        val entry = outputProbes.getAsJsonArray("probes").map { it.asJsonObject }.firstOrNull { it["name"].asString == name }
            ?: error("no recorded probe $name")
        val gson = MessageJsonHandler(emptyMap()).gson
        return OutputProbe(
            files = entry.getAsJsonObject("files").entrySet().associate { (path, text) -> path to text.asString },
            items = gson.fromJson(entry["testItems"], ByTestItemsResponse::class.java),
            output = gson.fromJson(entry["output"], ByTestCollectionOutput::class.java),
            before = entry["outputBefore"]?.takeUnless { it.isJsonNull }?.let { gson.fromJson(it, ByTestCollectionOutput::class.java) },
        )
    }

    /** The version of `by` the output probes were recorded with. */
    val outputProbesBy: String get() = outputProbes["by"].asString

    private val collectProbes: JsonObject by lazy {
        val stream = checkNotNull(ByReplies::class.java.getResourceAsStream("/by-replies/collect-tests.json")) {
            "by-replies/collect-tests.json missing from the test classpath"
        }
        stream.reader().use { Gson().fromJson(it, JsonObject::class.java) }
    }

    /**
     * A project and what a real `by` answered to `by/collectTests`, recorded in `by-replies/collect-tests.json`
     * from `by` main at `69ec4b6c6` with pytest 9.2.0: [items], `by/testItems` for the whole project with
     * [testCollection] once it was not collecting; [collected], `by/collectTests` with no params, or null
     * where it was answered with [error]; [after], `by/testItems` once that was answered; and [entry], the
     * rest of the recording, read as it was written. Read as lsp4j reads them off the wire, the project's
     * root written `/probe`.
     */
    class CollectProbe(
        val files: Map<String, String>,
        val testCollection: String,
        val items: ByTestItemsResponse,
        val collected: ByTestItemsResponse?,
        val error: JsonObject?,
        val after: ByTestItemsResponse?,
        val entry: JsonObject,
    )

    /**
     * The probe recorded as [name]: `clean`, `broken-conftest`, `broken-import` and `untrusted` as for
     * [outputProbe], `static` (the tests read from the text, beside a test made by a `parametrize`) or
     * `cancel` (its request cancelled 300 ms in, while a `conftest.by` sleeps 3 s).
     */
    fun collectProbe(name: String): CollectProbe {
        val entry = collectProbes.getAsJsonArray("probes").map { it.asJsonObject }.firstOrNull { it["name"].asString == name }
            ?: error("no recorded probe $name")
        val gson = MessageJsonHandler(emptyMap()).gson
        fun answer(key: String) = entry[key]?.takeUnless { it.isJsonNull }?.let { gson.fromJson(it, ByTestItemsResponse::class.java) }
        return CollectProbe(
            files = entry.getAsJsonObject("files").entrySet().associate { (path, text) -> path to text.asString },
            testCollection = entry["testCollection"].asString,
            items = checkNotNull(answer("testItems")),
            collected = answer("collectTests"),
            error = entry["collectTestsError"]?.takeUnless { it.isJsonNull }?.asJsonObject,
            after = answer("testItemsAfter"),
            entry = entry,
        )
    }

    /** The version of `by` the collect probes were recorded with. */
    val collectProbesBy: String get() = collectProbes["by"].asString

    private val startProbes: JsonObject by lazy {
        val stream = checkNotNull(ByReplies::class.java.getResourceAsStream("/by-replies/collect-start.json")) {
            "by-replies/collect-start.json missing from the test classpath"
        }
        stream.reader().use { Gson().fromJson(it, JsonObject::class.java) }
    }

    /**
     * What a real `by` told a client as a collection started and ended, recorded in
     * `by-replies/collect-start.json` from `by` main at `4b2da6a42` with pytest 9.2.0, the client asking
     * `by/testItems` for the whole project on each `by/testItemsChanged` without a uri, as the plugin
     * does: [probe] the project, its `by/testItems` once settled as [CollectProbe.items] and the rest of
     * the recording as its [CollectProbe.entry]; [answers], each `by/testItems` the notifications drew, in
     * order. `save` is a save that adds `test_mul` to `tests/test_calc.by` while pytest collects,
     * `collect-tests` a `by/collectTests` from idle, and `static-save` the save while the tests are read
     * from the text; each project's conftest sleeps 2 s.
     */
    class StartProbe(val probe: CollectProbe, val answers: List<ByTestItemsResponse>)

    fun startProbe(name: String): StartProbe {
        val entry = startProbes.getAsJsonArray("probes").map { it.asJsonObject }.firstOrNull { it["name"].asString == name }
            ?: error("no recorded probe $name")
        val gson = MessageJsonHandler(emptyMap()).gson
        val probe = CollectProbe(
            files = entry.getAsJsonObject("files").entrySet().associate { (path, text) -> path to text.asString },
            testCollection = entry["testCollection"].asString,
            items = gson.fromJson(entry["testItems"], ByTestItemsResponse::class.java),
            collected = null,
            error = null,
            after = null,
            entry = entry,
        )
        val answers = entry.getAsJsonArray("events").map { it.asJsonObject }
            .filter { it["event"].asString == "testItemsAnswered" }
            .map { gson.fromJson(it["answer"], ByTestItemsResponse::class.java) }
        return StartProbe(probe, answers)
    }

    /** The version of `by` the start probes were recorded with. */
    val startProbesBy: String get() = startProbes["by"].asString

    /**
     * A pytest run of a project with a test of each outcome pytest has — a setup error, a teardown error
     * after a passing call and after a failing one, an xfail, an xpass and a strict one, a skip, a test
     * that logs and warns — and with subtests of pytest's `subtests` and of unittest's `subTest`, run by
     * a real `by` as `BY_TEST_REPORTER=teamcity by run --in-place pytest -v`, recorded in
     * `by-replies/pytest-teamcity.json`: the files by their paths from the project's root, and what the
     * run wrote to its standard output, the project's root written `/probe` and nothing else changed.
     */
    fun pytestTeamcity(): TeamcityRun = teamcityRun("pytest-teamcity.json")

    /**
     * A pytest run of a project with what `by`'s `byTestReport` tells of — a failed `==` of dicts, of
     * multi-line strings and of a parametrized `n * n == sq`, an exception raised in a helper, one in the
     * standard library, one raised `from` another and one while another was handled, an `ExceptionGroup`,
     * output, logging and a warning, a setup and a teardown error, an xfail, an xpass and a strict one, a
     * skip, pytest's `subtests`, a parametrized fixture and a parametrize with `ids=`, and, from `by`
     * eb5c0c1b8, exception groups with their members (one of 18 members, one of them a group, of which
     * python writes 15; one raised from a cause, with a member raised from one; one that is a cause; one
     * nested deeper than python writes), a failed call and a failed setup each followed by a failed
     * teardown, one of a group, and a test that logs before, in and after a subtest, and, from `by`
     * 0d7749c5a, explanations pytest cuts: of a long `==`, of a long `not in`, of `a == b or c == d`,
     * which keeps pytest's own lines, and of a teardown's `==` after the call failed, and, from `by`
     * af91774d5, the session (`bySession`), the `reason` and `skippedAt` of a skip in the test, of `skipif`
     * and of a skip in a fixture, of an `xfail(run=False)` and of `pytest.xfail()`, and what subtests were
     * given (`subtest`): a message alone, keywords alone, both, and keywords that read more than one way —
     * run as [pytestTeamcity]'s is, recorded in `by-replies/pytest-report.json`, the interpreter's own
     * directory written `/python`; as its run `liveLog`, three of its tests again with `-o log_cli=true`;
     * and as its run `xdist`, two of its tests again with `-n 2`, pytest-xdist 3.8.0, pytest-timeout 2.4.0,
     * pytest-mock 3.17.0 and pytest-rerunfailures 16.7 installed.
     */
    fun pytestReport(): TeamcityRun = teamcityRun("pytest-report.json")

    /**
     * A pytest run of failed `==`s, for where `by` (c8866b2e9, recorded at dcd3b1fc4) says the right side is written, its
     * `rightRange`, whether that is a literal, in a loop's body (`repeated`, from 45f47bd25) and in the test's own function
     * (`inTest`, from dcd3b1fc4), the actual value as one
     * (`actualLiteral`), and both sides as their very characters, every control character and half of a surrogate pair
     * a teamcity escape and the stream UTF-8 throughout (from bd3fcbe62): of an int,
     * a string, a multi-line string, a dict, a list, an object with no literal, a non-ASCII string, a
     * right side on a line of its own and one over several, a triple-quoted string, quotes and
     * backslashes, a raw string, a concatenation, a name, an assert in a helper beside the test and in
     * another module, a walrus, a string beside an int, bytes, an f-string, a `.by` test, and a test that
     * saves its own file, with a comment and with code, before it fails; and, in `test_values.py`, an
     * int, a float, `-0.0`, a bool, `None`, bytes, a tuple, a list, a dict, a set, a nested value, a
     * string of escapes and half a surrogate pair, a multi-line dict right side, a name and a call on the
     * right, a chain failing at its middle and at its last pair, a parametrized test, an assert in a loop,
     * a subtest, a helper two tests fail, an empty set, a frozenset and a nan, an assert in a `while`, in a function
     * defined in a `for`'s body and in a loop's `else`, an astral character, a str of the two halves of a surrogate
     * pair, an escape character and a carriage return into a triple-quoted string, an assert in a function defined in
     * the test and in a method of a class defined in it, and in a test whose decorator sets no `__wrapped__`; in the
     * latin-1 `test_latin1.py`, a `€` and an `è`; in the `.by`, an int, a transpile-written enum qualifier on
     * the right and on the left, an assert in a trailing lambda's block, `once` and not, and in a helper; run as
     * [pytestTeamcity]'s is, recorded in `by-replies/pytest-accept.json`.
     */
    fun pytestAccept(): TeamcityRun = teamcityRun("pytest-accept.json")

    /**
     * A run recorded as [pytestTeamcity] describes, with [runs] of some of its tests again, each by its
     * name, with more arguments.
     */
    class TeamcityRun(val by: String, val files: Map<String, String>, private val output: String, private val runs: Map<String, String>) {
        /** What the run wrote, as if the project's root were [root]. */
        fun output(root: String): String = output.replace(PROBE_DIRECTORY, root)

        /** What the run [name] wrote, as if the project's root were [root]. */
        fun output(name: String, root: String): String = runs.getValue(name).replace(PROBE_DIRECTORY, root)
    }

    private fun teamcityRun(name: String): TeamcityRun {
        val stream = checkNotNull(ByReplies::class.java.getResourceAsStream("/by-replies/$name")) {
            "by-replies/$name missing from the test classpath"
        }
        val recorded = stream.reader().use { Gson().fromJson(it, JsonObject::class.java) }
        return TeamcityRun(
            by = recorded["by"].asString,
            files = recorded.getAsJsonObject("files").entrySet().associate { (path, text) -> path to text.asString },
            output = recorded["output"].asString,
            runs = recorded.getAsJsonObject("runs")?.entrySet()?.associate { (run, it) -> run to it.asJsonObject["output"].asString }.orEmpty(),
        )
    }

    private const val PROBE_DIRECTORY = "/probe"

    private const val PROBE_ROOT = "file:///probe/"
}
