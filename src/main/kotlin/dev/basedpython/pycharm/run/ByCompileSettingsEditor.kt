package dev.basedpython.pycharm.run

import com.intellij.execution.configuration.EnvironmentVariablesComponent
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import dev.basedpython.pycharm.util.BasedPythonBundle
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The `by compile` configuration's editor: the files, where they go, `by compile`'s switches, and the
 * fields every `by` configuration has. No Python version, which `by compile` does not take.
 */
class ByCompileSettingsEditor(project: Project) : SettingsEditor<ByCompileConfiguration>() {
    private val filesField = JBTextField().apply { emptyText.text = BasedPythonBundle.message("compile.editor.files.empty") }
    private val outputDirField = TextFieldWithBrowseButton().apply {
        addBrowseFolderListener(project, FileChooserDescriptorFactory.singleDir().withTitle(BasedPythonBundle.message("compile.editor.outputDir.title")))
        (textField as? JBTextField)?.emptyText?.text = BasedPythonBundle.message("compile.editor.outputDir.empty")
    }
    private val verbose = JBCheckBox(BasedPythonBundle.message("compile.editor.verbose"))
    private val emitCOnly = JBCheckBox(BasedPythonBundle.message("compile.editor.emitCOnly"))
    private val noAny = JBCheckBox(BasedPythonBundle.message("compile.editor.noAny"))
    private val requireNative = JBCheckBox(BasedPythonBundle.message("compile.editor.requireNative"))
    private val annotate = JBCheckBox(BasedPythonBundle.message("compile.editor.annotate"))
    private val noVerifyInstall = JBCheckBox(BasedPythonBundle.message("compile.editor.noVerifyInstall"))
    private val licenceRecheck = JBCheckBox(BasedPythonBundle.message("compile.editor.licenceRecheck"))
    private val environmentCombo = ByEnvironmentComboBox()
    private val workingDirField = TextFieldWithBrowseButton().apply {
        addBrowseFolderListener(
            project,
            FileChooserDescriptorFactory.singleDir()
                .withTitle(BasedPythonBundle.message("run.editor.workingDir.title"))
                .withDescription(BasedPythonBundle.message("compile.editor.workingDir.description")),
        )
    }
    private val extraArgsField = JBTextField()
    private val envVarsComponent = EnvironmentVariablesComponent(project)

    private val panel: JPanel = FormBuilder.createFormBuilder()
        .addLabeledComponent(BasedPythonBundle.message("compile.editor.files"), filesField)
        .addLabeledComponent(BasedPythonBundle.message("compile.editor.outputDir"), outputDirField)
        .addComponent(verbose)
        .addComponent(emitCOnly)
        .addComponent(noAny)
        .addComponent(requireNative)
        .addComponent(annotate)
        .addComponent(noVerifyInstall)
        .addComponent(licenceRecheck)
        .addLabeledComponent(BasedPythonBundle.message("run.editor.environment"), environmentCombo)
        .addLabeledComponent(BasedPythonBundle.message("run.editor.workingDir"), workingDirField)
        .addLabeledComponent(BasedPythonBundle.message("run.editor.extraArgs"), extraArgsField)
        .addComponent(envVarsComponent)
        .panel

    override fun resetEditorFrom(s: ByCompileConfiguration) {
        val o = s.options
        filesField.text = o.files
        outputDirField.text = o.outputDir
        verbose.isSelected = o.verbose
        emitCOnly.isSelected = o.emitCOnly
        noAny.isSelected = o.noAny
        requireNative.isSelected = o.requireNative
        annotate.isSelected = o.annotate
        noVerifyInstall.isSelected = o.noVerifyInstall
        licenceRecheck.isSelected = o.licenceRecheck
        environmentCombo.kind = o.environmentKind
        workingDirField.text = o.workingDir
        extraArgsField.text = o.extraArgs
        envVarsComponent.envs = o.envVars
        envVarsComponent.isPassParentEnvs = o.passParentEnv
    }

    override fun applyEditorTo(s: ByCompileConfiguration) {
        val o = s.options
        o.files = filesField.text.trim()
        o.outputDir = outputDirField.text.trim()
        o.verbose = verbose.isSelected
        o.emitCOnly = emitCOnly.isSelected
        o.noAny = noAny.isSelected
        o.requireNative = requireNative.isSelected
        o.annotate = annotate.isSelected
        o.noVerifyInstall = noVerifyInstall.isSelected
        o.licenceRecheck = licenceRecheck.isSelected
        o.environmentKind = environmentCombo.kind
        o.workingDir = workingDirField.text.trim()
        o.extraArgs = extraArgsField.text.trim()
        o.envVars = LinkedHashMap(envVarsComponent.envs)
        o.passParentEnv = envVarsComponent.isPassParentEnvs
    }

    override fun createEditor(): JComponent = panel
}
