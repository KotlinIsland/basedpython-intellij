package dev.basedpython.pycharm.run.test.report

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import com.intellij.util.messages.Topic
import dev.basedpython.pycharm.lang.StringLiteralShape
import dev.basedpython.pycharm.run.test.failure.ByTestFailedLines
import dev.basedpython.pycharm.util.BasedPythonBundle
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Accept Actual: writes the actual value of a failed `==` into the test, over its expected value, the
 * right side of the `==`, where `by`'s report says that is written (`rightRange`), as the failure
 * card's Accept Actual does, and, of a string, as the platform's own test diff does through a
 * language's `TestDiffProvider` ([ByTestDiffProvider]).
 *
 * From what `by` sends alone: offered where it says where the right side is written, that it is a
 * literal (`rightRange.literal`), whose text writing over changes nothing but the value it is, and
 * what the actual value is as a literal that reads back as exactly it (`actualLiteral`). Where it said
 * any of them not, nothing is offered: `left` and `right` are text, not python.
 *
 * Where: only where `by` said, anchored as the report arrived ([ByExpectedAnchor]), and only while it
 * holds what the run left there.
 *
 * What: a string written over a right side that is one plain string literal is written into the
 * literal, through its own escaping (its `ElementManipulator`), so it keeps its quotes, its `r` and
 * its triple quotes, and a character no file holds as itself, a `\r`, a nul, half of a surrogate pair,
 * is an escape there; anything else, and a string no string here is of ([ByActualLiteral.Str.exact]),
 * is `actualLiteral` written over the right side as it is. On one line, as `by` sends it. Nothing is
 * written that the file's charset, as a coding cookie says it, cannot hold.
 *
 * Not for a right side other values reach the same `==` with, which the one value accepted would then
 * fail: a parametrized test's, every case of which runs it, a subtest's, one in a loop's body, each
 * pass of which runs it, and one two tests of the run failed ([Refusal]). Where the assertion is in a
 * helper of the test's, as `by` says (`rightRange.inTest`, [Target.helper]), other tests may run it too,
 * which the card says.
 *
 * The runs whose reports can be accepted from are registered here ([watch]) for as long as their
 * console keeps them: the platform's diff asks by a failure's text alone.
 */
@Service(Service.Level.PROJECT)
internal class ByAcceptActual(private val project: Project, val scope: CoroutineScope) {

    private val runs = CopyOnWriteArrayList<ByTestRunReports>()

    /** Lets the platform's diff accept from what [reports] holds, until [forget]. */
    fun watch(reports: ByTestRunReports) {
        runs += reports
    }

    fun forget(reports: ByTestRunReports) {
        runs -= reports
    }

    /**
     * Why Accept Actual is not offered for a failed `==` whose actual value `by` said all it takes to
     * write: other values reach the same `==`, which the one accepted would then fail.
     */
    enum class Refusal(private val key: String) {
        /** A parametrized test's: each of its cases runs it. */
        PARAMETRIZED("card.acceptActual.parametrized"),

        /** A subtest's: it runs in its test, as each of its test's subtests may. */
        SUBTEST("card.acceptActual.subtest"),

        /**
         * In the body of a loop, as `by` says (`rightRange.repeated`), through any function or class
         * between: each pass of it runs it, with its own value.
         */
        REPEATED("card.acceptActual.repeated"),

        /** Another test of the run failed it too, with its own value. */
        SHARED("card.acceptActual.shared"),
        ;

        val text: String get() = BasedPythonBundle.message(key)
    }

    /** What accepting the actual value of [capture]'s failed `==` writes, and where. */
    class Target internal constructor(
        val capture: ByTestCapture,
        val anchor: ByExpectedAnchor,
        /** The actual value as `by` sent it, a literal that reads back as exactly it. */
        val actualLiteral: String,
        /**
         * The string literal the right side is, which the actual string is written into through its own
         * escaping; null where [actualLiteral] is written over the right side as it is.
         */
        val literal: PsiLanguageInjectionHost?,
        /** Of [literal], the actual string, as [actualLiteral] reads back. */
        val string: String?,
        /** What accepting writes over the right side: [literal] holding [string], or [actualLiteral]. */
        val text: String,
        /**
         * The function the assertion is in where `by` says it is not written in the test's own function
         * (`rightRange.inTest`), a helper of it, which other tests may call: the deepest frame's. Null for
         * one in the test, a function or class defined in it and a `.by` trailing lambda's block among it.
         */
        val helper: String?,
    )

