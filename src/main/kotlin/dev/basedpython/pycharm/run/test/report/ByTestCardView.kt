package dev.basedpython.pycharm.run.test.report

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffDialogHints
import com.intellij.diff.DiffManager
import com.intellij.diff.chains.DiffRequestChain
import com.intellij.diff.chains.DiffRequestProducerException
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.execution.testframework.actions.TestDiffRequestProcessor
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.stacktrace.DiffHyperlink
import com.intellij.icons.AllIcons
import com.intellij.ide.setToolTipText
import com.intellij.openapi.Disposable
import com.intellij.openapi.ListSelection
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.asContextElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.LineNumberConverter
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.ui.RoundedLineBorder
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.BottomGap
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.intellij.util.ui.UIUtil
import dev.basedpython.pycharm.run.test.report.ByTestCardModel.Captured
import dev.basedpython.pycharm.run.test.report.ByTestCardModel.Frame
import dev.basedpython.pycharm.run.test.report.ByTestCardModel.Kind
import dev.basedpython.pycharm.run.test.report.ByTestCardModel.Members
import dev.basedpython.pycharm.util.BasedPythonBundle
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Draws a test's failure card ([ByTestCardModel]) and a run's or a suite's summary ([ByTestSummaryModel])
 * with the platform's UI DSL: the code frame in a read-only editor with the file's own highlighter, a
 * failed `==` in the platform's diff, frames as links.
 *
 * What a card holds that must be let go of — its editor, its diff — is [disposable]'s, which the card's
 * panel disposes when it draws another.
 *
 * @param select selects a test in the run's results tree, as a link to one does
 * @param accept writes the actual value of the card's failed `==` over its expected one, as its Accept
 *   Actual link does, where the card offers it
 */
