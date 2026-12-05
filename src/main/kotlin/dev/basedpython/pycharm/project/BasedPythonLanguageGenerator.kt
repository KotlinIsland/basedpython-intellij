package dev.basedpython.pycharm.project

import com.intellij.ide.util.projectWizard.WizardContext
import com.intellij.ide.wizard.AbstractNewProjectWizardStep
import com.intellij.ide.wizard.GitNewProjectWizardData.Companion.gitData
import com.intellij.ide.wizard.NewProjectWizardStep
import com.intellij.ide.wizard.language.LanguageGeneratorNewProjectWizard
import com.intellij.ide.wizard.runAfterOpened
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.module.GeneralModuleType
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.bindSelected
import dev.basedpython.pycharm.BasedPythonIcons
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.util.BasedPythonBundle
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.Icon

/**
 * basedpython in the New Project wizard's list of languages, beside Java and Kotlin, in IntelliJ
 * IDEA. PyCharm's New Project dialog does not read this extension point; there it is
 * [dev.basedpython.pycharm.project.python.BasedPythonPyCharmGenerator].
 *
 * The platform puts the steps every language shares in front of [createStep]'s — the project's name
 * and location, and Git — so what is left is [BasedPythonScaffoldStep], which has `by init` write the
 * project ([ByProjectInit]).
 *
 * Only for a new project: `by init` writes a project, its `pyproject.toml` at the project's root.
 */
class BasedPythonLanguageGenerator : LanguageGeneratorNewProjectWizard {

    override val name: String = "basedpython"

    override val icon: Icon = BasedPythonIcons.Logo

    override fun isEnabled(context: WizardContext): Boolean = context.isCreatingNewProject

    override fun createStep(parent: NewProjectWizardStep): NewProjectWizardStep = BasedPythonScaffoldStep(parent)
}

/**
 * Writes the new project, as `by init` writes it ([ByProjectInit]), and a module holding it.
 *
 * The module because IntelliJ IDEA's wizard makes none — each generator makes its own, as its own
 * *Empty Project* does — and without one the project has no content: nothing in the Project view
 * and no file the language server is started for. A project that has a module already, as one
 * opened from a directory does, is left with the one it has.
 */
internal class BasedPythonScaffoldStep(parent: NewProjectWizardStep) : AbstractNewProjectWizardStep(parent) {

    /**
     * Whether git merges the project with `by merge-driver`, asked where the platform's *Create Git
     * repository* is. Only remembered here: the repository is created after the project opens, and
     * the integration is `by`'s to set up (`by/gitMergeIntegration`, naming the `by` the project's
     * server runs), so [dev.basedpython.pycharm.vcs.ByGitMergeOffers] sets it up once both exist.
     */
    private val gitMerge = propertyGraph.property(true)

    /** Which project to write: an application, a library, or a django project ([ByDjangoScaffold]). */
    private val template = propertyGraph.property(ByProjectInit.Template.APPLICATION)

    override fun setupUI(builder: Panel) {
        with(builder) {
            row(BasedPythonBundle.message("wizard.template")) {
                segmentedButton(ByProjectInit.Template.entries) { text = BasedPythonBundle.message(it.key) }
                    .bind(template)
            }
        }
        if (gitData == null) return
        with(builder) {
            row("") {
                checkBox(BasedPythonBundle.message("wizard.gitMerge"))
                    .bindSelected(gitMerge)
                    .comment(BasedPythonBundle.message("wizard.gitMerge.comment"), maxLineLength = MAX_LINE_LENGTH_WORD_WRAP)
            }
        }
    }

    override fun setupProject(project: Project) {
        if (gitData?.git == true && gitMerge.get()) BasedPythonSettings.getInstance(project).enableGitMergeIntegration = true
        val basePath = project.basePath ?: return
        val outcome = ByProjectInit.create(project, Path.of(basePath), project.name, template.get())
        ByProjectInit.report(project, outcome)
        val baseDir = LocalFileSystem.getInstance().refreshAndFindFileByPath(basePath) ?: return
        VfsUtil.markDirtyAndRefresh(false, true, true, baseDir)
        WriteAction.runAndWait<Throwable> {
            if (ModuleManager.getInstance(project).modules.isEmpty()) {
                val module = ModuleManager.getInstance(project)
                    .newModule(baseDir.toNioPath().resolve("${project.name}.iml"), GeneralModuleType.TYPE_ID)
                ModuleRootModificationUtil.addContentRoot(module, baseDir)
            }
        }
        val entryPoint = (outcome as? ByProjectInit.Outcome.Created)?.entryPoint ?: return
        // once the project's frame is there to open it in, as the platform's own generators open their
        // sample. The platform calls this both after the project opens and from the builder's post-commit,
        // on the EDT or a pooled thread, and passes the project it went to, another one where the new one
        // is attached to a workspace: opened once, in that project, its file looked up off the EDT
        val opened = AtomicBoolean()
        runAfterOpened(project) { target ->
            ApplicationManager.getApplication().executeOnPooledThread {
                val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(entryPoint) ?: return@executeOnPooledThread
                ApplicationManager.getApplication().invokeLater({
                    if (opened.compareAndSet(false, true)) OpenFileDescriptor(target, file).navigate(true)
                }, target.disposed)
            }
        }
    }
}
