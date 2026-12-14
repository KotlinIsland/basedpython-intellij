package dev.basedpython.pycharm.editor.scope

import com.intellij.codeInsight.hints.ChangeListener
import com.intellij.codeInsight.hints.ImmediateConfigurable
import com.intellij.codeInsight.hints.InlayHintsCollector
import com.intellij.codeInsight.hints.InlayHintsProvider
import com.intellij.codeInsight.hints.InlayHintsSettings
import com.intellij.codeInsight.hints.InlayHintsSink
import com.intellij.codeInsight.hints.NoSettings
import com.intellij.codeInsight.hints.SettingsKey
import com.intellij.codeInsight.hints.presentation.BasePresentation
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.system.OS
import dev.basedpython.pycharm.lang.BasedPythonFile
import dev.basedpython.pycharm.lang.BasedPythonLanguage
import dev.basedpython.pycharm.lsp.inlay.ByHintMenu
import dev.basedpython.pycharm.lsp.inlay.ByInlayRefresh
import dev.basedpython.pycharm.lsp.outline.ByOutlines
import dev.basedpython.pycharm.settings.ui.ByInlayHintsConfigurable
import dev.basedpython.pycharm.util.BasedPythonBundle
import java.awt.Cursor
import java.awt.Graphics2D
import java.awt.Point
import java.awt.event.MouseEvent
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * A dimmed line after each scope of a `.by` file echoing the header that opened it, at the header's
 * indentation — `╰ for x in [1, 2]` under the loop's last line — so that the end of a block deep in
 * a function says which block it ends. A click on it goes to the header.
 *
 * The scopes are `by`'s, read off its outline of the text on screen ([ByOutlines], [ByScopeEnds]):
 * nothing here reads the source's structure for itself. Each echo is a block inlay, a line of the
 * editor's own and none of the document's, through the platform's inlay pass, which adds, keeps and
 * removes them as the outline changes and takes them out when the plugin unloads. On by default, and
 * switched off from a right click on one ([ByScopeEndMenu]), from *Settings | basedpython | Inlay
 * Hints*, or as *Other | basedpython | Scope ends* under *Settings | Editor | Inlay Hints*, all one
 * switch, the platform's own for this provider ([ByScopeEndHints]).
 *
 * Not in a diff or merge editor, whose sides are lined up line for line: a line of one side's own
 * would push its side out of step with the other.
 *
 * TODO: have `by` send scope ends as a hint kind of its own, from the outline it already has, so that
 *  they are listed in its catalog and get the mode switch, push key, preview and menu every other
 *  kind has, and this provider, its menu and its switch go; it is drawn here, apart from `by`'s
 *  hints, only because it was written before the catalog was.
 */
class ByScopeEndInlayProvider : InlayHintsProvider<NoSettings>, DumbAware {

    override val key: SettingsKey<NoSettings> = ByScopeEndHints.KEY

    override val name: String = BasedPythonBundle.message("inlay.scope.ends.name")

    override val description: String = BasedPythonBundle.message("inlay.scope.ends.description")

    override val previewText: String? = null

    override fun createSettings(): NoSettings = NoSettings()

    override fun createConfigurable(settings: NoSettings): ImmediateConfigurable =
        object : ImmediateConfigurable {
            override fun createComponent(listener: ChangeListener): JComponent = JPanel()
        }

    override fun getCollectorFor(file: PsiFile, editor: Editor, settings: NoSettings, sink: InlayHintsSink): InlayHintsCollector? {
        if (file !is BasedPythonFile) return null
        if (editor.editorKind == EditorKind.DIFF) return null
        return Collector()
    }

    /**
     * The whole file's echoes from one outline, once per pass: the pass calls [collect] for every
     * element of a file whose PSI is a leaf per token, on several threads at once, so the first call
     * claims the work and the rest return.
     */
    private class Collector : InlayHintsCollector {
        private val done = AtomicBoolean(false)

        override fun collect(element: PsiElement, editor: Editor, sink: InlayHintsSink): Boolean {
            if (!done.compareAndSet(false, true)) return false
            val file = element.containingFile as? BasedPythonFile ?: return false
            val document = editor.document
            val outline = ByOutlines.getInstance(file.project).forFile(file) ?: return false
            if (outline.stamp != document.modificationStamp) return false
            val text = document.immutableCharSequence
            val project = file.project
            for (end in ByScopeEnds.of(outline, text)) {
                val lineStart = document.getLineStartOffset(document.getLineNumber(end.header))
                val column = EditorUtil.calcColumnNumber(editor, text, lineStart, end.header)
                val goTo = { goTo(editor, end.header, outline.stamp) }
                val echo = ByScopeEndPresentation(editor, "$ECHO ${end.text}", column, goTo, ByScopeEndMenu(project, end.text, goTo))
                // below the scope's last line; of the scopes ending there, the innermost first
                sink.addBlockElement(end.end, true, false, -end.depth, echo)
            }
            return false
        }

        /** The header [offset] names, if the document is still the text it was read off. */
        private fun goTo(editor: Editor, offset: Int, stamp: Long) {
            if (editor.isDisposed || editor.document.modificationStamp != stamp) return
            editor.caretModel.moveToOffset(offset)
            editor.scrollingModel.scrollToCaret(ScrollType.MAKE_VISIBLE)
        }
    }