internal class ByTestCardView(
    private val project: Project,
    private val disposable: Disposable,
    private val select: (SMTestProxy) -> Unit,
    private val accept: () -> Unit = {},
) {

    @RequiresEdt
    fun card(model: ByTestCardModel): JComponent = panel {
        row {
            icon(iconOf(model.kind))
            label(model.kind.text).applyToComponent {
                font = JBFont.label().asBold()
                if (model.kind.failed) foreground = NamedColorUtil.getErrorForeground()
            }
            label(model.name).applyToComponent { font = JBFont.label().biggerOn(1f).asBold() }
            for (chip in model.chips) cell(chip(chip))
            model.durationMs?.let { label(BasedPythonBundle.message("card.duration", it)).applyToComponent { foreground = UIUtil.getContextHelpForeground() } }
        }
        model.said?.let { said -> row { cell(textArea(said, monospaced = false)).align(AlignX.FILL) } }
        // where pytest says the skip came from, a link as a frame is
        model.skippedAt?.let { at -> group(BasedPythonBundle.message("card.skippedAt")) { frame(at) } }
        // and the frame it was raised from, where pytest put the skip elsewhere, a library's folded as among a failure's frames
        model.skipRaisedAt?.let { at -> group(BasedPythonBundle.message("card.raisedAt")) { frames(listOf(at)) } }
        model.raised?.let { raised ->
            group(BasedPythonBundle.message("card.whatFailed")) {
                row {
                    label(ByTestCardModel.title(raised.type, raised.message)).applyToComponent {
                        font = JBFont.label().asBold()
                        foreground = NamedColorUtil.getErrorForeground()
                    }
                }
                val failing = model.failing
                if (model.snippet != null && failing != null) row { cell(codeFrame(model.snippet, failing.line)).align(AlignX.FILL) }
                val explanation = model.explanation
                if (explanation.any { it.isNotBlank() }) row { cell(textArea(explanation.joinToString("\n").trimEnd())).align(AlignX.FILL) }
                // what pytest cut, said under what it kept, the full diff, where there is one, below
                model.truncation?.let { truncation -> row { comment(StringUtil.escapeXmlEntities(truncation)) } }
                raised.comparison?.let { comparison ->
                    val request = diff(model.name, comparison)
                    // where the actual value can be accepted, the platform's own diff, whose expected side is the test's
                    val platform = model.diff?.takeIf { model.acceptable }
                    row { cell(fillWidth(embeddedDiff(request, comparison, platform))).align(AlignX.FILL) }
                    row {
                        link(BasedPythonBundle.message("card.openDiff")) {
                            if (platform != null) {
                                DiffManager.getInstance().showDiff(project, platformChain(platform), DiffDialogHints.DEFAULT)
                            } else {
                                DiffManager.getInstance().showDiff(project, diff(model.name, comparison))
                            }
                        }
                        if (model.acceptable) {
                            link(BasedPythonBundle.message("card.acceptActual")) { accept() }
                        } else if (model.accepted) {
                            label(BasedPythonBundle.message("card.acceptActual.done")).applyToComponent { foreground = UIUtil.getContextHelpForeground() }
                        }
                    }
                    // what other values reach the same ==, where it can be told: they would fail the one accepted
                    val said = model.acceptHelper?.takeIf { model.acceptable }?.let { helper ->
                        // the decorated def pytest does not run as the test, where it runs a decorator's function in its place
                        model.acceptWrapper?.let { BasedPythonBundle.message("card.acceptActual.wrapped", helper, it) }
                            ?: BasedPythonBundle.message("card.acceptActual.helper", helper)
                    } ?: model.acceptRefusal?.text
                    said?.let { row { comment(StringUtil.escapeXmlEntities(it)) } }
                }
            }
        }
        model.group?.let { exceptions ->
            group(BasedPythonBundle.message("card.group", exceptions.count)) { members(exceptions) }
        }
        if (model.failedSubtests.isNotEmpty()) {
            group(BasedPythonBundle.message("card.failedSubtests")) {
                for (subtest in model.failedSubtests) {
                    row {
                        icon(AllIcons.RunConfigurations.TestFailed)
                        link(subtest.name) { select(subtest) }
                        subtest.errorMessage?.let { label(it.lineSequence().first()).applyToComponent { foreground = UIUtil.getContextHelpForeground() } }
                    }
                }
            }
        }
        if (model.frames.isNotEmpty() || model.causes.isNotEmpty()) {
            group(BasedPythonBundle.message("card.where")) {
                frames(model.frames)
                causes(model.causes)
            }
        }
        model.teardown?.let { teardown ->
            group(BasedPythonBundle.message("card.teardown")) {
                row {
                    label(ByTestCardModel.title(teardown.raised.type, teardown.raised.message)).applyToComponent {
                        font = JBFont.label().asBold()
                        foreground = NamedColorUtil.getErrorForeground()
                    }
                }
                if (teardown.explanation.any { it.isNotBlank() }) row { cell(textArea(teardown.explanation.joinToString("\n").trimEnd())).align(AlignX.FILL) }
                teardown.truncation?.let { truncation -> row { comment(StringUtil.escapeXmlEntities(truncation)) } }
                frames(teardown.frames)
                teardown.group?.let { subExceptions(it) }
                causes(teardown.causes)
            }
        }
        if (model.captured.isNotEmpty()) {
            group(BasedPythonBundle.message("card.captured")) {
                for (section in model.captured) {
                    collapsibleGroup(section.title) {
                        when (section) {
                            is Captured.Text -> row { cell(textArea(section.text.trimEnd())).align(AlignX.FILL) }
                            is Captured.Log -> for (record in section.records) {
                                row {
                                    label(record.level).applyToComponent {
                                        font = monospace()
                                        foreground = levelColor(record.level)
                                    }
                                    record.logger?.let { label(it).applyToComponent { foreground = UIUtil.getContextHelpForeground() } }
                                    label(record.message)
                                    where(record.file, record.line, model.files)
                                }
                            }
                            is Captured.Warnings -> for (warning in section.warnings) {
                                row {
                                    label("${warning.category}: ${warning.message}")
                                    where(warning.file, warning.line, model.files)
                                }
                            }
                        }
                    }.expanded = true
                }
            }
        }
    }

    @RequiresEdt
    fun summary(model: ByTestSummaryModel): JComponent = panel {
        row { label(model.name).applyToComponent { font = JBFont.label().biggerOn(1f).asBold() } }
        if (model.counts.isEmpty()) row { label(BasedPythonBundle.message("card.summary.noTests")) }
        row {
            for ((kind, count) in model.counts) {
                icon(iconOf(kind))
                label(count(kind, count))
            }
        }
        if (model.subtests.isNotEmpty()) {
            row { label(BasedPythonBundle.message("card.summary.subtests", model.subtests.entries.joinToString(", ") { (kind, count) -> count(kind, count) })) }
        }
        if (model.failures.isNotEmpty()) {
            group(BasedPythonBundle.message("card.summary.failures")) {
                for (failure in model.failures) {
                    // a failure of one test is a row of its own: the test, and what it raised
                    failure.tests.singleOrNull()?.let { test ->
                        row {
                            link(test.name) { select(test) }
                            label(failure.title).applyToComponent { foreground = NamedColorUtil.getErrorForeground() }
                        }
                        continue
                    }
                    row {
                        label(BasedPythonBundle.message("card.summary.failureGroup", failure.tests.size, failure.title)).applyToComponent {
                            foreground = NamedColorUtil.getErrorForeground()
                        }
                    }
                    indent {
                        row {
                            for (test in failure.tests.take(LINKED_TESTS)) link(test.name) { select(test) }
                            if (failure.tests.size > LINKED_TESTS) label(BasedPythonBundle.message("card.summary.more", failure.tests.size - LINKED_TESTS))
                        }
                    }
                }
            }
        }
        if (model.skips.isNotEmpty()) {
            group(BasedPythonBundle.message("card.summary.skipped")) {
                for (skip in model.skips) {
                    // a skip of one test is a row of its own, as a failure of one is
                    skip.tests.singleOrNull()?.let { test ->
                        row {
                            link(test.name) { select(test) }
                            label(skip.title).applyToComponent { foreground = UIUtil.getContextHelpForeground() }
                        }
                        continue
                    }
                    row { label(BasedPythonBundle.message("card.summary.skipGroup", skip.tests.size, skip.title)) }
                    indent {
                        row {
                            for (test in skip.tests.take(LINKED_TESTS)) link(test.name) { select(test) }
                            if (skip.tests.size > LINKED_TESTS) label(BasedPythonBundle.message("card.summary.more", skip.tests.size - LINKED_TESTS))
                        }
                    }
                }
            }
        }
        if (model.slowest.isNotEmpty()) {
            group(BasedPythonBundle.message("card.summary.slowest")) {
                for ((test, duration) in model.slowest) {
                    row {
                        link(test.name) { select(test) }
                        label(BasedPythonBundle.message("card.duration", duration)).applyToComponent { foreground = UIUtil.getContextHelpForeground() }
                    }
                }
            }
        }
        if (model.warnings.isNotEmpty()) {
            group(BasedPythonBundle.message("card.summary.warnings")) {
                for (group in model.warnings) {
                    row {
                        label(BasedPythonBundle.message("card.summary.warningGroup", group.tests.size, "${group.warning.category}: ${group.warning.message}"))
                        where(group.warning.file, group.warning.line, model.files)
                    }
                    row { comment(group.tests.joinToString(", ") { StringUtil.escapeXmlEntities(it.name) }) }
                }
            }
        }
        model.session?.let { session -> group(BasedPythonBundle.message("card.session")) { session(session, model.workers, model.files) } }
        if (model.header.isNotEmpty()) {
            // pytest's line naming the platform, python, pytest and pluggy, without the interpreter's path after them
            val first = model.header.firstOrNull { !it.startsWith("=") }?.substringBefore(" -- /")?.trim() ?: model.header.first()
            collapsibleGroup(BasedPythonBundle.message("card.summary.session", first)) {
                row { cell(textArea(model.header.joinToString("\n"))).align(AlignX.FILL) }
            }
        }
    }

    /**
     * What `by` told of the session, as data: the python, its executable a tooltip, pytest, the rootdir and
     * the configuration file, each a link where the project holds it, [files], the plugins but `by`'s own,
     * folded where there are more than [ByTestSummaryModel.PLUGINS_SHOWN], the workers pytest-xdist runs the
     * tests in, as `by`'s `byWorkers` counts them, [workers], and the arguments.
     */
    private fun Panel.session(session: ByTestSession, workers: ByTestWorkers?, files: Map<String, VirtualFile>) {
        row(BasedPythonBundle.message("card.session.python")) {
            label(ByTestSummaryModel.python(session)).applyToComponent {
                setToolTipText(HtmlChunk.text(session.python.executable))
            }
        }
        row(BasedPythonBundle.message("card.session.pytest")) { label(session.pytest) }
        row(BasedPythonBundle.message("card.session.rootdir")) { path(session.rootdir, files) }
        row(BasedPythonBundle.message("card.session.configfile")) {
            val configfile = session.configfile
            if (configfile != null) {
                path(configfile, files)
            } else {
                label(BasedPythonBundle.message("card.session.none")).applyToComponent { foreground = UIUtil.getContextHelpForeground() }
            }
        }
        val plugins = session.shownPlugins
        if (plugins.size > ByTestSummaryModel.PLUGINS_SHOWN) {
            collapsibleGroup(BasedPythonBundle.message("card.session.plugins.folded", plugins.size, plugins.joinToString(", ") { it.name })) {
                for (plugin in plugins) row { label(ByTestSummaryModel.plugin(plugin)) }
            }.apply {
                topGap(TopGap.NONE)
                bottomGap(BottomGap.NONE)
            }
        } else if (plugins.isNotEmpty()) {
            row(BasedPythonBundle.message("card.session.plugins")) { label(plugins.joinToString(", ", transform = ByTestSummaryModel::plugin)) }
        }
        ByTestSummaryModel.workers(session, workers)?.let { said -> row(BasedPythonBundle.message("card.session.xdist")) { label(said) } }
        if (session.args.isNotEmpty()) {
            row(BasedPythonBundle.message("card.session.args")) { label(ByTestSummaryModel.args(session)).applyToComponent { font = monospace() } }
        }
    }

    /** [path], a link to the file or directory it is where the project holds it, [files]. */
    private fun com.intellij.ui.dsl.builder.Row.path(path: String, files: Map<String, VirtualFile>) {
        val found = files[path]
        // a directory is selected in the project's view, as the platform navigates to one
        if (found != null) link(path) { OpenFileDescriptor(project, found).navigate(true) } else label(path)
    }

    /** Each of [causes] under its relation to the exception before it, with its frames, and of a group its members. */
    private fun Panel.causes(causes: List<ByTestCardModel.Cause>) {
        for (cause in causes) {
            row {
                label(ByTestCardModel.relation(cause.relation, ByTestCardModel.title(cause.type, cause.message))).applyToComponent {
                    font = JBFont.label().asBold()
                }
            }.topGap(TopGap.SMALL)
            frames(cause.frames)
            cause.group?.let { subExceptions(it) }
        }
    }

    /** [group]'s members under a heading of their own, below the frames of the group they are of. */
    private fun Panel.subExceptions(group: Members) {
        row { label(BasedPythonBundle.message("card.group", group.count)).applyToComponent { foreground = UIUtil.getContextHelpForeground() } }
        indent { members(group) }
    }

    /**
     * Each member of [group], numbered, its frames, chained exceptions and own members folded under its
     * line, the first [EXPANDED_MEMBERS] unfolded, so a group of many is a list of lines; and how many
     * more python left out.
     */
    private fun Panel.members(group: Members) {
        group.members.forEachIndexed { index, member ->
            val title = BasedPythonBundle.message("card.member", index + 1, ByTestCardModel.title(member.type, member.message))
            if (!member.expandable) {
                row { label(title) }
                return@forEachIndexed
            }
            collapsibleGroup(title) {
                if (member.more.isNotEmpty()) row { cell(textArea(member.more.joinToString("\n"))).align(AlignX.FILL) }
                frames(member.frames)
                member.group?.let { members(it) }
                causes(member.causes)
            }.apply {
                expanded = index < EXPANDED_MEMBERS
                // a line each, as close as the rows around them
                topGap(TopGap.NONE)
                bottomGap(BottomGap.NONE)
            }
        }
        if (group.omitted > 0) {
            row { label(BasedPythonBundle.message("card.group.more", group.omitted)).applyToComponent { foreground = UIUtil.getContextHelpForeground() } }
        }
    }

    private fun count(kind: Kind, count: Int): String = BasedPythonBundle.message("card.count", count, kind.text.lowercase())

    /** [frames] as links, the deepest last, each run of a library's folded. */
    private fun Panel.frames(frames: List<Frame>) {
        var index = 0
        while (index < frames.size) {
            val frame = frames[index]
            if (!frame.library) {
                frame(frame)
                index++
                continue
            }
            val run = frames.drop(index).takeWhile { it.library }
            collapsibleGroup(BasedPythonBundle.message("card.libraryFrames", run.size)) {
                run.forEach { frame(it) }
            }
            index += run.size
        }
    }

    private fun Panel.frame(frame: Frame) {
        row {
            val name = frame.function ?: frame.path.substringAfterLast('/')
            if (frame.file != null) link(name) { open(frame.file, frame.line) } else label(name)
            label("${frame.path}:${frame.line}").applyToComponent { foreground = UIUtil.getContextHelpForeground() }
            if (frame.test) cell(chip(BasedPythonBundle.message("card.frame.test")))
            // a function of the transpiler's own, which the .by writes no text of, under python's name
            if (frame.helper) cell(chip(BasedPythonBundle.message("card.frame.helper")))
            when {
                frame.raised && !frame.library -> cell(chip(BasedPythonBundle.message("card.frame.raised")))
                frame.deepest -> cell(chip(BasedPythonBundle.message("card.frame.intoLibrary")))
            }
        }
        indent {
            frame.source?.let { source -> row { label(source.trim()).applyToComponent { font = monospace() } } }
            values(BasedPythonBundle.message("card.args", frame.args.size), frame.args)
            values(BasedPythonBundle.message("card.locals", frame.locals.size), frame.locals)
        }
    }

    private fun Panel.values(title: String, values: Map<String, String>) {
        if (values.isEmpty()) return
        collapsibleGroup(title) {
            for ((name, value) in values) row { label("$name = $value").applyToComponent { font = monospace() } }
        }
    }

    /** A link to [file] at [line], when the report says where, and the project holds it, [files]. */
    private fun com.intellij.ui.dsl.builder.Row.where(file: String?, line: Int?, files: Map<String, VirtualFile>) {
        val where = ByTestCardModel.where(file, line) ?: return
        val found = file?.let(files::get)
        if (found != null) link(where) { open(found, line ?: 1) } else label(where).applyToComponent { foreground = UIUtil.getContextHelpForeground() }
    }

    private fun open(file: VirtualFile, line: Int) {
        OpenFileDescriptor(project, file, (line - 1).coerceAtLeast(0), 0).navigate(true)
    }

    /**
     * [snippet], the lines around the failing frame's, in a read-only editor with its file's own
     * highlighter and the file's line numbers, the frame's line, [line], marked.
     */
    private fun codeFrame(snippet: ByTestCardModel.Snippet, line: Int): JComponent {
        val document = EditorFactory.getInstance().createDocument(snippet.text)
        val editor = EditorFactory.getInstance().createViewer(document, project, EditorKind.PREVIEW) as EditorEx
        Disposer.register(disposable) { EditorFactory.getInstance().releaseEditor(editor) }
        editor.highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(project, snippet.file)
        editor.settings.apply {
            isLineNumbersShown = true
            isLineMarkerAreaShown = false
            isFoldingOutlineShown = false
            isIndentGuidesShown = false
            isCaretRowShown = false
            additionalLinesCount = 0
            additionalColumnsCount = 0
            isRightMarginShown = false
        }
        editor.gutter.setLineNumberConverter(Shifted(snippet.first))
        editor.setVerticalScrollbarVisible(false)
        val marked = line - 1 - snippet.first
        val start = document.getLineStartOffset(marked)
        val end = document.getLineEndOffset(marked)
        val indent = document.charsSequence.subSequence(start, end).indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        editor.markupModel.addRangeHighlighter(
            CodeInsightColors.ERRORS_ATTRIBUTES,
            start + indent,
            end,
            HighlighterLayer.ERROR,
            HighlighterTargetArea.EXACT_RANGE,
        )
        val height = editor.lineHeight * document.lineCount + JBUI.scale(EDITOR_INSETS)
        val holder = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.customLine(JBColor.border(), 1)
            add(editor.component, BorderLayout.CENTER)
        }
        return fillWidth(holder, height)
    }

    /**
     * A line number in the snippet as the file's: the snippet starts at the file's line [first], 0-based.
     * Asked while the editor paints, so it takes no lock.
     */
    internal class Shifted(private val first: Int) : LineNumberConverter.Increasing {
        override fun convert(editor: Editor, lineNumber: Int): Int = lineNumber + first
    }

    /** The two sides of [comparison], the right of the `==` expected and its left actual, as the platform's own diff of a test's values is. */
    private fun diff(name: String, comparison: ByTestReport.Comparison): SimpleDiffRequest {
        val contents = DiffContentFactory.getInstance()
        return SimpleDiffRequest(
            BasedPythonBundle.message("card.diff.title", name),
            contents.create(project, comparison.right),
            contents.create(project, comparison.left),
            BasedPythonBundle.message("card.diff.expected"),
            BasedPythonBundle.message("card.diff.actual"),
        )
    }

    /** The platform's own diff of [link]'s failure, as the results' Show Difference opens it. */
    private fun platformChain(link: DiffHyperlink): DiffRequestChain =
        TestDiffRequestProcessor.createRequestChain(project, ListSelection.createSingleton(link))

    /**
     * [request], or, where [platform] is the platform's diff of the same failure, that diff once it has
     * been made, which asks the language's `TestDiffProvider` ([ByTestDiffProvider]) in a read action of
     * its own, so off the EDT: its expected side the test's, where an edit is written into it.
     */
    private fun embeddedDiff(request: SimpleDiffRequest, comparison: ByTestReport.Comparison, platform: DiffHyperlink? = null): JComponent {
        val panel = DiffManager.getInstance().createRequestPanel(project, disposable, null)
        panel.setRequest(request)
        val producer = platform?.let { platformChain(it).requests.firstOrNull() }
        if (producer != null) {
            val made = ByAcceptActual.getInstance(project).scope.launch(Dispatchers.Default) {
                val made = try {
                    coroutineToIndicator { indicator -> producer.process(UserDataHolderBase(), indicator) }
                } catch (e: DiffRequestProducerException) {
                    LOG.warn("the platform's diff of ${platform.testName} could not be made", e)
                    return@launch
                }
                withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { panel.setRequest(made) }
            }
            // the card let go of before it is made: so is the diff
            Disposer.register(disposable) { made.cancel() }
        }
        // a line more than the longer side, as the viewer leaves one below the last
        val lines = (maxOf(comparison.left.lines().size, comparison.right.lines().size) + 1).coerceIn(MIN_DIFF_LINES, MAX_DIFF_LINES)
        val lineHeight = editorLineHeight()
        return JPanel(BorderLayout()).apply {
            add(panel.component, BorderLayout.CENTER)
            preferredSize = Dimension(JBUI.scale(NARROW), lineHeight * lines + JBUI.scale(DIFF_CHROME))
        }
    }

    private fun editorLineHeight(): Int {
        val font = monospace()
        return UIUtil.getLineHeight(JBLabel().apply { this.font = font }).coerceAtLeast(font.size + JBUI.scale(4))
    }

    private fun fillWidth(component: JComponent, height: Int = component.preferredSize.height): JComponent =
        object : JPanel(BorderLayout()) {
            init {
                isOpaque = false
                add(component, BorderLayout.CENTER)
            }

            // as wide as the card lets it be, never wider: its own width is its longest line's
            override fun getPreferredSize(): Dimension = Dimension(JBUI.scale(NARROW), height)
        }

    /** Text as the console writes it, wrapped to the card, selectable. */
    private fun textArea(text: String, monospaced: Boolean = true): JComponent = JBTextArea(text).apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = !monospaced
        font = if (monospaced) monospace() else JBFont.label()
        isOpaque = false
        border = JBUI.Borders.empty()
    }

    private fun chip(text: String): JComponent = JBLabel(text).apply {
        font = JBFont.small()
        border = JBUI.Borders.compound(RoundedLineBorder(JBColor.border(), JBUI.scale(CHIP_ARC)), JBUI.Borders.empty(0, CHIP_PADDING))
    }

    private fun monospace(): Font = EditorColorsManager.getInstance().globalScheme.getFont(EditorFontType.PLAIN)

    private fun levelColor(level: String): Color = when (level) {
        "CRITICAL", "ERROR" -> NamedColorUtil.getErrorForeground()
        "WARNING" -> JBColor.namedColor("Label.warningForeground", JBColor(0xA36600, 0xD9A343))
        else -> UIUtil.getContextHelpForeground()
    }

    companion object {
        private val LOG = logger<ByTestCardView>()

        private const val MIN_DIFF_LINES = 3
        private const val MAX_DIFF_LINES = 16

        /** The diff's toolbar and its sides' titles, above the text. */
        private const val DIFF_CHROME = 100
        private const val EDITOR_INSETS = 6
        private const val NARROW = 120
        private const val CHIP_ARC = 10
        private const val CHIP_PADDING = 5
        private const val LINKED_TESTS = 8

        /** How many members of a group are drawn unfolded: the rest are a line each. */
        private const val EXPANDED_MEMBERS = 3

        fun iconOf(kind: Kind): Icon = when (kind) {
            Kind.PASSED -> AllIcons.RunConfigurations.TestPassed
            Kind.FAILED, Kind.XPASSED_STRICT -> AllIcons.RunConfigurations.TestFailed
            Kind.ERROR_SETUP, Kind.ERROR_TEARDOWN, Kind.ERROR -> AllIcons.RunConfigurations.TestError
            Kind.SKIPPED -> AllIcons.RunConfigurations.TestSkipped
            Kind.XFAILED -> AllIcons.RunConfigurations.TestIgnored
            Kind.XPASSED -> AllIcons.RunConfigurations.TestPassed
        }
    }
}
