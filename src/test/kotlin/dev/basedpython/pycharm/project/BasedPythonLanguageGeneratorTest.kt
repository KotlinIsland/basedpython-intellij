package dev.basedpython.pycharm.project

import com.intellij.ide.util.projectWizard.WizardContext
import com.intellij.ide.wizard.RootNewProjectWizardStep
import com.intellij.ide.wizard.language.LanguageGeneratorNewProjectWizard
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.env.ByEnvironmentKind
import dev.basedpython.pycharm.env.ByLaunch
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * basedpython in the New Project wizard's list of languages, having `by init` write the project.
 *
 * The `by` here is a script standing in for it, which says what it was run with and writes what
 * `by init` 0.0.5 writes; that the real one writes a project the tools accept is
 * [BasedPythonProjectScaffoldLiveTest]'s.
 */
@TestFixtures
@DisabledOnOs(OS.WINDOWS, disabledReason = "the stand-in by is a shell script")
class BasedPythonLanguageGeneratorTest {

    private val fixture by codeInsightFixture()

    private val disposable = Disposer.newDisposable()

    @TempDir
    lateinit var dir: Path

    /** What `by init --lib --name my-site` 0.0.5 writes as the `pyproject.toml`. */
    private val libraryPyproject = """
        [build-system]
        requires = ["basedpython>=0.0.5"]
        build-backend = "basedpython.build"

        [project]
        name = "my-site"
        version = "0.1.0"
        description = ""
        readme = "README.md"
        requires-python = ">=3.15"
        dependencies = []
    """.trimIndent() + "\n"

