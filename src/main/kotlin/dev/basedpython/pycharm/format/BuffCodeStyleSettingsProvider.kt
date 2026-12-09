package dev.basedpython.pycharm.format

import com.intellij.application.options.CodeStyleAbstractConfigurable
import com.intellij.application.options.CodeStyleAbstractPanel
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.psi.codeStyle.CodeStyleConfigurable
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.psi.codeStyle.CodeStyleSettingsListener
import com.intellij.psi.codeStyle.CodeStyleSettingsProvider
import com.intellij.psi.codeStyle.LanguageCodeStyleSettingsProvider
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import dev.basedpython.pycharm.lang.BasedPythonFileType
import dev.basedpython.pycharm.lang.BasedPythonLanguage
import dev.basedpython.pycharm.lsp.ext.BuffFormatSettings
import dev.basedpython.pycharm.util.BasedPythonBundle
import java.awt.BorderLayout
import java.io.File
import java.net.URI
import javax.swing.JPanel

// ---------------------------------------------------------------------------
// CodeStyleSettingsProvider — registers the top-level "basedpython" entry
// under Editor → Code Style.
// ---------------------------------------------------------------------------

class BuffCodeStyleSettingsProvider : CodeStyleSettingsProvider() {

    override fun getLanguage() = BasedPythonLanguage

    override fun createConfigurable(
        settings: CodeStyleSettings,
        modelSettings: CodeStyleSettings,
    ): CodeStyleConfigurable =
        object : CodeStyleAbstractConfigurable(settings, modelSettings, configurableDisplayName) {
            override fun createPanel(settings: CodeStyleSettings): CodeStyleAbstractPanel =
                BuffOptionsPanel(settings)
        }

    override fun getConfigurableDisplayName(): String = "basedpython"
}

// ---------------------------------------------------------------------------
// LanguageCodeStyleSettingsProvider — required to show the language tab inside
// the generic Code Style dialog and to supply a preview snippet.
// ---------------------------------------------------------------------------

class BuffLanguageCodeStyleSettingsProvider : LanguageCodeStyleSettingsProvider() {

    override fun getLanguage() = BasedPythonLanguage

    override fun getCodeSample(settingsType: SettingsType): String = BUFF_CODE_SAMPLE

    override fun customizeDefaults(
        commonSettings: com.intellij.psi.codeStyle.CommonCodeStyleSettings,
        indentOptions: com.intellij.psi.codeStyle.CommonCodeStyleSettings.IndentOptions,
    ) {
        commonSettings.RIGHT_MARGIN = BUFF_DEFAULT_LINE_LENGTH
        // `# total = 1`, as Python writes it; see BasedPythonCommenter for why not a `"# "` prefix.
        commonSettings.LINE_COMMENT_ADD_SPACE = true
        indentOptions.INDENT_SIZE = 4
        indentOptions.TAB_SIZE = 4
        indentOptions.USE_TAB_CHARACTER = false
    }
}

/**
 * The code sample, for the platform and for the page's preview, which `buff` formats
 * ([BuffFormatPreviewService]). Written so that each of `buff`'s options shows in what it makes of
 * it: the call in `greet_all` is 91 columns, so `buff` wraps it at its default line length, 88, and
 * not at 100 or 120; the strings are in both quotes, which `double` and `single` make one and
 * `preserve` keeps; and the blocks nest four deep, so the indent's width and style show.
 */
internal val BUFF_CODE_SAMPLE = """
    |from typing import Optional
    |
    |
    |def greet(name: str, greeting: Optional[str] = None) -> str:
    |    msg = greeting or "Hello"
    |    return f"{msg}, {name}!"
    |
    |
    |class Greeter:
    |    def __init__(self, name: str, punctuation: str = '!') -> None:
    |        self.name = name
    |        self.punctuation = punctuation
    |
    |    def greet_all(self, names: list[str]) -> list[str]:
    |        greetings = []
    |        for name in names:
    |            if name:
    |                greetings.append(greet(name, greeting="Good afternoon") + self.punctuation)
    |        return greetings
    |
""".trimMargin()

