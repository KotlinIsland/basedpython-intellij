package dev.basedpython.pycharm.project

import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.env.ByEnvironmentKind
import dev.basedpython.pycharm.env.ByLaunch
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * A new project as the wizards make it, `by init` run by [ByProjectInit] with a real `by`, handed to
 * the tools the project is used with next: `buff`, uv, django's own checks and `by check`.
 *
 * Checked against the real binaries because what this guards against is only theirs to report: a
 * `pyproject.toml` uv or the build backend refuses, a file `buff` reports as written, a settings
 * package django cannot load, or a `by` that has no `init` or writes a layout the Django template does
 * not fit.
 *
 * `BASEDPYTHON_BY_UNDER_TEST` names the `by`, and `buff` is the one beside it; uv is
 * `BASEDPYTHON_UV_UNDER_TEST`. Each check is skipped without its binary, unless
 * `BASEDPYTHON_LIVE_SESSION_REQUIRED` is `true`, as it is where CI runs the `by` a release bundles
 * (.github/scripts/test-bundled-toolchain.sh): there a missing `by` or `buff` fails. uv is never
 * required, as the runners have none.
 */
@TestFixtures
@DisabledOnOs(OS.WINDOWS, disabledReason = "the binaries are named without .exe")
internal class BasedPythonProjectScaffoldLiveTest {

  private companion object {
    const val BY = "BASEDPYTHON_BY_UNDER_TEST"
    const val UV = "BASEDPYTHON_UV_UNDER_TEST"
    const val REQUIRED = "BASEDPYTHON_LIVE_SESSION_REQUIRED"
    const val TIMEOUT_SECONDS = 300L

    /** A distribution name that is not a module name, so the package is `by`'s normalized one. */
    const val NAME = "my-site"

    val POLLS_MODELS = """
from django.db import models


class Question(models.Model):
    text = models.CharField(max_length=200)


class Choice(models.Model):
    question = models.ForeignKey(Question, on_delete=models.CASCADE)
    votes    = models.IntegerField(default=0)


def questions_about(word: str) -> int:
    return Question.objects.filter(text__contains=word).count()
""".trimStart()
  }

  @Suppress("unused") // the application ByProjectInit runs its process under
  private val fixture by codeInsightFixture()

  @TempDir
  lateinit var dir: Path

  /**
   * The executable [variable] names. Blank is unset: the toolchain script passes uv as
   * `$(command -v uv || true)`, empty on a runner with none, and `Path.of("")` is the working
   * directory, which [Files.isExecutable] accepts.
   */
  private fun binary(variable: String, required: Boolean): Path? {
    val path = System.getenv(variable)?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
      ?.takeIf { Files.isRegularFile(it) && Files.isExecutable(it) }
    if (path == null && required && System.getenv(REQUIRED) == "true") error("$variable names no executable, and $REQUIRED is set")
    assumeTrue(path != null, "$variable is not set")
    return path
  }

  private fun by(): Path = binary(BY, required = true)!!

  private fun buff(): Path {
    val buff = by().resolveSibling("buff")
    if (!Files.isExecutable(buff) && System.getenv(REQUIRED) == "true") error("no buff beside $BY")
    assumeTrue(Files.isExecutable(buff), "no buff beside $BY")
    return buff
  }

  private fun uv(): Path = binary(UV, required = false)!!

  /** The project the wizard makes of [template], its entry point as [ByProjectInit] found it. */
  private fun created(template: ByProjectInit.Template): Pair<Path, Path> {
    val root = Files.createDirectories(dir.resolve(NAME))
    val launch = ByLaunch(by(), emptyList(), emptyMap(), null, ByEnvironmentKind.PATH)
    val outcome = ByProjectInit.create(launch, root, NAME, template)
    assertInstanceOf(ByProjectInit.Outcome.Created::class.java, outcome, outcome.toString())
    val entryPoint = (outcome as ByProjectInit.Outcome.Created).entryPoint
    assertTrue(entryPoint != null, "no entry point among what by init wrote")
    return root to entryPoint!!
  }