    @AfterEach
    fun cleanUp() = onEdt {
        Disposer.dispose(disposable)
        FileEditorManager.getInstance(fixture.project).let { editors -> editors.openFiles.forEach(editors::closeFile) }
        BasedPythonSettings.getInstance(fixture.project).byPath = null
        WriteAction.runAndWait<RuntimeException> {
            for (path in listOf("src", "pyproject.toml", ".python-version", "README.md")) {
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(fixture.project.basePath!!, path))?.delete(this)
            }
        }
    }

    private val generator: LanguageGeneratorNewProjectWizard
        get() = ExtensionPointName<LanguageGeneratorNewProjectWizard>("com.intellij.newProjectWizard.languageGenerator")
            .extensionList.single { it is BasedPythonLanguageGenerator }

    /** A `by` that writes its arguments and directory beside itself, then runs [body] in that directory. */
    private fun standIn(body: String): Path {
        val by = dir.resolve("bin/by")
        Files.createDirectories(by.parent)
        Files.writeString(by, "#!/bin/sh\nprintf '%s\\n' \"\$@\" > '${dir.resolve("args")}'\npwd > '${dir.resolve("cwd")}'\n$body\n")
        by.toFile().setExecutable(true)
        return by
    }

    /** `by init`'s files for an application named `my-site`, as 0.0.5 writes them. */
    private val writesApplication = """
        mkdir -p src/my_site
        printf 'def main():\n    print("hello from basedpython")\n' > src/my_site/main.by
        printf '[project]\nname = "my-site"\n' > pyproject.toml
    """.trimIndent()

    private fun launch(by: Path) = ByLaunch(by, emptyList(), emptyMap(), null, ByEnvironmentKind.PATH)

    private fun notifications(): List<Notification> = mutableListOf<Notification>().also { seen ->
        fixture.project.messageBus.connect(disposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                seen += notification
            }
        })
    }

    @Test
    fun `it is one of the wizard's languages, for a new project only`() = onEdt {
        assertEquals("basedpython", generator.name)
        assertTrue(generator.isEnabled(WizardContext(null, disposable)))
        // New Module, in a project that exists: by init writes a project.
        assertFalse(generator.isEnabled(WizardContext(fixture.project, disposable)))
    }

    @Test
    fun `its step has by init write an application in the project's directory, and keeps the module the project has`() = onEdt {
        val project = fixture.project
        BasedPythonSettings.getInstance(project).byPath = standIn(writesApplication).toString()
        val modules = ModuleManager.getInstance(project).modules.toList()

        generator.createStep(RootNewProjectWizardStep(WizardContext(null, disposable))).setupProject(project)

        val base = Path.of(project.basePath!!).toRealPath()
        assertEquals(
            listOf("init", "--name", project.name, "--app", "--no-git-merge", "--no-sync", project.basePath),
            Files.readAllLines(dir.resolve("args")),
        )
        assertEquals(base, Path.of(Files.readString(dir.resolve("cwd")).trim()).toRealPath())
        assertTrue(Files.isRegularFile(base.resolve("src/my_site/main.by")))
        assertEquals(modules, ModuleManager.getInstance(project).modules.toList())
        // looked up on a pooled thread, then opened on the EDT: suspending hands the EDT to it
        withTimeout(10.seconds) {
            while (FileEditorManager.getInstance(project).openFiles.isEmpty()) delay(10.milliseconds)
        }
        assertEquals(
            listOf(base.resolve("src/my_site/main.by")),
            FileEditorManager.getInstance(project).openFiles.map { it.toNioPath().toRealPath() },
        )
    }

    @Test
    fun `by init refusing is said, in by's words`() = onEdt {
        val project = fixture.project
        val pyproject = Path.of(project.basePath!!, "pyproject.toml")
        Files.writeString(pyproject, "[project]\nname = \"mine\"\n")
        BasedPythonSettings.getInstance(project).byPath =
            standIn("echo \"\\`$pyproject\\` already exists\" >&2; exit 1").toString()
        val seen = notifications()

        generator.createStep(RootNewProjectWizardStep(WizardContext(null, disposable))).setupProject(project)

        assertEquals("[project]\nname = \"mine\"\n", Files.readString(pyproject))
        val said = seen.single { it.title == "by init could not write the project" }
        assertTrue("$pyproject` already exists" in said.content, said.content)
    }

    @Test
    fun `by init is run with no VIRTUAL_ENV, neither by's own nor the IDE's, as a new project has no environment`() {
        val root = Files.createDirectories(dir.resolve("app"))
        val by = standIn("printf '%s' \"\${VIRTUAL_ENV-none}\" > '${dir.resolve("venv")}'")
        val activated = ByLaunch(by, emptyList(), mapOf("VIRTUAL_ENV" to dir.resolve("venv-of-by").toString()), null, ByEnvironmentKind.PATH)

        ByProjectInit.create(activated, root, "my-site", ByProjectInit.Template.APPLICATION)

        assertEquals("none", Files.readString(dir.resolve("venv")))
    }

    @Test
    fun `an interpreter older than the python by init pinned is told apart from one that is not`() {
        val root = Files.createDirectories(dir.resolve("app"))
        assertNull(ByProjectInit.olderPython(root, "Python 3.13.18"))
        Files.writeString(root.resolve(".python-version"), "3.14\n")
        assertEquals("3.13" to "3.14", ByProjectInit.olderPython(root, "Python 3.13.18"))
        assertEquals("3.9" to "3.14", ByProjectInit.olderPython(root, "Python 3.9.1"))
        assertNull(ByProjectInit.olderPython(root, "Python 3.14.10"))
        assertNull(ByProjectInit.olderPython(root, "Python 3.15.2"))
        assertNull(ByProjectInit.olderPython(root, "Python"))
    }

    @Test
    fun `a by that cannot be started is said rather than thrown`() {
        val root = Files.createDirectories(dir.resolve("app"))
        val notExecutable = Files.writeString(dir.resolve("by"), "")

        val outcome = ByProjectInit.create(launch(notExecutable), root, "my-site", ByProjectInit.Template.APPLICATION)

        assertTrue(outcome is ByProjectInit.Outcome.Failed, outcome.toString())
    }

    @Test
    fun `the file to open is the one by init wrote, an application's main and a library's package`() {
        val root = Files.createDirectories(dir.resolve("app"))
        assertEquals(
            ByProjectInit.Outcome.Created(root.resolve("src/my_site/main.by")),
            ByProjectInit.create(launch(standIn(writesApplication)), root, "my-site", ByProjectInit.Template.APPLICATION),
        )
        val library = Files.createDirectories(dir.resolve("lib"))
        val writesLibrary = "mkdir -p src/my_site && : > src/my_site/__init__.by && : > pyproject.toml"
        assertEquals(
            ByProjectInit.Outcome.Created(library.resolve("src/my_site/__init__.by")),
            ByProjectInit.create(launch(standIn(writesLibrary)), library, "my-site", ByProjectInit.Template.LIBRARY),
        )
        // a file of the user's already there is not what by init wrote
        val mine = Files.createDirectories(dir.resolve("mine"))
        Files.createDirectories(mine.resolve("src/old"))
        Files.writeString(mine.resolve("src/old/main.by"), "")
        assertEquals(
            ByProjectInit.Outcome.Created(null),
            ByProjectInit.create(launch(standIn(":")), mine, "my-site", ByProjectInit.Template.APPLICATION),
        )
    }

    @Test
    fun `a django project is laid over by init's library, its settings in the package by init made`() {
        val root = Files.createDirectories(dir.resolve("site"))
        Files.writeString(dir.resolve("pyproject.toml"), libraryPyproject)
        val by = standIn(
            "mkdir -p src/my_site && : > src/my_site/__init__.by && cp '${dir.resolve("pyproject.toml")}' pyproject.toml",
        )

        val outcome = ByProjectInit.create(launch(by), root, "my-site", ByProjectInit.Template.DJANGO)

        assertEquals(ByProjectInit.Outcome.Created(root.resolve("src/my_site/__init__.by")), outcome)
        assertEquals("--lib", Files.readAllLines(dir.resolve("args"))[3])
        val pyproject = Files.readString(root.resolve("pyproject.toml"))
        assertTrue("dependencies = [\"django>=5.2\"]" in pyproject, pyproject)
        assertTrue(pyproject.endsWith("\n\n[dependency-groups]\ndev = [\"django-stubs\"]\n"), pyproject)
        assertTrue(Files.isExecutable(root.resolve("manage.py")))
        assertTrue("os.environ.setdefault(\"DJANGO_SETTINGS_MODULE\", \"my_site.settings\")" in Files.readString(root.resolve("manage.py")))
        val settings = Files.readString(root.resolve("src/my_site/settings.py"))
        assertTrue("BASE_DIR = Path(__file__).resolve().parents[2]" in settings, settings)
        assertTrue("ROOT_URLCONF = \"my_site.urls\"" in settings, settings)
        for (module in listOf("urls", "asgi", "wsgi")) assertTrue(Files.isRegularFile(root.resolve("src/my_site/$module.py")), module)
        assertEquals(listOf("# django", "db.sqlite3", "/static/", "/media/"), Files.readAllLines(root.resolve(".gitignore")))
    }

    @Test
    fun `django's ignores are added to a gitignore already there, once`() {
        val root = Files.createDirectories(dir.resolve("site"))
        val packageDirectory = Files.createDirectories(root.resolve("src/my_site"))
        Files.writeString(root.resolve("pyproject.toml"), libraryPyproject)
        Files.writeString(root.resolve(".gitignore"), ".venv/\ndb.sqlite3\n")

        assertNull(ByDjangoScaffold.layOver(root, packageDirectory, secretKey = "key"))

        assertEquals(listOf(".venv/", "db.sqlite3", "", "# django", "/static/", "/media/"), Files.readAllLines(root.resolve(".gitignore")))
    }

    @Test
    fun `a pyproject that is not by init's is refused, and nothing is laid over it`() {
        val root = Files.createDirectories(dir.resolve("site"))
        val packageDirectory = Files.createDirectories(root.resolve("src/my_site"))
        Files.writeString(root.resolve("pyproject.toml"), libraryPyproject + "\n[dependency-groups]\ndev = []\n")

        val refused = ByDjangoScaffold.layOver(root, packageDirectory, secretKey = "key")

        assertTrue(refused != null && "pyproject.toml" in refused, refused)
        assertFalse(Files.exists(root.resolve("manage.py")))
        assertNull(ByDjangoScaffold.withDjango(libraryPyproject.replace("dependencies = []", "dependencies = [\"x\"]")))
    }
}
