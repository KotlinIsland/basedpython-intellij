package dev.basedpython.pycharm.inspections.explain

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.LowPriorityAction
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.WindowManager
import com.intellij.markdown.utils.doc.DocMarkdownToHtmlConverter
import com.intellij.psi.PsiFile
import com.intellij.ui.BrowserHyperlinkListener
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.components.JBHtmlPane
import com.intellij.ui.components.JBHtmlPaneConfiguration
import com.intellij.ui.components.JBHtmlPaneStyleConfiguration
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.ui.JBUI
import dev.basedpython.pycharm.actions.ByCli
import dev.basedpython.pycharm.lang.BasedPythonLanguage
import dev.basedpython.pycharm.util.BasedPythonBundle
import org.eclipse.lsp4j.Diagnostic
import java.awt.Dimension

/**
 * *Explain rule `code`*, offered on the diagnostic that carries [code].
 *
 * The code is the one the server put on the diagnostic, so it is right for every rule either tool
 * has — `buff`'s `F401` and `by`'s `invalid-argument-type` alike — rather than whatever a pattern
 * over the message text could recognise, and each diagnostic carries its own: two editors, or two
 * diagnostics under one caret, cannot hand each other theirs.
 */
internal class ExplainRuleFix(val code: String) : IntentionAction, LowPriorityAction {

    override fun getText(): String = BasedPythonBundle.message("intention.explainRule.textWithCode", code)

    override fun getFamilyName(): String = BasedPythonBundle.message("intention.explainRule.familyName")

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = true

    override fun startInWriteAction(): Boolean = false

    override fun generatePreview(project: Project, editor: Editor, file: PsiFile): IntentionPreviewInfo =
        IntentionPreviewInfo.EMPTY

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        ExplainRule.show(project, editor, code, file?.virtualFile)
    }

    companion object {
        /** The code [diagnostic] carries, as the servers spell it, or null when it has none. */
        fun codeOf(diagnostic: Diagnostic): String? {
            val code = diagnostic.code ?: return null
            return (if (code.isLeft) code.left else code.right?.toString())?.takeIf { it.isNotBlank() }
        }

        /** The codes of the diagnostics under [offset] in [editor], nearest first as the markup lists them. */
        fun codesAt(project: Project, editor: Editor, offset: Int): List<String> {
            val markup = DocumentMarkupModel.forDocument(editor.document, project, false) ?: return emptyList()
            return markup.allHighlighters.asSequence()
                .filter { offset in it.startOffset..it.endOffset }
                .mapNotNull { HighlightInfo.fromRangeHighlighter(it) }
                .mapNotNull { info -> info.findRegisteredQuickFix { descriptor, _ -> (descriptor.action as? ExplainRuleFix)?.code } }
                .distinct()
                .toList()
        }
    }
}

/**
 * Looks a rule up off the EDT and shows what came back beside the caret, rendered as Quick
 * Documentation renders: both servers answer in markdown, a page of it with headings, examples and
 * links, which went into a balloon with only its `code` spans marked up, so the rest showed as the
 * markdown it was (`#`, fences and `[assignable to]: https://…` as text).
 */
internal object ExplainRule {

    fun show(project: Project, editor: Editor?, code: String, contextFile: VirtualFile?) {
        ProgressManager.getInstance().run(object : Task.Backgroundable(project, BasedPythonBundle.message("progress.explainingRule", code), true) {
            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                when (val explanation = ByRuleExplainer.explain(project, code, contextFile)) {
                    is ByRuleExplanationResult.Found -> {
                        val html = runReadActionBlocking { html(project, explanation.body) }
                        ApplicationManager.getApplication().invokeLater({ showPopup(project, editor, html) }, project.disposed)
                    }
                    is ByRuleExplanationResult.NotFound -> ByCli.notifyError(
                        project,
                        BasedPythonBundle.message("explainRule.noExplanationFor.title", code),
                        explanation.message,
                    )
                }
            }
        })
    }

    /**
     * [markdown] as the documentation HTML the platform's own LSP hover makes of a server's markdown,
     * its examples highlighted as basedpython; under a read lock, which highlighting them takes. Its
     * title is the server's: both open an explanation with the rule's, as `buff rule` and
     * `by explain rule` print it.
     */
    @RequiresReadLock
    fun html(project: Project, markdown: String): String = DocMarkdownToHtmlConverter.convert(project, markdown, BasedPythonLanguage)

    private fun showPopup(project: Project, editor: Editor?, html: String) {
        val pane = JBHtmlPane(JBHtmlPaneStyleConfiguration(), JBHtmlPaneConfiguration())
        pane.text = html
        pane.isEditable = false
        pane.addHyperlinkListener(BrowserHyperlinkListener.INSTANCE)
        pane.border = JBUI.Borders.empty(8, 12)
        // as wide as Quick Documentation's popup, and as tall as the text is at that width
        pane.setSize(JBUI.scale(WIDTH), Short.MAX_VALUE.toInt())
        val height = minOf(pane.preferredSize.height, JBUI.scale(MAX_HEIGHT))
        val scroll = ScrollPaneFactory.createScrollPane(pane, true)
        scroll.preferredSize = Dimension(JBUI.scale(WIDTH), height)
        val popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(scroll, pane)
            .setResizable(true)
            .setMovable(true)
            .setRequestFocus(true)
            .setCancelOnClickOutside(true)
            .createPopup()
        Disposer.register(popup, pane)
        if (editor != null && !editor.isDisposed) {
            popup.showInBestPositionFor(editor)
        } else {
            WindowManager.getInstance().getFrame(project)?.let { popup.showInCenterOf(it.rootPane) }
        }
    }

    private const val WIDTH = 600
    private const val MAX_HEIGHT = 500
}
