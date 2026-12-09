package dev.basedpython.pycharm.format

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.CodeStyleSettingsProvider
import com.intellij.psi.codeStyle.CommonCodeStyleSettings.IndentOptions
import com.intellij.psi.codeStyle.IndentStatusBarUIContributor
import com.intellij.psi.codeStyle.modifier.CodeStyleStatusBarUIContributor
import com.intellij.ui.JBColor
import com.intellij.util.IconUtil
import com.intellij.util.ui.JBUI
import dev.basedpython.pycharm.BasedPythonIcons
import dev.basedpython.pycharm.lsp.ext.BuffFormatSettings
import dev.basedpython.pycharm.util.BasedPythonBundle
import java.util.function.Predicate
import javax.swing.Icon

/**
 * The status bar's code style entry for a `.by` file whose indent `buff` set
 * ([BuffCodeStyleSettingsModifier]): the indent, as for any file, with the basedpython icon to say
 * where it came from (drawn in the status bar's colour), a tooltip naming the configuration file and line length, and a popup that opens
 * that file or the basedpython code style page. It is the per-file view of what the page shows, as
 * EditorConfig's entry is for `.editorconfig`.
 *
 * Everything is read once, when the widget asks for the entry inside its background read action:
 * [indent] from the code style the editor uses, [buff] from what `buff` last said, and [configuration]
 * from the file it named. The entry itself only formats them, so the widget's painting asks nothing.
 */
internal class BuffStatusBarUiContributor(
    private val indent: IndentOptions,
    private val buff: BuffFormatSettings,
    private val configurationPath: String?,
    private val configuration: VirtualFile?,
) : CodeStyleStatusBarUIContributor {

    override fun getStatusText(psiFile: PsiFile): String = IndentStatusBarUIContributor.getIndentInfo(indent)

    override fun getTooltip(): String = IndentStatusBarUIContributor.createTooltip(
        IndentStatusBarUIContributor.getIndentInfo(indent),
        BasedPythonBundle.message(
            "statusBar.buff.hint",
            configurationPath ?: BasedPythonBundle.message("statusBar.buff.defaults"),
            buff.lineLength?.toString() ?: BasedPythonBundle.message("codeStyle.buff.unknown"),
        ),
    )

    /**
     * The logo in the status bar's own text colour, as the platform's Language Services entry draws
     * `by`'s beside it (`LanguageServiceWidget.getStatusBarFriendlyIcon`): in colour it was the one
     * loud glyph in a grey row. Brighter in a light theme, where the platform finds it too noisy.
     */
    override fun getIcon(): Icon {
        val foreground = JBUI.CurrentTheme.StatusBar.Widget.FOREGROUND
        return IconUtil.colorize(BasedPythonIcons.Logo, if (JBColor.isBright()) foreground.brighter() else foreground)
    }

    override fun getActionGroupTitle(): String = BasedPythonBundle.message("statusBar.buff.title")

    override fun areActionsAvailable(file: VirtualFile): Boolean = true

    override fun getActions(file: PsiFile): Array<AnAction> =
        listOfNotNull(configuration?.let { OpenConfiguration(it) }, OpenCodeStyleSettings()).toTypedArray()

    override fun createDisableAction(project: Project): AnAction? = null

    /** Opens the file buff read the options from. */
    private class OpenConfiguration(private val file: VirtualFile) :
        DumbAwareAction(BasedPythonBundle.message("statusBar.buff.open", file.name)) {

        override fun getActionUpdateThread() = ActionUpdateThread.BGT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = e.project != null && file.isValid
        }

        override fun actionPerformed(e: AnActionEvent) {
            val project = e.project ?: return
            if (file.isValid) OpenFileDescriptor(project, file).navigate(true)
        }
    }

    /** Opens *Editor | Code Style | basedpython*, where every value is listed. */
    private class OpenCodeStyleSettings : DumbAwareAction(BasedPythonBundle.messagePointer("statusBar.buff.settings")) {

        override fun getActionUpdateThread() = ActionUpdateThread.BGT

        override fun actionPerformed(e: AnActionEvent) {
            val id = CodeStyleSettingsProvider.EXTENSION_POINT_NAME.findExtension(BuffCodeStyleSettingsProvider::class.java)
                ?.configurableId ?: return
            ShowSettingsUtil.getInstance().showSettingsDialog(e.project, Predicate { (it as? SearchableConfigurable)?.id == id }, null)
        }
    }
}
