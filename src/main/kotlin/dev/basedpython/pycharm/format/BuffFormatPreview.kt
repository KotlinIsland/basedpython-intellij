package dev.basedpython.pycharm.format

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.ui.JBColor
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.ui.JBUI
import dev.basedpython.pycharm.lang.BasedPythonFileType
import dev.basedpython.pycharm.lsp.ByAnswer
import dev.basedpython.pycharm.lsp.awaitBy
import dev.basedpython.pycharm.lsp.ext.BuffFormatSampleParams
import dev.basedpython.pycharm.lsp.ext.BuffFormatSettings
import dev.basedpython.pycharm.lsp.ext.BuffServerExtensions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.TextDocumentIdentifier
import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The code style page's sample, [BUFF_CODE_SAMPLE], as `buff` formats it for a `.by` file:
 * `buff/formatSample`, with the settings `buff` resolves for the file, in its dialect.
 *
 * Only `buff` can format it. A sample reindented or requoted by the plugin would be the plugin
 * guessing at what `buff` does, which is wrong as soon as `buff` does something the guess did not,
 * such as aligning the `=` of consecutive assignments.
 *
 * ## When it is asked
 *
 * Once for each file, settings and server: what `buff` makes of the sample changes only when the
 * settings it resolves for the file do, or when another `buff` (perhaps a newer one) answers. So the
 * page asks with what `buff/formatSettings` said ([BuffFormatSettingsService]), and a refresh of the
 * page, which every code style change brings, is served from here while those are the same.
 *
 * ## What is no preview
 *
 * A `buff` from before the request (`MethodNotFound`, as the `buff` of basedpython 0.0.6 answers), a
 * failure, a timeout, and a `null` answer: no preview, and no error, since the page's values say all
 * that matters without one. Only an answer is kept; the others are asked again at the next refresh,
 * so a `buff` that was busy, or had not had the document yet, is not taken at its word for good. A
 * `buff` from before the request answers at once, so asking it again costs little.
 */
@Service(Service.Level.PROJECT)
internal class BuffFormatPreviewService(private val scope: CoroutineScope) {

    /** Which `buff` was asked to format the sample for a file, with which settings. */
    private data class Key(val server: LspClient, val settings: BuffFormatSettings)

    /** What [key] was asked; [text] is `buff`'s answer, or `null` for no preview. */
    private class Asked(val key: Key) {
        val text = CompletableDeferred<String?>()
    }

    /** Weak keys: a file that is gone takes its preview with it. */
    private val asked: MutableMap<VirtualFile, Asked> = ContainerUtil.createConcurrentWeakMap()

    /**
     * The sample as [server] formats it for [file], which it resolved [settings] for: `buff`'s text,
     * or `null` for no preview. Already complete when [server] has answered for these settings;
     * otherwise asked now, in the background.
     */
    fun formatted(server: LspClient, file: VirtualFile, settings: BuffFormatSettings): Deferred<String?> {
        val key = Key(server, settings)
        asked[file]?.takeIf { it.key == key }?.let { return it.text }
        val mine = Asked(key)
        val entry = asked.compute(file) { _, before -> if (before?.key == key) before else mine }!!
        // asked once, by whoever put it in
        if (entry === mine) {
            scope.launch {
                var answer: ByAnswer<String> = ByAnswer.Failed
                try {
                    answer = ask(server, file)
                } finally {
                    // only an answer is kept: anything else is asked again at the next refresh
                    if (answer !is ByAnswer.Answer) asked.remove(file, mine)
                    mine.text.complete(answer.value)
                }
            }
        }
        return entry.text
    }

    /**
     * Shows [file]'s preview through [show], on the EDT in [modality]: at once when [server] has
     * answered for [settings], or else when it does, from the returned job, which a caller that no
     * longer wants it cancels. Nothing is shown while it waits.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun whenFormatted(
        server: LspClient,
        file: VirtualFile,
        settings: BuffFormatSettings,
        modality: ModalityState,
        show: (String?) -> Unit,
    ): Job? {
        val text = formatted(server, file, settings)
        if (text.isCompleted) {
            show(text.getCompleted())
            return null
        }
        return scope.launch {
            val answer = text.await()
            withContext(Dispatchers.EDT + modality.asContextElement()) { show(answer) }
        }
    }

    private suspend fun ask(server: LspClient, file: VirtualFile): ByAnswer<String> {
        val params = BuffFormatSampleParams(TextDocumentIdentifier(server.getDocumentIdentifier(file).uri), BUFF_CODE_SAMPLE)
        return server.awaitBy("buff/formatSample", TIMEOUT_MS) { (it as BuffServerExtensions).formatSample(params) }
    }

    companion object {
        /** Formatting a screenful of code; an answer not had by this is a busy server. */
        private const val TIMEOUT_MS = 5_000L