    /** What [examine] found: a [Target], or a [Refusal]. */
    private class Examined(val target: Target?, val refusal: Refusal?)

    /**
     * What accepting the actual value of the test [capture] is of writes, or null where it is not
     * offered: `by` did not send its `rightRange`, the range's `literal`, `repeated` and `inTest`, the
     * test's `params` or `actualLiteral`; the file
     * had unsaved changes as the report arrived; the range holds anything but what the run left there,
     * an accept's value or an edit; other values reach it ([refusal]); or the file's charset cannot hold
     * what would be written.
     */
    @RequiresReadLock
    fun target(capture: ByTestCapture): Target? = examine(capture, original = true)?.target

    /** Why Accept Actual is not offered for [capture], where it would be but for the values that reach its `==`. */
    @RequiresReadLock
    fun refusal(capture: ByTestCapture): Refusal? = examine(capture, original = true)?.refusal

    /**
     * What [target] and [refusal] read: [original], whether the range must hold what the run left there,
     * as the card's link asks, or may hold what an accept wrote too, as each edit of the platform's diff.
     */
    @RequiresReadLock
    private fun examine(capture: ByTestCapture, original: Boolean): Examined? {
        val report = capture.report ?: return null
        val comparison = report.exception?.comparison ?: return null
        val actual = comparison.actualLiteral ?: return null
        val reported = comparison.rightRange?.takeIf { it.literal == true } ?: return null
        val anchor = capture.expected ?: return null
        val range = anchor.current() ?: return null
        if (original && anchor.document.immutableCharSequence.subSequence(range.startOffset, range.endOffset).toString() != anchor.text) return null
        // null: by could not tell whether it is parametrized, in a loop, or in the test's own function
        val params = report.params ?: return null
        val repeated = reported.repeated ?: return null
        val inTest = reported.inTest ?: return null
        val refusal = when {
            capture.subtest -> Refusal.SUBTEST
            params.isNotEmpty() -> Refusal.PARAMETRIZED
            repeated -> Refusal.REPEATED
            capture.runs?.shares(capture, reported) == true -> Refusal.SHARED
            else -> null
        }
        if (refusal != null) return Examined(null, refusal)
        val string = ByActualLiteral.string(actual)?.takeIf { it.exact }?.value
        if (string != null && !PsiDocumentManager.getInstance(project).isCommitted(anchor.document)) return null
        val literal = string?.let { literalAt(anchor.document, range) }?.takeIf { valueOf(it, anchor.file) != null }
        // the string into the literal, through its own escapes, where they read back as it; or the literal by sent
        val spelled = literal?.let { spelled(it, checkNotNull(string), anchor.file) }
        val text = spelled ?: actual
        if (!encodable(anchor, text)) return null
        // a helper's, as by says: named by the frame the assertion failed in, the deepest
        val helper = if (inTest) null else report.frames.lastOrNull()?.function
        return Examined(Target(capture, anchor, actual, literal?.takeIf { spelled != null }, string?.takeIf { spelled != null }, text, helper), null)
    }