    private companion object {
        const val ECHO = "╰"
    }
}

/**
 * The one switch for scope ends: the platform's own for [ByScopeEndInlayProvider], kept in
 * [InlayHintsSettings], so that the right click's *Hide Scope Ends*, *Settings | basedpython | Inlay
 * Hints* and *Settings | Editor | Inlay Hints* cannot disagree.
 */
object ByScopeEndHints {

    val KEY: SettingsKey<NoSettings> = SettingsKey("basedpython.scope.ends")

    fun isEnabled(): Boolean = InlayHintsSettings.instance().hintsEnabled(KEY, BasedPythonLanguage)

    /**
     * Switches scope ends on or off for every project, and has each open one's editors draw their
     * hints again at once, since the inlay pass sits out a restart of the daemon when no PSI has changed.
     */
    @RequiresEdt
    fun setEnabled(enabled: Boolean) {
        if (enabled == isEnabled()) return
        InlayHintsSettings.instance().changeHintTypeStatus(KEY, BasedPythonLanguage, enabled)
        for (project in ProjectManager.getInstance().openProjects) {
            if (!project.isDisposed) ByInlayRefresh.getInstance(project).redraw()
        }
    }
}

/**
 * What a right click on a scope end offers, as [ByHintMenu] does for `by`'s hints: going to the
 * header, which a click does too, hiding scope ends, and the settings page they are listed on.
 */
internal class ByScopeEndMenu(
    private val project: Project,
    /** The header the scope end names, as it is drawn. */
    private val header: String,
    private val goTo: () -> Unit,
    /** Puts the menu on screen; a test replaces it, there being no screen. */
    private val display: (DefaultActionGroup, MouseEvent) -> Unit = { group, event -> ByHintMenu.popUp(group, event) },
) {

    /** Opens the menu where [event] happened. EDT. */
    fun show(event: MouseEvent) = display(group(), event)

    internal fun group(): DefaultActionGroup = DefaultActionGroup().apply {
        add(action(BasedPythonBundle.message("inlay.scope.ends.goTo", header)) { goTo() })
        add(Separator.create(BasedPythonBundle.message("inlay.scope.ends.name")))
        add(action(BasedPythonBundle.message("inlay.scope.ends.hide")) { ByScopeEndHints.setEnabled(false) })
        add(Separator.create())
        add(action(BasedPythonBundle.message("inlay.scope.ends.settings")) { ByInlayHintsConfigurable.show(project, null) })
    }

    private fun action(text: String, run: () -> Unit): AnAction = object : DumbAwareAction(text) {
        override fun actionPerformed(e: AnActionEvent) = run()
    }
}

/**
 * One echo: [text] in the editor's own font and size, in the colour of inlay text without a
 * background, starting [column] columns in, so it lines up under the header it names.
 *
 * A click goes to the header ([goTo]) and a right click opens [menu]. On the click, not the popup
 * trigger: of a block inlay drawn through the platform's inlay pass, the editor passes a presentation
 * its clicks and moves but no press or release (`BlockInlayRenderer` hands them to a list of rows that
 * forwards neither), and itself opens an empty context menu for it (`LinearOrderInlayRenderer`'s
 * `DummyActionGroup`) — as the platform's own `MenuOnClickPresentation` does.
 */
internal class ByScopeEndPresentation(
    private val editor: Editor,
    private val text: String,
    private val column: Int,
    private val goTo: () -> Unit,
    private val menu: ByScopeEndMenu,
) : BasePresentation() {

    private val metrics get() = editor.contentComponent.getFontMetrics(editor.colorsScheme.getFont(EditorFontType.PLAIN))

    private val indent: Int get() = column * EditorUtil.getPlainSpaceWidth(editor)

    override val width: Int
        get() = indent + metrics.stringWidth(text)

    override val height: Int
        get() = editor.lineHeight

    override fun paint(g: Graphics2D, attributes: TextAttributes) {
        val metrics = metrics
        val colour = editor.colorsScheme.getAttributes(DefaultLanguageHighlighterColors.INLAY_TEXT_WITHOUT_BACKGROUND)?.foregroundColor
            ?: editor.colorsScheme.defaultForeground
        g.font = metrics.font
        g.color = colour
        g.drawString(text, indent, (editor.lineHeight - (metrics.ascent + metrics.descent)) / 2 + metrics.ascent)
    }

    override fun mouseClicked(event: MouseEvent, translated: Point) {
        val left = SwingUtilities.isLeftMouseButton(event)
        val right = SwingUtilities.isRightMouseButton(event)
        when {
            // Ctrl+click is a right click on macOS
            right && !left || left && OS.CURRENT == OS.macOS && event.isControlDown -> {
                event.consume()
                menu.show(event)
            }
            left && !right -> {
                event.consume()
                goTo()
            }
        }
    }

    override fun mouseMoved(event: MouseEvent, translated: Point) {
        (editor as? EditorEx)?.setCustomCursor(CURSOR_REQUESTOR, Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))
    }

    override fun mouseExited() {
        (editor as? EditorEx)?.setCustomCursor(CURSOR_REQUESTOR, null)
    }

    override fun toString(): String = text

    private companion object {
        // a string rather than this object, which the editor would keep, and with it the plugin, after an unload
        const val CURSOR_REQUESTOR = "basedpython.scope.end"
    }
}
