package dev.basedpython.pycharm.run.test.report

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.intellij.openapi.diagnostic.logger

/**
 * What `by`'s reporter tells of a finished test or subtest in its `byTestReport` service message, read
 * off the report pytest made of it: what the failure card draws, and what a failure's frames are read
 * from ([dev.basedpython.pycharm.run.test.failure.ByReportedFailures]). Each value of the test's is as pytest wrote it.
 *
 * @property outcome how it came out, as its standard messages say it; null for one this plugin does not know
 * @property phase `setup`, `call` or `teardown`: the phase that decided it, null where nothing says
 * @property params the pieces of its node id's bracket, one each time pytest parametrized it, in the
 *   bracket's order; empty for a test that is not parametrized, null where `by` could not tell
 * @property paramReprs each parameter's value, of a test that failed or errored only
 * @property exception what the deciding phase raised, of a test that failed, errored or failed as expected
 * @property causes the exceptions chained to [exception], the innermost first
 * @property frames the frames of [exception] pytest's report shows, the deepest last, of a group too
 * @property teardown of a test whose call or setup failed and whose teardown then failed too: what the
 *   teardown raised, which is not the test's failure, as the earlier phase's is
 * @property log each record pytest's logging captured of the test; a subtest's records are its output only
 * @property warnings each warning the test raised
 * @property reason of a test skipped, failing as expected, or passing where `xfail` expected it to fail: the
 *   reason pytest holds of it, without what pytest writes before what it was given (`Skipped: `, `reason: `,
 *   `[NOTRUN] `), and a plugin's own as it wrote it; null where pytest holds none
 * @property skippedAt of a skipped test: where pytest says the skip came from
 * @property skipRaisedAt of a skipped test: the frame its skip was raised from, as pytest says, without
 *   `args` or `locals`; where [skippedAt] is, but for a skip pytest puts at the test's `def`, as of a
 *   fixture as it is set up or a class's `setup_class`. Null where pytest raised the skip itself, as of a
 *   mark, and where `by` could not tell it
 * @property subtest of a subtest: what it was given, as its heading writes it
 */