    /**
     * The string literal the platform's diff of the failure [stackTrace] makes editable, whose expected
     * value, as its `testFailed` wrote it, is [expected]: of the most recent run that has one. Only
     * where both sides of the diff are the strings themselves: the actual string `by` sent as its text,
     * `left`, and the literal's value `right`, which of two strings are their very characters, a control
     * character and half of a surrogate pair among them. Any other value's text is `pprint`'s, which no
     * edit of it can be written into the test as, nor can a string's that no string here is of
     * ([ByActualLiteral.Str.exact]): their diff stays read-only, and the card's Accept Actual writes
     * them. Nor of a string holding a `\r`, which the diff's documents hold as a line break (measured: an
     * actual `one\r\ntwo` is shown as `one\ntwo`, its separator CRLF), and an edit hands back as one.
     */
    @RequiresReadLock
    fun expectedOf(stackTrace: String, expected: String): Target? {
        for (reports in runs.reversed()) {
            ProgressManager.checkCanceled()
            val capture = reports.ofStacktrace(stackTrace) ?: continue
            val comparison = capture.report?.exception?.comparison?.takeIf { it.right == expected } ?: continue
            if ('\r' in comparison.left || '\r' in comparison.right) continue
            val target = target(capture) ?: continue
            val literal = target.literal ?: continue
            if (target.string == comparison.left && valueOf(literal, target.anchor.file) == comparison.right) return target
        }
        return null
    }

    /** Writes [capture]'s actual value over its expected one, as one command; false where it is not offered. */
    @RequiresEdt
    fun accept(capture: ByTestCapture): Boolean {
        var written = false
        WriteCommandAction.writeCommandAction(project).withName(BasedPythonBundle.message("acceptActual.command")).run<RuntimeException> {
            // the literal is read off the file's tree, which an edit since may not have reached yet
            capture.expected?.document?.let(PsiDocumentManager.getInstance(project)::commitDocument)
            val target = target(capture) ?: return@run
            written = write(target, target.text)
        }
        return written
    }

    /**
     * Writes [value] into the literal [element] is, the expected value of a run's failure, as the
     * platform's diff asks as its expected side is edited: within the command of the edit, or one of
     * its own. Nothing where the literal is no longer what the run or an accept left, or its escaping
     * does not write [value] as text a file holds that reads back as it.
     */
    @RequiresWriteLock
    fun update(element: PsiElement, value: String) {
        val literal = element as? PsiLanguageInjectionHost ?: return
        val document = PsiDocumentManager.getInstance(project).getDocument(literal.containingFile) ?: return
        val capture = runs.reversed().asSequence()
            .flatMap { it.captures() }
            .firstOrNull { capture -> capture.expected?.let { it.document == document && it.current() == literal.textRange } == true }
            ?: return
        val target = examine(capture, original = false)?.target ?: return
        // what the run said of it is still where it was, and a string is written into it
        if (target.literal != literal) return
        val text = spelled(literal, value, target.anchor.file) ?: return
        if (CommandProcessor.getInstance().currentCommand != null) {
            write(target, text)
        } else {
            WriteCommandAction.writeCommandAction(project).withName(BasedPythonBundle.message("acceptActual.command")).run<RuntimeException> {
                write(target, text)
            }
        }
    }

    /**
     * Writes [text] over [target]'s right side, and has what points into the file follow: the anchor,
     * the lines the run's card shows, and the failed-line marks. Nothing where the file's charset cannot
     * hold it.
     */
    @RequiresWriteLock
    private fun write(target: Target, text: String): Boolean {
        val anchor = target.anchor
        val document = anchor.document
        val at = anchor.current() ?: return false
        if (!encodable(anchor, text)) return false
        ByTestFailedLines.getInstance(project).follow(anchor.file, document)
        document.replaceString(at.startOffset, at.endOffset, text)
        PsiDocumentManager.getInstance(project).commitDocument(document)
        anchor.moved(TextRange(at.startOffset, at.startOffset + text.length), text)
        target.capture.accepted = true
        if (!FileEditorManager.getInstance(project).isFileOpen(anchor.file)) ByTestFailedLines.getInstance(project).writeBack(anchor.file, close = true)
        project.messageBus.syncPublisher(ACCEPTED).accepted(target.capture)
        return true
    }

