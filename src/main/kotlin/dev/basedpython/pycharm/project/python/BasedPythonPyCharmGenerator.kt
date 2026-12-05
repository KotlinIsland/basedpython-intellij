package dev.basedpython.pycharm.project.python

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP
import com.intellij.ui.dsl.builder.MutableProperty
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.bindSelected
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.newProjectWizard.PyV3BaseProjectSettings
import com.jetbrains.python.newProjectWizard.PyV3ProjectBaseGenerator
import com.jetbrains.python.newProjectWizard.PyV3ProjectTypeSpecificSettings
import com.jetbrains.python.newProjectWizard.PyV3ProjectTypeSpecificUI
import dev.basedpython.pycharm.BasedPythonIcons
import dev.basedpython.pycharm.lsp.BasedPythonNotifications
import dev.basedpython.pycharm.project.ByProjectInit
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.util.BasedPythonBundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import javax.swing.Icon

/**
 * basedpython in PyCharm's New Project dialog, in its Python group beside *Pure Python*, with the
 * interpreter choice every Python project there gets.
 *
 * PyCharm's dialog lists `directoryProjectGenerator`s and not IntelliJ IDEA's
 * `newProjectWizard.languageGenerator`s, which is what
 * [dev.basedpython.pycharm.project.BasedPythonLanguageGenerator] is; and it puts a generator in its
 * Python group, with the interpreter settings, only when it is a [PyV3ProjectBaseGenerator]
 * (`PyV3NewProjectStepAction`), so this is one. IntelliJ IDEA's New Project wizard reads no
 * `directoryProjectGenerator`, so this does not show basedpython there twice.
 *
 * `by init` writes the project ([ByProjectInit]) before the interpreter is made, so the tool making
 * it finds the project's `pyproject.toml`: uv syncs it, installing the project, instead of running
 * `uv init`, which would write a project of its own over which `by init` refuses to write. The
 * python version is `by init`'s: the dialog's choice of interpreter is not known to a generator
 * before the interpreter is made.
 */
class BasedPythonPyCharmGenerator private constructor(
    private val typeSpecific: BasedPythonPyCharmSettings,
) : PyV3ProjectBaseGenerator<BasedPythonPyCharmSettings>(
    typeSpecificSettings = typeSpecific,
    typeSpecificUI = BasedPythonPyCharmUI,
    _newProjectName = "basedpythonProject",
) {
    @Suppress("unused") // the one the platform creates the extension through, reflectively
    constructor() : this(BasedPythonPyCharmSettings())

    override fun getName(): String = "basedpython"

    override fun getLogo(): Icon = BasedPythonIcons.Logo

    override fun getDescription(): String = BasedPythonBundle.message("wizard.pycharm.description")

    override fun generateProject(project: Project, baseDir: VirtualFile, settings: PyV3BaseProjectSettings, module: Module) {
        // To disk, not through the VFS: the dialog calls this where a write action is refused, and
        // the base generator refreshes baseDir once the interpreter exists.
        val outcome = ByProjectInit.create(project, baseDir.toNioPath(), project.name, typeSpecific.template)
        typeSpecific.entryPoint = (outcome as? ByProjectInit.Outcome.Created)?.entryPoint
        ByProjectInit.report(project, outcome)
        if (settings.createGitRepository && typeSpecific.gitMerge) {
            BasedPythonSettings.getInstance(project).enableGitMergeIntegration = true
        }
        super.generateProject(project, baseDir, settings, module)
    }
}

/**
 * What the dialog asks of a basedpython project beyond what it asks of any Python one, and what is
 * done with the answer once the interpreter exists: the project itself is already written, see
 * [BasedPythonPyCharmGenerator.generateProject], so this only opens the file `by init` wrote to start
 * from.
 */
class BasedPythonPyCharmSettings(
    /** See `wizard.gitMerge`; only when the dialog also creates a Git repository. */
    var gitMerge: Boolean = true,
) : PyV3ProjectTypeSpecificSettings {

    /** Which project `by init` writes. */
    internal var template: ByProjectInit.Template = ByProjectInit.Template.APPLICATION

    /** The file to open once the interpreter exists, as [BasedPythonPyCharmGenerator.generateProject] found it. */
    internal var entryPoint: Path? = null

    override suspend fun generateProject(module: Module, baseDir: VirtualFile, sdk: Sdk): PyResult<Unit> {
        val entryPoint = entryPoint ?: return PyResult.success(Unit)
        warnOfOlderPython(module.project, baseDir.toNioPath(), sdk)
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(entryPoint)?.let { main ->
            withContext(Dispatchers.EDT) {
                if (main.isValid && !module.project.isDisposed) OpenFileDescriptor(module.project, main).navigate(true)
            }
        }
        return PyResult.success(Unit)
    }

    /**
     * Says so where the interpreter the dialog made is older than the python `by init` wrote the
     * project for, its `.python-version`: the dialog's choice of python is not known before the
     * interpreter is made, and with an older one uv refuses to sync the project into it, which the
     * dialog itself reports nowhere (measured in PY-263.8311.194: Python 3.13 chosen for a project
     * `by init` wrote for 3.14 left an empty `.venv` and only a line in the log).
     */
    private fun warnOfOlderPython(project: Project, root: Path, sdk: Sdk) {
        val (interpreter, pinned) = ByProjectInit.olderPython(root, sdk.versionString ?: return) ?: return
        NotificationGroupManager.getInstance()
            .getNotificationGroup(BasedPythonNotifications.GROUP_ID)
            .createNotification(
                BasedPythonBundle.message("wizard.olderPython.title"),
                BasedPythonBundle.message("wizard.olderPython.content", interpreter, pinned),
                NotificationType.WARNING,
            )
            .notify(project)
    }
}

/**
 * Which project to write, and the git merge driver under the dialog's *Create Git repository*, as
 * IntelliJ IDEA's wizard offers them.
 */
internal object BasedPythonPyCharmUI : PyV3ProjectTypeSpecificUI<BasedPythonPyCharmSettings> {
    override fun configureUpperPanel(settings: BasedPythonPyCharmSettings, checkBoxRow: Row, belowCheckBoxes: Panel) {
        with(belowCheckBoxes) {
            row(BasedPythonBundle.message("wizard.template")) {
                segmentedButton(ByProjectInit.Template.entries) { text = BasedPythonBundle.message(it.key) }
                    .bind(MutableProperty({ settings.template }) { picked -> if (picked != null) settings.template = picked })
            }
            row {
                checkBox(BasedPythonBundle.message("wizard.gitMerge"))
                    .bindSelected(settings::gitMerge)
                    .comment(BasedPythonBundle.message("wizard.gitMerge.comment"), maxLineLength = MAX_LINE_LENGTH_WORD_WRAP)
            }
        }
    }
}