        fun getInstance(project: Project): BuffFormatPreviewService = project.service()
    }
}

/**
 * The code style page's preview: a read-only editor of its own showing [BuffFormatPreviewService]'s
 * text, highlighted as basedpython, with the right margin at `buff`'s line length and whitespace
 * shown, as Python's page shows its preview. Hidden until `buff` has answered, and when it gives no
 * preview: it never shows the sample as the plugin wrote it, which would look like `buff`'s output
 * and is not.
 *
 * Not `CodeStyleAbstractPanel`'s own preview, which formats its sample with the platform's formatter
 * and builds its editor in the panel's constructor. The editor is released with [parent].
 */
internal class BuffFormatPreview(parent: Disposable) {

    private val document = EditorFactory.getInstance().createDocument("")

    val editor: EditorEx = (EditorFactory.getInstance().createViewer(document) as EditorEx).apply {
        with(settings) {
            isWhitespacesShown = true
            isRightMarginShown = true
            isLineMarkerAreaShown = false
            isIndentGuidesShown = false
            isLineNumbersShown = false
            isFoldingOutlineShown = false
            isCaretRowShown = false
            additionalColumnsCount = 0
            additionalLinesCount = 1
            isUseSoftWraps = false
            setSoftMargins(emptyList())
        }
        highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(BasedPythonFileType.INSTANCE, colorsScheme, null)
        scrollPane.border = JBUI.Borders.empty()
    }

    /**
     * The editor, asking for little room: the page is laid out at its preferred width, and an editor
     * asks for its longest line, which at 100 columns is wider than the dialog. It is given the page's
     * width and the height the form leaves, and scrolls within them.
     */
    val component: JComponent = object : JPanel(BorderLayout()) {
        override fun getPreferredSize(): Dimension =
            Dimension(JBUI.scale(PREFERRED_WIDTH), if (editor.isDisposed) 0 else editor.lineHeight * PREFERRED_LINES)
    }.apply {
        // apart from the comment above, and a line between them, as a group's title has
        border = JBUI.Borders.compound(JBUI.Borders.emptyTop(GAP), JBUI.Borders.customLineTop(JBColor.border()))
        add(editor.component, BorderLayout.CENTER)
        isVisible = false
    }

    /** What is waited for, if anything; replaced by each [update]. */
    private var waiting: Job? = null

    init {
        Disposer.register(parent) {
            waiting?.cancel()
            EditorFactory.getInstance().releaseEditor(editor)
        }
    }

    /**
     * Shows the sample as [server] formats it for [file], which it resolved [settings] for, once it
     * has: until then, what was shown stays. With no server, file or settings to ask with, hidden.
     * [modality] is the settings dialog's, so the document can be written when `buff` answers.
     */
    fun update(project: Project, server: LspClient?, file: VirtualFile?, settings: BuffFormatSettings?, modality: ModalityState) {
        waiting?.cancel()
        waiting = null
        if (editor.isDisposed) return
        if (server == null || file == null || settings == null) {
            show(null, null)
            return
        }
        waiting = BuffFormatPreviewService.getInstance(project).whenFormatted(server, file, settings, modality) { show(it, settings) }
    }

    private fun show(text: String?, settings: BuffFormatSettings?) {
        if (editor.isDisposed) return
        if (text == null || settings == null) {
            component.isVisible = false
            return
        }
        editor.settings.setRightMargin(settings.lineLength ?: BUFF_DEFAULT_LINE_LENGTH)
        settings.indentWidth?.let { editor.settings.setTabSize(it) }
        // the document's own separator is `\n`; a `cr-lf` answer is the same text
        val lines = StringUtil.convertLineSeparators(text)
        if (document.text != lines) ApplicationManager.getApplication().runWriteAction { document.setText(lines) }
        component.isVisible = true
        component.revalidate()
    }

    private companion object {
        /** Narrower than the page, which the editor is stretched to. */
        const val PREFERRED_WIDTH = 300

        /** How tall the editor asks to be; the page's height is the dialog's, and it fills what is left. */
        const val PREFERRED_LINES = 10

        /** Between the page's comment and the preview. */
        const val GAP = 12
    }
}