    /**
     * [literal] as its manipulator spells it holding [value], made on a copy, and so written as text: a
     * change of the file's tree indents each line a multi-line leaf adds, which is the value's own. Null
     * where what it spelled is not text a file holds as written ([held]), or does not read back as
     * [value].
     */
    @RequiresReadLock
    private fun spelled(literal: PsiLanguageInjectionHost, value: String, file: VirtualFile): String? {
        val copy = literal.copy() as? PsiLanguageInjectionHost ?: return null
        val written = ElementManipulators.handleContentChange(copy, value) ?: return null
        return written.text.takeIf { held(it) && valueOf(written, file) == value }
    }

    /**
     * Whether [text] can be written into [anchor]'s file: whether the charset the file is saved in, as its
     * text says it where its file type reads one from it, as python's coding cookie, can hold it.
     */
    @RequiresReadLock
    private fun encodable(anchor: ByExpectedAnchor, text: String): Boolean =
        LoadTextUtil.extractCharsetFromFileContent(project, anchor.file, anchor.document.immutableCharSequence).newEncoder().canEncode(text)

    /** Told of each actual value written into a test, from the card or from the platform's diff. */
    fun interface Listener {
        fun accepted(capture: ByTestCapture)
    }

    /** The string literal that is exactly [range] of [document]; see [valueOf]. */
    @RequiresReadLock
    private fun literalAt(document: Document, range: TextRange): PsiLanguageInjectionHost? {
        val documents = PsiDocumentManager.getInstance(project)
        if (!documents.isCommitted(document)) return null
        val file = documents.getPsiFile(document) ?: return null
        val literal = PsiTreeUtil.findElementOfClassAtRange(file, range.startOffset, range.endOffset, PsiLanguageInjectionHost::class.java)
        return literal?.takeIf { it.textRange == range }
    }

    companion object {
        fun getInstance(project: Project): ByAcceptActual = project.service()

        @Topic.ProjectLevel
        val ACCEPTED: Topic<Listener> = Topic(Listener::class.java, Topic.BroadcastDirection.NONE)

        /**
         * The value [literal], in [file], holds, where it is one plain string literal its manipulator
         * writes, and the plugin knows the value of: not an f-string, whose braces hold code, nor bytes,
         * nor a concatenation of literals, and not a triple-quoted literal of a `.by`, whose value is
         * `by`'s dedent of its lines. Null otherwise.
         */
        @RequiresReadLock
        fun valueOf(literal: PsiLanguageInjectionHost, file: VirtualFile? = literal.containingFile?.virtualFile): String? {
            if (!literal.isValidHost) return null
            val manipulator = ElementManipulators.getManipulator(literal) ?: return null
            val text = literal.text
            val shape = StringLiteralShape.of(text) ?: return null
            if (!shape.isTerminated || shape.isFString || shape.isBytes || !single(text, shape)) return null
            if (shape.isTriple && file?.extension.equals("by", ignoreCase = true)) return null
            val content = TextRange(shape.contentStart, shape.contentEnd)
            if (manipulator.getRangeInElement(literal) != content) return null
            val value = StringBuilder()
            return value.takeIf { literal.createLiteralTextEscaper().decode(content, it) }?.toString()
        }

        /**
         * Whether a file holds [text], a literal as a manipulator spelled it, as it is written: no
         * control character but a line break and a tab, as python refuses a nul in source and reads a
         * `\r` as a line break, and no half of a surrogate pair, which no file can be saved holding.
         * basedpython's own manipulator escapes each; another language's need not.
         */
        private fun held(text: String): Boolean {
            var index = 0
            while (index < text.length) {
                val character = text[index]
                when {
                    Character.isISOControl(character) && character != '\n' && character != '\t' -> return false
                    Character.isHighSurrogate(character) && index + 1 < text.length && Character.isLowSurrogate(text[index + 1]) -> index++
                    Character.isSurrogate(character) -> return false
                }
                index++
            }
            return true
        }

        /** Whether [text] is one literal of [shape]: nothing in its content closes it, so it is not `"a" "b"`. */
        private fun single(text: String, shape: StringLiteralShape): Boolean {
            val closing = if (shape.isTriple) "${shape.quote}".repeat(3) else "${shape.quote}"
            var index = shape.contentStart
            while (index < shape.contentEnd) {
                // a backslash keeps the character after it from closing the literal, raw or not
                if (text[index] == '\\') {
                    index += 2
                    continue
                }
                if (text.startsWith(closing, index)) return false
                index++
            }
            return true
        }
    }
}