/** buff's own default `line-length`: the right margin until the project's configuration is read. */
internal const val BUFF_DEFAULT_LINE_LENGTH = 88

/**
 * The basedpython page: what buff formats basedpython with, and where that is set. One panel, not
 * a tabbed one: a single "buff" tab under a "Set from…" link that offered to copy another
 * language's values onto a page that edits none of them.
 *
 * buff, like ruff, reads its options from the project's configuration files, which is what
 * `buff format` applies on the command line and in CI; there is nothing to edit here, since sending
 * the IDE's values instead would let them override the files (`configurationPreference` defaults to
 * `editorFirst`), and the IDE would format differently from everything else that runs buff. What it
 * shows is what `buff/formatSettings` resolved for the `.by` file in the editor, a value to a row —
 * line length, indent, quote style, line ending and the file they were read from — the same values
 * the editor's right margin and indent follow ([BuffCodeStyleSettingsModifier]) and the status bar
 * shows ([BuffStatusBarUiContributor]). Refreshed when they change.
 *
 * Under them, a preview: the sample as `buff` formats it for that file, `buff/formatSample`
 * ([BuffFormatPreview]). Shown only once `buff` has answered, and not at all from a `buff` without
 * the request; the sample as the plugin wrote it, or reindented or requoted here, would be the
 * plugin guessing at what buff does.
 */
private class BuffOptionsPanel(settings: CodeStyleSettings) :
    CodeStyleAbstractPanel(BasedPythonLanguage, null, settings) {

    /** Shown in the settings dialog of [project], once it is known; the listener goes with the panel. */
    private var project: Project? = null

    private val file = JBLabel()
    private val lineLength = JBLabel()
    private val indent = JBLabel()
    private val quoteStyle = JBLabel()
    private val lineEnding = JBLabel()
    private val configuration = JBLabel().apply { setCopyable(true) }

    /** Why there are no values: no `.by` file open, or buff has not answered for it yet. */
    private val missing = JBLabel()

    private val preview = BuffFormatPreview(this)

    private val valueRows = mutableListOf<Row>()
    private lateinit var missingRow: Row

    private val form = panel {
        fun value(@NlsContexts.Label label: String, component: JBLabel) {
            valueRows += row(label) { cell(component) }
        }
        value(BasedPythonBundle.message("codeStyle.buff.file"), file)
        value(BasedPythonBundle.message("codeStyle.buff.lineLength"), lineLength)
        value(BasedPythonBundle.message("codeStyle.buff.indent"), indent)
        value(BasedPythonBundle.message("codeStyle.buff.quoteStyle"), quoteStyle)
        value(BasedPythonBundle.message("codeStyle.buff.lineEnding"), lineEnding)
        value(BasedPythonBundle.message("codeStyle.buff.configuration"), configuration)
        missingRow = row { cell(missing) }
        row { comment(BasedPythonBundle.message("codeStyle.buff.fromConfiguration")) }.topGap(TopGap.MEDIUM)
    }

    private val rootPanel: JPanel = object : JPanel(BorderLayout()) {
        override fun addNotify() {
            super.addNotify()
            if (project == null) {
                // the settings dialog says whose settings these are
                project = CommonDataKeys.PROJECT.getData(DataManager.getInstance().getDataContext(this))
                    ?.takeIf { !it.isDefault && !it.isDisposed }
                project?.messageBus?.connect(this@BuffOptionsPanel)?.subscribe(
                    CodeStyleSettingsListener.TOPIC,
                    // the dialog's modality, in which the preview's document can be written
                    CodeStyleSettingsListener { ApplicationManager.getApplication().invokeLater({ showResolved() }, ModalityState.stateForComponent(this)) },
                )
            }
            showResolved()
        }
    }.apply {
        border = JBUI.Borders.empty(8, 12)
        // at the top, a row under the last: the page's height is the dialog's, not the form's
        add(form, BorderLayout.NORTH)
        // and the preview in what is left
        add(preview.component, BorderLayout.CENTER)
    }

    private fun showResolved() {
        val project = project
        val shown = project?.let { BuffResolvedSettings.fileShown(it) }
        val buff = shown?.let { BuffFormatSettingsService.getInstance(project).current(it) }
        if (buff == null) {
            missing.text = when (shown) {
                null -> BasedPythonBundle.message("codeStyle.buff.noFile")
                else -> BasedPythonBundle.message("codeStyle.buff.notYet", shown.name)
            }
        } else {
            val values = BuffResolvedSettings.values(project, buff)
            file.text = shown.name
            lineLength.text = values.lineLength
            indent.text = values.indent
            quoteStyle.text = values.quoteStyle
            lineEnding.text = values.lineEnding
            configuration.text = values.configuration
        }
        valueRows.forEach { it.visible(buff != null) }
        missingRow.visible(buff == null)
        if (project != null && !project.isDisposed) {
            val server = shown?.let { ByCleanup.findServer(project, it) }?.takeIf { it.state == LspServerState.Running }
            preview.update(project, server, shown, buff, ModalityState.stateForComponent(rootPanel))
        }
    }

    override fun getPanel(): JPanel = rootPanel

    override fun resetImpl(settings: CodeStyleSettings) = Unit

    override fun apply(settings: CodeStyleSettings) = Unit

    override fun isModified(settings: CodeStyleSettings): Boolean = false

    override fun getPreviewText(): String? = null

    override fun getRightMargin(): Int = BUFF_DEFAULT_LINE_LENGTH

    override fun createHighlighter(scheme: EditorColorsScheme): EditorHighlighter? = null

    override fun getFileType(): FileType = BasedPythonFileType.INSTANCE
}