internal data class ByTestReport(
    val outcome: Outcome?,
    val phase: String?,
    val durationMs: Long?,
    val params: List<Param>?,
    val paramReprs: Map<String, String>,
    val exception: Raised?,
    val causes: List<Cause>,
    val frames: List<Frame>,
    val log: List<LogRecord>,
    val warnings: List<Warning>,
    val teardown: Teardown? = null,
    val reason: String? = null,
    val skippedAt: Place? = null,
    val subtest: Subtest? = null,
    val skipRaisedAt: Frame? = null,
) {

    enum class Outcome(val wire: String) {
        PASSED("passed"),
        FAILED("failed"),
        ERROR("error"),
        SKIPPED("skipped"),
        XFAILED("xfailed"),
        XPASSED("xpassed"),
        ;

        companion object {
            fun of(wire: String?): Outcome? = entries.firstOrNull { it.wire == wire }
        }
    }

    /** One piece of a parametrized test's id: the [names] it parametrizes the test by, and pytest's [id] of it. */
    data class Param(val names: List<String>, val id: String, val fixture: Boolean)

    /**
     * An exception: its [type] as python names it, pytest's line of it after the type, [message], and the
     * lines pytest wrote under the line that raised it, [explanation], without their `E`.
     *
     * @property group of an exception group, its members as python's text of it writes them, null for
     *   any other exception and for a group `by` could not tell the members of
     * @property truncated whether pytest's own cut cut [explanation], of an assertion that explained one
     *   comparison: `by` then leaves out the two lines pytest adds to say so, and keeps the `...` it ends
     *   the last line it kept with. An explanation a plugin's cut took part in, or of an assertion that
     *   explained more comparisons, as `a == b or c == d`, keeps those lines, and is not
     */
    data class Raised(
        val type: String,
        val message: String?,
        val explanation: List<String>,
        val comparison: Comparison?,
        val group: Members? = null,
        val truncated: Boolean = false,
    )

    /**
     * The members of an exception group python's text of it writes, [members], in its order, and how many
     * it left out after them, [omitted], as it writes `and 2 more exceptions`.
     */
    data class Members(val members: List<Member>, val omitted: Int)

    /**
     * A member of an exception group: its [type], python's line of it after the type, [message], with its
     * notes, the [frames] python's text writes of it, the exceptions chained to it, [causes], the
     * innermost first, and, of a group, its own members, [group].
     */
    data class Member(val type: String, val message: String?, val frames: List<Frame>, val causes: List<Cause>, val group: Members?)

    /**
     * What a test's teardown raised after its call or setup had failed: its exception, [raised], its
     * [frames] and the exceptions chained to it, [causes], each as a test's failure's are.
     */
    data class Teardown(val raised: Raised, val frames: List<Frame>, val causes: List<Cause>)

    /**
     * The two sides of a failed `==`, each one item a line where pytest wrote its full diff: two strings
     * as their text, and anything else as `pprint` writes it, a string beside something else too. Text,
     * not python: `9` is the int and the str alike.
     *
     * @property rightRange where the right side of the `==` is written, where `by` could tell exactly
     * @property actualLiteral the left side, the actual value, as a python literal on one line that reads
     *   back as exactly that value, `repr` of it; where `by` could write one, of a value made of `int`,
     *   `float`, `complex`, `str`, `bytes`, `bool`, `None`, and tuples, lists, dicts and sets of them
     */
    data class Comparison(
        val op: String,
        val left: String,
        val right: String,
        val rightRange: SourceRange? = null,
        val actualLiteral: String? = null,
    )

    /**
     * Where something is written in the project: its [file], named as a frame's is, the `.by` of a `.by`
     * test, its 1-based first and last lines, [line] and [endLine], and the columns it starts at on the
     * first and ends before on the last, [start] and [end], counted from 0 in UTF-16 code units, as a
     * document counts them, in the file as it was when the test ran.
     *
     * @property literal of a right side, whether it is a literal, text holding no name or call that
     *   `ast.literal_eval` reads; null where `by` did not say, as of a pair before a chain's last
     * @property repeated of a right side, whether the assertion is in the body of a `for`, `async for` or
     *   `while` loop, through any function or class between, so that it can have run more than once in
     *   the test, each time with its own actual value; null where `by` could not tell
     * @property inTest of a right side, whether the assertion is written in the test's own function, the
     *   one pytest runs as the test, whose frame is the [Frame.test] one: in its body, or in a function or
     *   class defined in it at any depth, a `.by` trailing lambda's block among them, wherever that is
     *   called from; false for a helper the test calls, as another function of its file; null where `by`
     *   could not tell, where [repeated] is
     */
    data class SourceRange(
        val file: String,
        val line: Int,
        val endLine: Int,
        val start: Int,
        val end: Int,
        val literal: Boolean? = null,
        val repeated: Boolean? = null,
        val inTest: Boolean? = null,
    )

    /** An exception chained to the next one outward, by [relation]; of a group, its members, [group]. */
    data class Cause(val type: String, val message: String?, val relation: Relation?, val frames: List<Frame>, val group: Members? = null)

    enum class Relation {
        /** The next exception's `__cause__`, raised `from` it. */
        CAUSE,

        /** The next exception's `__context__`, raised while it was handled. */
        CONTEXT,
    }

    /**
     * A frame: its [file], relative to the project when it is in it, else absolute, its 1-based [line],
     * python's name of its [function], whether it is a [library]'s and the [test] function's, and the
     * [args] and [locals] pytest wrote of it.
     *
     * Of a function the transpiler wrote or renamed in a `.by` module, what it stands for in the `.by`, each
     * null where `by` could not tell it exactly or the `.by` writes no text of it:
     *
     * @property generated what the transpiler wrote it for
     * @property byBlockOf of a block, the `.by`'s text of the call or construct it belongs to, `run` of `run:`
     * @property byName of a renamed function, the name the `.by` gave it, `init` of `__init__`
     * @property byFunction the nearest function around it whose name the `.by` wrote, as the `.by` spells it
     */
    data class Frame(
        val file: String,
        val line: Int,
        val function: String?,
        val library: Boolean,
        val test: Boolean,
        val args: Map<String, String>,
        val locals: Map<String, String>,
        val generated: Generated? = null,
        val byBlockOf: String? = null,
        val byName: String? = null,
        val byFunction: String? = null,
    )

    /** What the transpiler wrote a function of a `.by` module for, as `by` says (`generated`). */
    enum class Generated(val wire: String) {
        /** A block the `.by` wrote that runs as a function of its own: a trailing lambda's, a property's `get` or `set`. */
        BLOCK("block"),

        /** A function the `.by` wrote that the transpiler writes again: `init`, a `private` method, an extension's member, a `decorator def`. */
        RENAMED("renamed"),

        /** One of the transpiler's own, as the function a `decorator def` hands back. */
        HELPER("helper"),
        ;

        companion object {
            fun of(wire: String?): Generated? = entries.firstOrNull { it.wire == wire }
        }
    }

    /**
     * A line of a file: [file], named as a frame's is, the `.by` of a `.by` test, its 1-based [line], and the
     * [function] it is of, named as a frame's is, where `by` could tell it exactly.
     */
    data class Place(val file: String, val line: Int, val function: String? = null)

    /**
     * What a subtest was given, as its heading writes it: [msg], its message, null where it was given
     * none, and [params], the text the heading writes of each keyword it was given, by name, in the
     * heading's order; null where the heading writes them so that they read more than one way, which
     * `by` leaves out rather than guess.
     */
    data class Subtest(val msg: String?, val params: Map<String, String>?)

    data class LogRecord(val level: String, val logger: String?, val message: String, val file: String?, val line: Int?)

    data class Warning(val category: String, val message: String, val file: String?, val line: Int?)

    companion object {
        private val LOG = logger<ByTestReport>()

        /** The service message `by` sends a test's report in, as its `data`. */
        const val MESSAGE = "byTestReport"

        /** [data], a `byTestReport`'s json, or null when it is none: logged, as it is a `by` this plugin cannot read. */
        fun parse(data: String): ByTestReport? = try {
            read(JsonParser.parseString(data).asJsonObject)
        } catch (e: JsonParseException) {
            LOG.warn("a byTestReport that is not json: $data", e)
            null
        } catch (e: IllegalStateException) {
            LOG.warn("a byTestReport not as by documents it: $data", e)
            null
        } catch (e: UnsupportedOperationException) {
            LOG.warn("a byTestReport not as by documents it: $data", e)
            null
        }

        private fun read(json: JsonObject): ByTestReport {
            val sections = json.objectOrNull("sections")
            return ByTestReport(
                outcome = Outcome.of(json.stringOrNull("outcome")),
                phase = json.stringOrNull("phase"),
                durationMs = json.get("durationMs")?.takeUnless { it.isJsonNull }?.asLong,
                params = json.arrayOrNull("params")?.map { it.asJsonObject.param() },
                paramReprs = json.objectOrNull("paramReprs").strings(),
                exception = json.objectOrNull("exception")?.raised(),
                causes = json.causes(),
                frames = json.frames(),
                log = sections?.arrayOrNull("log")?.map { element ->
                    val record = element.asJsonObject
                    LogRecord(
                        record.string("level"),
                        record.stringOrNull("logger"),
                        record.string("message"),
                        record.stringOrNull("file"),
                        record.intOrNull("line"),
                    )
                }.orEmpty(),
                warnings = sections?.arrayOrNull("warnings")?.map { element ->
                    val warning = element.asJsonObject
                    Warning(warning.string("category"), warning.string("message"), warning.stringOrNull("file"), warning.intOrNull("line"))
                }.orEmpty(),
                teardown = json.objectOrNull("teardown")?.let { Teardown(it.raised(), it.frames(), it.causes()) },
                reason = json.stringOrNull("reason"),
                skippedAt = json.objectOrNull("skippedAt")?.let { Place(it.string("file"), it.get("line").asInt, it.stringOrNull("function")) },
                subtest = json.objectOrNull("subtest")?.let { Subtest(it.stringOrNull("msg"), it.objectOrNull("params")?.strings()) },
                skipRaisedAt = json.objectOrNull("skipRaisedAt")?.frame(),
            )
        }

        private fun JsonObject.raised() = Raised(
            type = string("type"),
            message = stringOrNull("message"),
            explanation = arrayOrNull("explanation")?.map { it.asString }.orEmpty(),
            comparison = objectOrNull("comparison")?.let {
                Comparison(
                    op = it.string("op"),
                    left = it.string("left"),
                    right = it.string("right"),
                    rightRange = it.objectOrNull("rightRange")?.sourceRange(),
                    actualLiteral = it.stringOrNull("actualLiteral"),
                )
            },
            group = members(),
            truncated = present("truncated")?.asBoolean == true,
        )

        private fun JsonObject.causes(): List<Cause> = arrayOrNull("causes")?.map { element ->
            val cause = element.asJsonObject
            Cause(
                type = cause.string("type"),
                message = cause.stringOrNull("message"),
                relation = when (cause.stringOrNull("relation")) {
                    "cause" -> Relation.CAUSE
                    "context" -> Relation.CONTEXT
                    else -> null
                },
                frames = cause.frames(),
                group = cause.members(),
            )
        }.orEmpty()

        /** The members of the group this is, where `by` sent them. */
        private fun JsonObject.members(): Members? = arrayOrNull("members")?.let { members ->
            Members(
                members = members.map { element ->
                    val member = element.asJsonObject
                    Member(member.string("type"), member.stringOrNull("message"), member.frames(), member.causes(), member.members())
                },
                omitted = intOrNull("omittedMembers") ?: 0,
            )
        }

        private fun JsonObject.sourceRange() = SourceRange(
            file = string("file"),
            line = get("line").asInt,
            endLine = get("endLine").asInt,
            start = get("start").asInt,
            end = get("end").asInt,
            literal = get("literal")?.takeUnless { it.isJsonNull }?.asBoolean,
            repeated = get("repeated")?.takeUnless { it.isJsonNull }?.asBoolean,
            inTest = get("inTest")?.takeUnless { it.isJsonNull }?.asBoolean,
        )

        private fun JsonObject.param() = Param(
            names = arrayOrNull("names")?.map { it.asString }.orEmpty(),
            id = string("id"),
            fixture = get("fixture")?.takeUnless { it.isJsonNull }?.asBoolean == true,
        )

        private fun JsonObject.frames(): List<Frame> = arrayOrNull("frames")?.map { it.asJsonObject.frame() }.orEmpty()

        private fun JsonObject.frame() = Frame(
            file = string("file"),
            line = get("line").asInt,
            function = stringOrNull("function"),
            library = get("library")?.takeUnless { it.isJsonNull }?.asBoolean == true,
            test = get("test")?.takeUnless { it.isJsonNull }?.asBoolean == true,
            args = objectOrNull("args").strings(),
            locals = objectOrNull("locals").strings(),
            generated = Generated.of(stringOrNull("generated")),
            byBlockOf = stringOrNull("byBlockOf"),
            byName = stringOrNull("byName"),
            byFunction = stringOrNull("byFunction"),
        )

        private fun JsonObject?.strings(): Map<String, String> =
            this?.entrySet()?.associate { (name, value) -> name to value.asString }.orEmpty()

        private fun JsonObject.present(name: String): JsonElement? = get(name)?.takeUnless { it.isJsonNull }

        private fun JsonObject.string(name: String): String = checkNotNull(present(name)) { "no $name" }.asString

        private fun JsonObject.stringOrNull(name: String): String? = present(name)?.asString

        private fun JsonObject.intOrNull(name: String): Int? = present(name)?.asInt

        private fun JsonObject.objectOrNull(name: String): JsonObject? = present(name)?.asJsonObject

        private fun JsonObject.arrayOrNull(name: String): JsonArray? = present(name)?.asJsonArray
    }
}
