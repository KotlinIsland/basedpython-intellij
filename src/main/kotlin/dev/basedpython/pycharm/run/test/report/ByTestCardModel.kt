package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.stacktrace.DiffHyperlink
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresReadLock
import dev.basedpython.pycharm.run.test.report.ByTestCapture.Section
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.util.BasedPythonBundle

/**
 * What the failure card of one test shows, read from what `by`'s reporter said of it ([ByTestCapture])
 * and the files of the project its frames are in: everything the card draws, and [text], what Copy as
 * Text copies, so the card's view holds no reading of its own.
 */
internal class ByTestCardModel(
    val name: String,
    val kind: Kind,
    /**
     * The test's parameters, one chip each: `n=3`, or the piece's id where `by` sent no value; of a subtest,
     * its message and each keyword it was given, `item`, `i=1`.
     */
    val chips: List<String>,
    val durationMs: Long?,
    /** Why it was skipped, failed as expected, or passed where `xfail` expected it to fail: the reason `by` sent. */
    val said: String?,
    val raised: ByTestReport.Raised?,
    /** The line the code frame shows: the deepest frame in the project's own code. */
    val failing: Frame?,
    val frames: List<Frame>,
    val causes: List<Cause>,
    val captured: List<Captured>,
    /** Of a test that failed for its subtests, those that failed. */
    val failedSubtests: List<SMTestProxy>,
    /** The lines the code frame shows, around [failing]'s. */
    val snippet: Snippet?,
    /** The file of the project each path the card names is, where it holds one: found as the card is read, not as it is drawn. */
    val files: Map<String, VirtualFile>,
    /** Whether the actual value of its failed `==` can be written over the expected one ([ByAcceptActual]). */
    val acceptable: Boolean = false,
    /** Whether it has been. */
    val accepted: Boolean = false,
    /**
     * Where it can be, the function the assertion is in where it is a helper of the test's, which other tests
     * may call, as a sentence names it ([called]): `check()`.
     */
    val acceptHelper: String? = null,
    /** Why it is not offered, where it would be but for the other values that reach its `==`. */
    val acceptRefusal: ByAcceptActual.Refusal? = null,
    /** The platform's diff of its failed `==`, as the results' own Show Difference opens it. */
    val diff: DiffHyperlink? = null,
    /** Of an exception group, its members. */
    val group: Members? = null,
    /** What its teardown raised after its call or setup had failed. */
    val teardown: Teardown? = null,
    /**
     * Of a skipped test, where pytest says the skip came from, as a frame: the frame the skip was raised
     * from, where that is the same place.
     */
    val skippedAt: Frame? = null,
    /** Of a skipped test, the frame its skip was raised from, where pytest says it came from another place, its `def`. */
    val skipRaisedAt: Frame? = null,
    /**
     * Of a helper's assertion ([acceptHelper]), the function pytest runs as the test, the frame `frames`
     * marks `test`, where the assertion is in the `def` the test is named by and that function is not it,
     * as of a decorator that sets no `__wrapped__`, as a sentence names it ([called]): `run()`; see [wrapper].
     */
    val acceptWrapper: String? = null,
) {

    /** The lines of a file from its 0-based line [first], as its text was when the card was read. */
    data class Snippet(val file: VirtualFile, val first: Int, val text: String)


    enum class Kind(private val key: String) {
        PASSED("card.outcome.passed"),
        FAILED("card.outcome.failed"),
        ERROR_SETUP("card.outcome.errorSetup"),
        ERROR_TEARDOWN("card.outcome.errorTeardown"),
        ERROR("card.outcome.error"),
        SKIPPED("card.outcome.skipped"),
        XFAILED("card.outcome.xfailed"),
        XPASSED("card.outcome.xpassed"),
        XPASSED_STRICT("card.outcome.xpassedStrict"),
        ;

        val text: String get() = BasedPythonBundle.message(key)

        /** Whether the test's row is a failure's: it failed, errored, or passed where it had to fail. */
        val failed: Boolean get() = this == FAILED || this == ERROR_SETUP || this == ERROR_TEARDOWN || this == ERROR || this == XPASSED_STRICT
    }

    /**
     * A frame as the card draws it: its [function] as the `.by` names it ([named]), [file] where the project
     * holds it, its [source] line, whether it is a [library]'s, the [test]'s, or the deepest of the project's
     * own, [deepest], whether it is where the exception was [raised], the last of its frames, and whether it is
     * a [helper] of the transpiler's own, which the `.by` writes no text of.
     */
    data class Frame(
        val function: String?,
        val path: String,
        val line: Int,
        val file: VirtualFile?,
        val source: String?,
        val library: Boolean,
        val test: Boolean,
        val deepest: Boolean,
        val raised: Boolean,
        val args: Map<String, String>,
        val locals: Map<String, String>,
        val helper: Boolean = false,
    )

    /** An exception chained to the one before it on the card: its [relation] to it, its frames, and of a group its members. */
    data class Cause(
        val relation: ByTestReport.Relation?,
        val type: String,
        val message: String?,
        val frames: List<Frame>,
        val group: Members? = null,
    )

    /**
     * The members of an exception group as the card draws them, in python's order, and how many python
     * left out after them, [omitted].
     */
    data class Members(val members: List<Member>, val omitted: Int) {
        /** How many members the group has. */
        val count: Int get() = members.size + omitted
    }

    /** A member of an exception group: its frames, the exceptions chained to it, and of a group its own members. */
    data class Member(val type: String, val message: String?, val frames: List<Frame>, val causes: List<Cause>, val group: Members?) {
        /** The lines of its message after its first, its notes among them. */
        val more: List<String> get() = message?.lines()?.drop(1)?.dropWhile { it.isBlank() }.orEmpty()

        /** Whether it holds anything beyond its line. */
        val expandable: Boolean get() = frames.isNotEmpty() || causes.isNotEmpty() || group != null || more.isNotEmpty()
    }

    /**
     * What the test's teardown raised after its call or setup had failed: its exception, pytest's lines of
     * it, [explanation], as [ByTestCardModel.explanation] has a failure's, its frames and chained
     * exceptions, and of a group its members.
     */
    data class Teardown(val raised: ByTestReport.Raised, val explanation: List<String>, val frames: List<Frame>, val causes: List<Cause>, val group: Members?) {
        /** The line under [explanation] saying pytest cut it, as [ByTestCardModel.truncation] has a failure's. */
        val truncation: String? get() = ByTestCardModel.truncation(raised)
    }

    /** One section of what was captured of the test, shown when it is not empty. */
    sealed interface Captured {
        val title: String

        data class Text(override val title: String, val text: String) : Captured

        data class Log(val records: List<ByTestReport.LogRecord>) : Captured {
            override val title: String get() = BasedPythonBundle.message("card.captured.log", records.size)
        }

        data class Warnings(val warnings: List<ByTestReport.Warning>) : Captured {
            override val title: String get() = BasedPythonBundle.message("card.captured.warnings", warnings.size)
        }
    }

    /**
     * pytest's lines of the exception under the line that raised it, but the first where it says no more
     * than the exception's line the card shows above them.
     */
    val explanation: List<String> get() = raised?.let(::explanation).orEmpty()

    /** The line under [explanation] saying pytest cut it, where it did. */
    val truncation: String? get() = raised?.let(::truncation)

    /** The card as text: what Copy as Text copies. */
    fun text(): String = buildString {
        append(kind.text).append(": ").append(name)
        if (chips.isNotEmpty()) append(" (").append(chips.joinToString(", ")).append(')')
        durationMs?.let { append(" · ").append(BasedPythonBundle.message("card.duration", it)) }
        append('\n')
        said?.let { append(it).append('\n') }
        skippedAt?.let { at ->
            append('\n').append(BasedPythonBundle.message("card.skippedAt")).append('\n')
            frames(listOf(at), "")
        }
        skipRaisedAt?.let { at ->
            append('\n').append(BasedPythonBundle.message("card.raisedAt")).append('\n')
            frames(listOf(at), "")
        }
        raised?.let { raised ->
            append('\n').append(title(raised.type, raised.message)).append('\n')
            explanation.forEach { append("    ").append(it).append('\n') }
            truncation?.let { truncation ->
                append("    ").append(truncation).append('\n')
                // the full diff the note points to, which text has no diff to show it in: both sides, whole
                raised.comparison?.let { sides(it) }
            }
        }
        if (frames.isNotEmpty()) {
            append('\n')
            frames(frames, "")
        }
        group?.let { members(it, "") }
        causes(causes, "")
        teardown?.let { teardown ->
            append('\n').append(BasedPythonBundle.message("card.teardown")).append('\n')
            append(title(teardown.raised.type, teardown.raised.message)).append('\n')
            teardown.explanation.forEach { append("    ").append(it).append('\n') }
            teardown.truncation?.let { append("    ").append(it).append('\n') }
            frames(teardown.frames, "")
            teardown.group?.let { members(it, "") }
            causes(teardown.causes, "")
        }
        for (section in captured) {
            append('\n').append(section.title).append('\n')
            when (section) {
                is Captured.Text -> append(section.text.trimEnd()).append('\n')
                is Captured.Log -> section.records.forEach { append(record(it)).append('\n') }
                is Captured.Warnings -> section.warnings.forEach { append(warning(it)).append('\n') }
            }
        }
    }

    /** Both sides of [comparison], whole, each under the title the diff gives it, the expected first as there. */
    private fun StringBuilder.sides(comparison: ByTestReport.Comparison) {
        for ((title, side) in listOf(BasedPythonBundle.message("card.diff.expected") to comparison.right, BasedPythonBundle.message("card.diff.actual") to comparison.left)) {
            append("    ").append(title).append('\n')
            side.lines().forEach { append("        ").append(it).append('\n') }
        }
    }

    private fun StringBuilder.frames(frames: List<Frame>, indent: String) = frames.forEach { frame ->
        append(indent).append("  ").append(frame.path).append(':').append(frame.line)
        frame.function?.let { append(" in ").append(it) }
        if (frame.helper) append(" (").append(BasedPythonBundle.message("card.frame.helper")).append(')')
        append('\n')
        frame.source?.let { append(indent).append("    ").append(it.trim()).append('\n') }
        frame.args.forEach { (name, value) -> append(indent).append("      ").append(name).append(" = ").append(value).append('\n') }
        frame.locals.forEach { (name, value) -> append(indent).append("      ").append(name).append(" = ").append(value).append('\n') }
    }

    /** [causes], each after a blank line where it is the card's own, [indent] empty, and on the next line inside a member. */
    private fun StringBuilder.causes(causes: List<Cause>, indent: String) {
        for (cause in causes) {
            if (indent.isEmpty()) append('\n')
            append(indent).append(relation(cause.relation, title(cause.type, cause.message))).append('\n')
            frames(cause.frames, indent)
            cause.group?.let { members(it, indent) }
        }
    }

    /**
     * [group]'s members, each numbered, indented under the exception they are the members of, and what
     * each holds indented under it.
     */
    private fun StringBuilder.members(group: Members, indent: String) {
        val inner = "$indent    "
        if (indent.isEmpty()) append('\n')
        append(indent).append(BasedPythonBundle.message("card.group", group.count)).append('\n')
        group.members.forEachIndexed { index, member ->
            append(inner).append(BasedPythonBundle.message("card.member", index + 1, title(member.type, member.message))).append('\n')
            member.more.forEach { append(inner).append("    ").append(it).append('\n') }
            frames(member.frames, inner)
            member.group?.let { members(it, "$inner  ") }
            causes(member.causes, "$inner  ")
        }
        if (group.omitted > 0) append(inner).append(BasedPythonBundle.message("card.group.more", group.omitted)).append('\n')
    }

    companion object {

        /** The lines of the code frame on each side of the failing one. */
        const val CONTEXT_LINES = 2

        /** What pytest's heading of a section starts with, `----- Captured log call -----`. */
        private const val HEADING = "-----"

        /**
         * pytest's lines of [raised] under the line that raised it, but the first where it says no more
         * than the exception's line the card shows above them.
         */
        fun explanation(raised: ByTestReport.Raised): List<String> {
            val lines = raised.explanation
            val title = title(raised.type, raised.message)
            val said = lines.firstOrNull()?.trim().let { it == title || it == raised.message?.lineSequence()?.firstOrNull() }
            return (if (said) lines.drop(1) else lines).dropWhile { it.isBlank() }
        }

        /**
         * The line the card shows under [raised]'s explanation where pytest's own cut cut it, as `by` says:
         * of a failed `==`, that the full diff is below it and in Open Diff; of any other comparison, only
         * that pytest cut it, as nothing else holds more of it, pytest's own output no more than the card.
         * Null where it was not cut, and where `by` could not tell, as of an assertion that explained more
         * than one comparison, whose explanation keeps pytest's own line saying so.
         */
        fun truncation(raised: ByTestReport.Raised): String? = when {
            !raised.truncated -> null
            raised.comparison != null -> BasedPythonBundle.message("card.truncated.diff")
            else -> BasedPythonBundle.message("card.truncated")
        }

        /** An exception's line: its type, and pytest's first line of its message. */
        fun title(type: String, message: String?): String = message?.lineSequence()?.firstOrNull()?.let { "$type: $it" } ?: type

        /** What links [title], a chained exception's line, to the exception after it on the card. */
        fun relation(relation: ByTestReport.Relation?, title: String): String = when (relation) {
            ByTestReport.Relation.CAUSE -> BasedPythonBundle.message("card.cause", title)
            ByTestReport.Relation.CONTEXT -> BasedPythonBundle.message("card.context", title)
            null -> BasedPythonBundle.message("card.chained", title)
        }

        fun record(record: ByTestReport.LogRecord): String = buildString {
            append(record.level.padEnd(8)).append(' ')
            record.logger?.let { append(it).append(' ') }
            append(record.message)
            where(record.file, record.line)?.let { append("  (").append(it).append(')') }
        }

        fun warning(warning: ByTestReport.Warning): String = buildString {
            append(warning.category).append(": ").append(warning.message)
            where(warning.file, warning.line)?.let { append("  (").append(it).append(')') }
        }

        fun where(file: String?, line: Int?): String? = file?.let { if (line != null) "$it:$line" else it }

        /**
         * The card of [proxy], from what `by` said of it, [capture], with the paths it names found in the
         * project by [place]; null for one `by` sent no report of, whose console is all there is of it.
         *
         * Reads the project's files, so it is read off the EDT, and drawn on it. Each line is the file's as
         * it is now that Accept Actual may have moved it, and whether that is offered is [accept]'s.
         */
        @RequiresReadLock
        fun of(proxy: SMTestProxy, capture: ByTestCapture, accept: ByAcceptActual? = null, place: (String) -> VirtualFile?): ByTestCardModel? {
            val report = capture.report ?: return null
            val kind = kindOf(report, proxy)
            val line = { path: String, line: Int -> capture.runs?.line(path, line) ?: line }
            val frames = frames(report.frames, place, line)
            val causes = causes(report.causes, place, line)
            val group = report.exception?.group?.let { members(it, place, line) }
            val failing = frames.lastOrNull { it.deepest }
                ?: causes.firstOrNull()?.frames?.lastOrNull { it.deepest }
                ?: group?.members?.firstNotNullOfOrNull { member -> member.frames.lastOrNull { it.deepest } }
            val named = report.log.mapNotNull { it.file } + report.warnings.mapNotNull { it.file }
            val target = accept?.target(capture)
            val failedSubtests = if (kind.failed && report.frames.isEmpty() && report.exception == null) {
                proxy.children.filter { it.isDefect && !it.isIgnored && ByTestKeys.isSubtest(it.locationUrl) }
            } else {
                emptyList()
            }
            return ByTestCardModel(
                name = proxy.name,
                kind = kind,
                chips = chips(report),
                durationMs = report.durationMs ?: proxy.duration,
                said = said(kind, report),
                raised = report.exception,
                failing = failing,
                frames = frames,
                causes = causes,
                captured = captured(report, capture),
                failedSubtests = failedSubtests,
                snippet = failing?.let(::snippet),
                files = named.distinct().mapNotNull { path -> place(path)?.let { path to it } }.toMap(),
                acceptable = target != null,
                accepted = capture.accepted,
                // named as the .by names them, where by told what the transpiler wrote them for
                acceptHelper = target?.helper?.let { report.frames.lastOrNull()?.let(::called) },
                acceptWrapper = target?.helper?.let { helper -> wrapper(report, proxy.name, helper)?.let(::called) },
                acceptRefusal = if (target == null) accept?.refusal(capture) else null,
                diff = proxy.diffViewerProviders.firstOrNull(),
                group = group,
                teardown = report.teardown?.let { teardown ->
                    Teardown(
                        raised = teardown.raised,
                        explanation = explanation(teardown.raised),
                        frames = frames(teardown.frames, place, line),
                        causes = causes(teardown.causes, place, line),
                        group = teardown.raised.group?.let { members(it, place, line) },
                    )
                },
                skippedAt = report.skippedAt?.let { at ->
                    // where the skip was raised from is where pytest says it came from: one frame, as by told of it
                    val frame = report.skipRaisedAt?.takeIf { it.file == at.file && it.line == at.line }
                        ?: ByTestReport.Frame(at.file, at.line, at.function, library = false, test = false, args = emptyMap(), locals = emptyMap())
                    single(frame, place, line)
                },
                skipRaisedAt = report.skipRaisedAt
                    ?.takeIf { raised -> report.skippedAt.let { at -> at == null || at.file != raised.file || at.line != raised.line } }
                    ?.let { single(it, place, line) },
            )
        }

        /** [frame] alone, as the card draws a place of a skip: neither the deepest of a failure nor where it raised. */
        @RequiresReadLock
        private fun single(frame: ByTestReport.Frame, place: (String) -> VirtualFile?, line: (String, Int) -> Int): Frame =
            frames(listOf(frame), place, line).single().copy(deepest = false, raised = false)

        /**
         * Of an assertion `by` says is in [helper], not in the test's own function (`rightRange.inTest`), the
         * function pytest runs as the test, where [helper] is the `def` the test is named by, [name] (`test_x`
         * of `test_x[1]`), and the function pytest runs is another, the frame `frames` marks `test`: as of a
         * decorator that sets no `__wrapped__`, whose `run` pytest runs in place of the decorated `def`. Null
         * where pytest runs the `def` the test is named by, which called [helper] as a helper of its file, and
         * where the assertion is in another function than that `def`. Names alone, of this test, as `by` and
         * pytest gave them: python's names of the frames' functions and the one pytest collected the test by.
         */
        fun wrapper(report: ByTestReport, name: String, helper: String): ByTestReport.Frame? {
            val test = report.frames.firstOrNull { it.test } ?: return null
            val collected = name.substringBefore('[')
            return test.takeIf { helper == collected && test.function != null && test.function != collected }
        }

        /** [causes], the innermost first as `by` sends them, the nearest to the exception first, as the card shows them. */
        @RequiresReadLock
        private fun causes(causes: List<ByTestReport.Cause>, place: (String) -> VirtualFile?, line: (String, Int) -> Int): List<Cause> =
            causes.asReversed().map { Cause(it.relation, it.type, it.message, frames(it.frames, place, line), it.group?.let { group -> members(group, place, line) }) }

        @RequiresReadLock
        private fun members(group: ByTestReport.Members, place: (String) -> VirtualFile?, line: (String, Int) -> Int): Members =
            Members(
                members = group.members.map { member ->
                    Member(
                        type = member.type,
                        message = member.message,
                        frames = frames(member.frames, place, line),
                        causes = causes(member.causes, place, line),
                        group = member.group?.let { members(it, place, line) },
                    )
                },
                omitted = group.omitted,
            )

        /** The lines around [frame]'s, [CONTEXT_LINES] on each side, as its file's text is now. */
        @RequiresReadLock
        private fun snippet(frame: Frame): Snippet? {
            val file = frame.file ?: return null
            val document = FileDocumentManager.getInstance().getDocument(file) ?: return null
            if (frame.line < 1 || frame.line > document.lineCount) return null
            val first = (frame.line - 1 - CONTEXT_LINES).coerceAtLeast(0)
            val last = (frame.line - 1 + CONTEXT_LINES).coerceAtMost(document.lineCount - 1)
            return Snippet(file, first, document.charsSequence.subSequence(document.getLineStartOffset(first), document.getLineEndOffset(last)).toString())
        }

        /** How [proxy], whose report is [report], came out. */
        fun kindOf(report: ByTestReport, proxy: SMTestProxy): Kind = when (report.outcome) {
            ByTestReport.Outcome.PASSED -> Kind.PASSED
            ByTestReport.Outcome.FAILED -> Kind.FAILED
            ByTestReport.Outcome.ERROR -> when (report.phase) {
                "setup" -> Kind.ERROR_SETUP
                "teardown" -> Kind.ERROR_TEARDOWN
                else -> Kind.ERROR
            }
            ByTestReport.Outcome.SKIPPED -> Kind.SKIPPED
            ByTestReport.Outcome.XFAILED -> Kind.XFAILED
            // a strict xpass is a failure, and the only xpass the tree shows as one
            ByTestReport.Outcome.XPASSED -> if (proxy.isDefect) Kind.XPASSED_STRICT else Kind.XPASSED
            // an outcome of a later `by`: what the tree shows
            null -> when {
                proxy.isIgnored -> Kind.SKIPPED
                proxy.isDefect -> Kind.FAILED
                else -> Kind.PASSED
            }
        }

        /**
         * A chip for each parameter of [report]'s test; of a subtest, first its message and each keyword it
         * was given as its heading writes it, as `by` read them off it, then its test's: its message alone
         * where `by` could not read the keywords one way, which is not guessed at here.
         */
        private fun chips(report: ByTestReport): List<String> {
            val given = report.subtest?.let { subtest -> listOfNotNull(subtest.msg) + subtest.params.orEmpty().map { (name, text) -> "$name=$text" } }
            return given.orEmpty() + report.params.orEmpty().flatMap { param ->
                val values = param.names.map { name -> report.paramReprs[name]?.let { "$name=$it" } }
                if (values.all { it != null }) values.filterNotNull() else listOf(param.id)
            }
        }

        /** What the card says of a skip, an xfail or an xpass: the reason `by` sent, which pytest holds of it. */
        private fun said(kind: Kind, report: ByTestReport): String? = when (kind) {
            Kind.XPASSED, Kind.XPASSED_STRICT ->
                report.reason?.let { BasedPythonBundle.message("card.xpassed.reason", it) } ?: BasedPythonBundle.message("card.xpassed")
            Kind.XFAILED, Kind.SKIPPED -> report.reason
            else -> null
        }

        @RequiresReadLock
        private fun frames(frames: List<ByTestReport.Frame>, place: (String) -> VirtualFile?, lineNow: (String, Int) -> Int): List<Frame> {
            val deepest = frames.indexOfLast { !it.library }
            return frames.mapIndexed { index, frame ->
                val file = place(frame.file)
                val at = lineNow(frame.file, frame.line)
                Frame(
                    function = named(frame),
                    path = frame.file,
                    line = at,
                    file = file,
                    source = file?.let { line(it, at) },
                    library = frame.library,
                    test = frame.test,
                    deepest = index == deepest,
                    raised = index == frames.lastIndex,
                    args = frame.args,
                    locals = frame.locals,
                    helper = frame.generated == ByTestReport.Generated.HELPER,
                )
            }
        }

        /**
         * What the card calls [frame]'s function: as the `.by` names it where the transpiler wrote or renamed
         * it and `by` told what it stands for, a renamed function by its `.by` name, `init` of `__init__`, and a
         * block as the block of the call or construct it belongs to in the function around it, `run block in
         * test_x()`; python's name where `by` told none, as of a transpiler's helper, which the card marks.
         */
        fun named(frame: ByTestReport.Frame): String? = when (frame.generated) {
            ByTestReport.Generated.RENAMED -> frame.byName ?: frame.function
            ByTestReport.Generated.BLOCK -> block(frame) ?: frame.function
            ByTestReport.Generated.HELPER, null -> frame.function
        }

        /** [frame]'s function as a sentence of the card names it: `check()`, or a block as [named] says it. */
        fun called(frame: ByTestReport.Frame): String? {
            if (frame.generated == ByTestReport.Generated.BLOCK) block(frame)?.let { return it }
            return named(frame)?.let { "$it()" }
        }

        /** A block, as of the call or construct it belongs to and the function around it, where `by` told either. */
        private fun block(frame: ByTestReport.Frame): String? {
            val of = frame.byBlockOf
            val around = frame.byFunction
            return when {
                of != null && around != null -> BasedPythonBundle.message("card.frame.block", of, around)
                of != null -> BasedPythonBundle.message("card.frame.blockOf", of)
                around != null -> BasedPythonBundle.message("card.frame.blockIn", around)
                else -> null
            }
        }

        /** The 1-based [line] of [file]'s text, or null where it has none. */
        @RequiresReadLock
        private fun line(file: VirtualFile, line: Int): String? {
            val document = FileDocumentManager.getInstance().getDocument(file) ?: return null
            if (line < 1 || line > document.lineCount) return null
            return document.charsSequence.subSequence(document.getLineStartOffset(line - 1), document.getLineEndOffset(line - 1)).toString()
        }

        /**
         * What was captured of the test: its output, its standard error without `by`'s sections, its log
         * and its warnings, as the report has them, and each other section `by` sent. A subtest's log is its
         * section's text, as its report holds no record of it.
         */
        private fun captured(report: ByTestReport, capture: ByTestCapture): List<Captured> = buildList {
            fun text(key: String, text: String) {
                if (text.isNotBlank()) add(Captured.Text(BasedPythonBundle.message(key, text.trimEnd().lines().size), text))
            }

            // each section `by` sends starts with pytest's heading of it, but a live log record after the first of its phase
            fun body(section: Section): String = section.text.takeIf { it.startsWith(HEADING) }?.substringAfter('\n', "") ?: section.text
            text("card.captured.stdout", capture.stdout)
            text("card.captured.stderr", capture.stderr)
            val sections = capture.sections
            if (report.log.isNotEmpty()) {
                add(Captured.Log(report.log))
            } else {
                text("card.captured.logText", sections.filter { it.key == Section.LOG || it.key == Section.LIVE_LOG }.joinToString("") { body(it) })
            }
            if (report.warnings.isNotEmpty()) add(Captured.Warnings(report.warnings))
            for ((key, of) in sections.filter { it.key != Section.LOG && it.key != Section.LIVE_LOG && it.key != Section.WARNINGS }.groupBy { it.key }) {
                val text = of.joinToString("") { body(it) }
                if (text.isNotBlank()) add(Captured.Text(BasedPythonBundle.message("card.captured.section", key, text.trimEnd().lines().size), text))
            }
        }
    }
}