/**
 * Where the expected value of a test's failed `==` is in its file, as `by` reported it ([reported]),
 * anchored as the report arrived: a marker on the file's document, which an edit around it moves, so
 * that what is accepted is written where `by` said, or nowhere.
 *
 * Kept by the run's [ByTestCapture], and let go of with it: nothing of it is in a holder of the
 * platform's.
 *
 * What the range may hold is what it held as the report arrived, and what each accept wrote there,
 * which an undo puts back: anything else, typed into it or over it, and nothing is written there again.
 * A marker on exactly the text a change replaces is kept, on the text replacing it (measured in
 * 263.8311), so an accept, and its undo, leave it on the literal.
 *
 * @property text what the range held as the report arrived
 */
internal class ByExpectedAnchor private constructor(
    val file: VirtualFile,
    val document: Document,
    @Volatile private var marker: RangeMarker,
    val text: String,
    val reported: ByTestReport.SourceRange,
) {

    /** What the range may hold: [text], and what each accept wrote. */
    private val known: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { add(text) }

    /** Where the range is now; null when what was there is no longer: an edit took it, or changed its text. */
    @RequiresReadLock
    fun current(): TextRange? {
        val marker = marker
        if (!marker.isValid) return null
        val range = marker.textRange
        if (range.endOffset > document.textLength) return null
        return range.takeIf { document.charsSequence.subSequence(range.startOffset, range.endOffset).toString() in known }
    }

    /**
     * How many more lines the range holds now than it did as the report arrived, of a range holding
     * what it held then or what an accept wrote; 0 for one an edit since took.
     */
    @RequiresReadLock
    fun addedLines(): Int {
        val range = current() ?: return 0
        return document.getLineNumber(range.endOffset) - document.getLineNumber(range.startOffset) - text.count { it == '\n' }
    }

    /** The range is now [range] and holds [text], as an accept wrote it. */
    @RequiresWriteLock
    fun moved(range: TextRange, text: String) {
        known += text
        if (marker.textRange == range) return
        marker.dispose()
        marker = document.createRangeMarker(range)
    }

    fun dispose() {
        marker.dispose()
    }

    companion object {
        /**
         * [range], `by`'s place of a right side, anchored in the document of the file [place] finds for
         * it; null where there is no such file, the range is not in it, or its document had unsaved
         * changes, as `by` read the file as it is on disk.
         */
        fun anchor(range: ByTestReport.SourceRange, place: (String) -> VirtualFile?): ByExpectedAnchor? =
            ReadAction.computeBlocking<ByExpectedAnchor?, RuntimeException> {
                val file = place(range.file) ?: return@computeBlocking null
                val documents = FileDocumentManager.getInstance()
                val document = documents.getDocument(file) ?: return@computeBlocking null
                if (documents.isDocumentUnsaved(document)) return@computeBlocking null
                val offsets = offsets(document, range) ?: return@computeBlocking null
                val text = document.charsSequence.subSequence(offsets.startOffset, offsets.endOffset).toString()
                ByExpectedAnchor(file, document, document.createRangeMarker(offsets), text, range)
            }

        /** [range]'s offsets in [document], whose columns are its own UTF-16 units; null for one not in it. */
        fun offsets(document: Document, range: ByTestReport.SourceRange): TextRange? {
            if (range.line < 1 || range.endLine < range.line || range.endLine > document.lineCount) return null
            val start = offset(document, range.line, range.start) ?: return null
            val end = offset(document, range.endLine, range.end) ?: return null
            return if (start < end) TextRange(start, end) else null
        }

        private fun offset(document: Document, line: Int, column: Int): Int? {
            val lineStart = document.getLineStartOffset(line - 1)
            return (lineStart + column).takeIf { column >= 0 && it <= document.getLineEndOffset(line - 1) }
        }
    }
}