/** How the page and the status bar put the values `buff` resolved. */
internal object BuffResolvedSettings {

    /** The `.by` file the page describes: the one in the selected editor, or else any open one. */
    fun fileShown(project: Project): VirtualFile? {
        val editors = FileEditorManager.getInstance(project)
        return (editors.selectedFiles.asSequence() + editors.openFiles.asSequence())
            .firstOrNull { it.fileType == BasedPythonFileType.INSTANCE }
    }

    /** Each value as the page shows it, spelled as the configuration spells it. */
    data class Values(
        val lineLength: String,
        val indent: String,
        val quoteStyle: String,
        val lineEnding: String,
        val configuration: String,
    )

    fun values(project: Project, buff: BuffFormatSettings): Values {
        val unknown = BasedPythonBundle.message("codeStyle.buff.unknown")
        return Values(
            lineLength = buff.lineLength?.toString() ?: unknown,
            indent = indent(buff) ?: unknown,
            quoteStyle = buff.quoteStyle ?: unknown,
            lineEnding = buff.lineEnding ?: unknown,
            configuration = configurationPath(project, buff) ?: BasedPythonBundle.message("codeStyle.buff.defaults"),
        )
    }

    private fun indent(buff: BuffFormatSettings): String? {
        val width = buff.indentWidth ?: return null
        return when (buff.indentStyle) {
            "tab" -> BasedPythonBundle.message("codeStyle.buff.indent.tab", width)
            else -> BasedPythonBundle.message("codeStyle.buff.indent.space", width)
        }
    }

    /**
     * The configuration file [buff] was read from, relative to the project's directory when it is
     * in it, or null when no file sets the options. A path, not a file lookup, so the status bar can
     * ask it without the project model.
     */
    fun configurationPath(project: Project, buff: BuffFormatSettings): String? {
        val uri = buff.configurationFile ?: return null
        val path = runCatching { File(URI(uri)).path }.getOrNull() ?: return uri
        // the project's own path is system-independent; compared as one, a file in it is shown from it
        val independent = path.replace(File.separatorChar, '/')
        val base = project.basePath?.trimEnd('/')?.plus('/') ?: return path
        return if (independent.startsWith(base)) independent.removePrefix(base) else path
    }
}
