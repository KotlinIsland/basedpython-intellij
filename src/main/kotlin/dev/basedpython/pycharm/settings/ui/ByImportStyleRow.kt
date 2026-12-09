package dev.basedpython.pycharm.settings.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import dev.basedpython.pycharm.lsp.reload.BasedPythonLspReloader
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.settings.ByImportStyle
import dev.basedpython.pycharm.util.BasedPythonBundle

/**
 * The row that sets how an auto-import brings in a name ([ByImportStyle]), on two pages: basedpython's
 * own, in its Imports group, and *Editor | General | Auto Import*, where Python keeps its own choice
 * of the same thing.
 *
 * Both rows write the one project setting, so each writes only when it was itself changed. A combo box
 * bound the usual way writes whenever what it shows differs from what is stored, and the Settings
 * dialog applies every page it built that reports a change: a change made on one page would be undone
 * by the other writing back the value it showed when it was opened.
 *
 * `by` reads the style once, at start, so a change restarts the project's servers.
 */
internal fun Panel.importStyleRow(project: Project): Row {
    val settings = BasedPythonSettings.getInstance(project)
    return row(BasedPythonBundle.message("settings.importStyle")) {
        var loaded = settings.importStyle
        val shown = ComboBox(ByImportStyle.entries.toTypedArray()).apply {
            renderer = textListCellRenderer("") { it.display }
            selectedItem = loaded
        }
        cell(shown)
            .onReset {
                loaded = settings.importStyle
                shown.selectedItem = loaded
            }
            .onIsModified { shown.selectedItem != loaded }
            .onApply {
                val chosen = shown.selectedItem as? ByImportStyle ?: return@onApply
                if (chosen == loaded) return@onApply
                loaded = chosen
                if (chosen == settings.importStyle) return@onApply
                settings.importStyle = chosen
                BasedPythonLspReloader.getInstance(project).onSettingsChanged()
            }
            .comment(BasedPythonBundle.message("settings.importStyle.comment"), maxLineLength = MAX_LINE_LENGTH_WORD_WRAP)
    }
}