  /** [created], with an app in it where it is django's, as *New | Django App* writes one in `src`. */
  private fun createdWithApp(template: ByProjectInit.Template): Path {
    val (root, _) = created(template)
    if (template == ByProjectInit.Template.DJANGO) {
      for ((relative, content) in ByDjangoScaffold.appFiles("polls")) {
        val file = root.resolve("src").resolve(relative)
        Files.createDirectories(file.parent)
        Files.writeString(file, content)
      }
      Files.writeString(root.resolve("src/polls/models.py"), POLLS_MODELS)
      val settings = root.resolve("src/my_site/settings.py")
      Files.writeString(
        settings,
        Files.readString(settings).replace("\"django.contrib.staticfiles\",", "\"django.contrib.staticfiles\",\n    \"polls\","),
      )
    }
    return root
  }

  private fun run(project: Path, vararg command: String): Pair<Int, String> {
    val process = ProcessBuilder(*command)
      .directory(project.toFile())
      .apply {
        environment()["UV_CACHE_DIR"] = dir.resolve(".uv-cache").toString()
        environment()["UV_NO_CONFIG"] = "1"
        environment().remove("VIRTUAL_ENV")
      }
      .redirectErrorStream(true)
      .start()
    check(process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) { "${command.toList()} timed out" }
    return process.exitValue() to process.inputStream.bufferedReader().readText()
  }

  @Test
  fun `an application is by's, with an entry point by run runs`() {
    val (root, entryPoint) = created(ByProjectInit.Template.APPLICATION)
    assertEquals(root.resolve("src/my_site/main.by"), entryPoint)
    val pyproject = Files.readString(root.resolve("pyproject.toml"))
    assertTrue("build-backend = \"basedpython.build\"" in pyproject, pyproject)
    assertTrue("main = \"my_site.main\"" in pyproject, pyproject)
  }

  @Test
  fun `a library is by's, opened at its package`() {
    val (root, entryPoint) = created(ByProjectInit.Template.LIBRARY)
    assertEquals(root.resolve("src/my_site/__init__.by"), entryPoint)
    assertTrue("[tool.basedpython.run]" !in Files.readString(root.resolve("pyproject.toml")))
  }

  @Test
  fun `a django project is laid over by's library, its settings in by's package`() {
    val (root, _) = created(ByProjectInit.Template.DJANGO)
    val pyproject = Files.readString(root.resolve("pyproject.toml"))
    assertTrue("build-backend = \"basedpython.build\"" in pyproject, pyproject)
    assertTrue("dependencies = [\"django>=5.2\"]" in pyproject, pyproject)
    assertTrue("dev = [\"django-stubs\"]" in pyproject, pyproject)
    assertTrue(Files.isExecutable(root.resolve("manage.py")))
    assertTrue("\"my_site.settings\"" in Files.readString(root.resolve("manage.py")))
    assertTrue("BASE_DIR = Path(__file__).resolve().parents[2]" in Files.readString(root.resolve("src/my_site/settings.py")))
    assertTrue("db.sqlite3" in Files.readAllLines(root.resolve(".gitignore")))
  }

  /** Before anything is synced or run, which writes a `build/` that `buff` reads as the project's. */
  @ParameterizedTest
  @EnumSource(ByProjectInit.Template::class)
  fun `buff accepts the project as written`(template: ByProjectInit.Template) {
    val buff = buff()
    val root = createdWithApp(template)

    val (checkExit, checkOutput) = run(root, buff.toString(), "check", "--no-cache", ".")
    assertEquals(0, checkExit, checkOutput)
    val (formatExit, formatOutput) = run(root, buff.toString(), "format", "--check", "--no-cache", ".")
    assertEquals(0, formatExit, formatOutput)
  }

  @ParameterizedTest
  @EnumSource(ByProjectInit.Template::class)
  fun `uv syncs the project, and by reports nothing on it`(template: ByProjectInit.Template) {
    val uv = uv()
    val root = createdWithApp(template)

    val (syncExit, syncOutput) = run(root, uv.toString(), "sync")
    assertEquals(0, syncExit, syncOutput)
    val (checkExit, checkOutput) = run(root, by().toString(), "check", "--output-format", "concise")
    assertEquals(0, checkExit, checkOutput)
    when (template) {
      ByProjectInit.Template.APPLICATION -> {
        val (runExit, runOutput) = run(root, by().toString(), "run")
        assertEquals(0, runExit, runOutput)
      }
      ByProjectInit.Template.LIBRARY -> Unit
      ByProjectInit.Template.DJANGO -> {
        // django itself accepts the settings and the app installed in them, run as by runs it
        val (manageExit, manageOutput) = run(root, by().toString(), "run", "manage", "check")
        assertEquals(0, manageExit, manageOutput)
      }
    }
  }
}
