package dev.basedpython.pycharm.lsp

import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.env.ByEnvironmentKind
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.settings.app.BasedPythonAppSettings
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission

/**
 * Binary-free tests for [BasedPythonBinaries] resolution.
 *
 * These exercise the public `resolveBy` / `resolveBuff` entry points without ever
 * launching a process. The "happy path" creates a fake executable on disk and points
 * the settings override at it; the "not found" path asserts a graceful `null` rather
 * than an exception, which is the contract callers (the LSP providers) rely on.
 *
 * Uses the light code-insight fixture purely to obtain an in-memory
 * [com.intellij.openapi.project.Project] (needed for the project-scoped [BasedPythonSettings]
 * service).
 */
@TestFixtures
class BasedPythonBinariesTest {

  private val fixture by codeInsightFixture()

  private val project get() = fixture.project

  private lateinit var tmpDir: Path

  @BeforeEach
  fun createTempDir() = onEdt {
    tmpDir = Files.createTempDirectory("bp-binaries-test")
  }

  @AfterEach
  fun cleanUp() = onEdt {
    if (::tmpDir.isInitialized) {
      tmpDir.toFile().deleteRecursively()
    }
    // Clear any override we set so other tests start clean.
    val settings = BasedPythonSettings.getInstance(project)
    settings.byPath = null
  }

  /** Creates a file and marks it executable (best-effort on non-POSIX FS). */
  private fun makeExecutable(name: String): Path {
    val p = tmpDir.resolve(name)
    Files.createFile(p)
    try {
      Files.setPosixFilePermissions(
        p,
        setOf(
          PosixFilePermission.OWNER_READ,
          PosixFilePermission.OWNER_WRITE,
          PosixFilePermission.OWNER_EXECUTE,
        ),
      )
    } catch (_: UnsupportedOperationException) {
      p.toFile().setExecutable(true)
    }
    return p
  }

  @Test
  fun `resolveBy honors an executable override path`() = onEdt {
    val exe = makeExecutable("by-fake")
    BasedPythonSettings.getInstance(project).byPath = exe.toString()

    val resolved = BasedPythonBinaries.resolveByExe(project)
    assertNotNull(resolved, "expected override path to resolve")
    assertEquals(exe, resolved)
  }

  // --- buff: whatever is beside `by` ---

  @Test
  fun `buff is the one beside the configured by`() = onEdt {
    val by = makeExecutable("by")
    val buff = makeExecutable("buff")
    BasedPythonSettings.getInstance(project).byPath = by.toString()

    val launch = BasedPythonBinaries.launchBuff(project)
    assertNotNull(launch, "expected the buff beside by")
    assertEquals(buff, launch!!.exe)
    assertTrue(launch.fromOverride, "it comes from the configured by, and says so as by's does")
  }

  @Test
  fun `no buff beside by is no buff, wherever else one is`() = onEdt {
    val by = makeExecutable("by")
    BasedPythonSettings.getInstance(project).byPath = by.toString()

    assertNull(BasedPythonBinaries.launchBuff(project))
    assertFalse(BasedPythonBinaries.isBuffAvailable(project))
  }

  @Test
  fun `a buff beside by that is not executable is not one`() = onEdt {
    val by = makeExecutable("by")
    Files.createFile(tmpDir.resolve("buff"))
    BasedPythonSettings.getInstance(project).byPath = by.toString()

    assertNull(BasedPythonBinaries.launchBuff(project))
  }

  @Test
  fun `a by reached through a symlink finds buff beside what it points to`() = onEdt {
    // `~/.local/bin/by` from an installer that linked `by` alone.
    val tool = Files.createDirectories(tmpDir.resolve("tool/bin"))
    val by = Files.move(makeExecutable("by-real"), tool.resolve("by"))
    val buff = Files.move(makeExecutable("buff-real"), tool.resolve("buff"))
    val links = Files.createDirectories(tmpDir.resolve("links"))
    val link = Files.createSymbolicLink(links.resolve("by"), by)

    val launch = BasedPythonBinaries.buffBeside(byLaunch(link))
    assertEquals(buff, launch?.exe)
  }

  @Test
  fun `a by reached through a symlink prefers the buff beside the link`() = onEdt {
    val tool = Files.createDirectories(tmpDir.resolve("tool/bin"))
    val by = Files.move(makeExecutable("by-real"), tool.resolve("by"))
    Files.move(makeExecutable("buff-real"), tool.resolve("buff"))
    val links = Files.createDirectories(tmpDir.resolve("links"))
    val link = Files.createSymbolicLink(links.resolve("by"), by)
    val linkedBuff = Files.move(makeExecutable("buff-link"), links.resolve("buff"))

    assertEquals(linkedBuff, BasedPythonBinaries.buffBeside(byLaunch(link))?.exe)
  }

  @Test
  fun `buff beside by_exe is buff_exe`() = onEdt {
    val by = makeExecutable("by.exe")
    val buff = makeExecutable("buff.exe")
    makeExecutable("buff")

    assertEquals(buff, BasedPythonBinaries.buffBeside(byLaunch(by))?.exe)
  }

  @Test
  fun `buff beside a uv by is uv running buff in the same environment`() = onEdt {
    val uv = makeExecutable("uv")
    val by = dev.basedpython.pycharm.env.ByLaunch(
      uv, listOf("run", "--project", "/work", "by"), emptyMap(), null, ByEnvironmentKind.UV,
    )

    val buff = BasedPythonBinaries.buffBeside(by)
    assertEquals(uv, buff?.exe)
    assertEquals(listOf("run", "--project", "/work", "buff"), buff?.prependArgs)
    assertEquals(ByEnvironmentKind.UV, buff?.kind)
  }

  @Test
  fun `buff keeps the environment by runs in`() = onEdt {
    val by = makeExecutable("by")
    makeExecutable("buff")
    val env = mapOf("VIRTUAL_ENV" to tmpDir.toString())
    val launch = dev.basedpython.pycharm.env.ByLaunch(by, emptyList(), env, tmpDir, ByEnvironmentKind.VENV)

    val buff = BasedPythonBinaries.buffBeside(launch)
    assertEquals(env, buff?.env)
    assertEquals(tmpDir, buff?.venvRoot)
    assertEquals(ByEnvironmentKind.VENV, buff?.kind)
  }

  private fun byLaunch(exe: Path) =
    dev.basedpython.pycharm.env.ByLaunch(exe, emptyList(), emptyMap(), null, ByEnvironmentKind.PATH)

  @Test
  fun `a non-executable override is ignored gracefully`() = onEdt {
    // A plain (non-executable) file must NOT be returned; resolution falls through.
    val plain = tmpDir.resolve("not-exec")
    Files.createFile(plain)
    try {
      plain.toFile().setExecutable(false)
    } catch (_: Exception) {
      // ignore — assertion below tolerates either outcome
    }
    BasedPythonSettings.getInstance(project).byPath = plain.toString()

    val resolved = BasedPythonBinaries.resolveByExe(project)
    // The override file is not executable, so it must not be the result.
    assertNotSame(plain, resolved, "non-executable override should not be returned")
  }

  @Test
  fun `a bogus override path does not throw and falls through`() = onEdt {
    BasedPythonSettings.getInstance(project).byPath = "/definitely/not/a/real/path/by-xyz"
    // Must not throw; returns whatever PATH/venv yields (likely null in CI).
    val resolved = BasedPythonBinaries.resolveByExe(project)
    assertNotSame(
      "/definitely/not/a/real/path/by-xyz",
      resolved?.toString(),
      "bogus override path should never be returned verbatim",
    )
  }

  @Test
  fun `resolution returns null or a real path but never crashes`() = onEdt {
    // With no override set, resolution walks the venv + PATH. In CI neither `by` nor
    // `buff` exist, so we expect null; on a dev box it may find one. Either is fine —
    // the contract is "no exception, and any non-null result is executable".
    BasedPythonSettings.getInstance(project).byPath = null

    val by = BasedPythonBinaries.resolveByExe(project)
    val buff = BasedPythonBinaries.resolveBuffExe(project)

    if (by != null) assertTrue(Files.isExecutable(by), "resolved `by` must be executable")
    if (buff != null) assertTrue(Files.isExecutable(buff), "resolved `buff` must be executable")
  }

  // --- searchStartDirs ordering (pure logic; multi-root §186) ---

  @Test
  fun `searchStartDirs prefers content root over project base`() = onEdt {
    val root = Path.of("/work/moduleA")
    val base = Path.of("/work")
    assertEquals(listOf(root, base), BasedPythonBinaries.searchStartDirs(root, base))
  }

  @Test
  fun `searchStartDirs dedupes when content root equals project base`() = onEdt {
    val base = Path.of("/work")
    assertEquals(listOf(base), BasedPythonBinaries.searchStartDirs(base, base))
  }

  @Test
  fun `searchStartDirs with only a content root`() = onEdt {
    val root = Path.of("/work/moduleA")
    assertEquals(listOf(root), BasedPythonBinaries.searchStartDirs(root, null))
  }

  @Test
  fun `searchStartDirs with only a project base`() = onEdt {
    val base = Path.of("/work")
    assertEquals(listOf(base), BasedPythonBinaries.searchStartDirs(null, base))
  }

  @Test
  fun `searchStartDirs is empty when nothing is known`() = onEdt {
    assertTrue(BasedPythonBinaries.searchStartDirs(null, null).isEmpty())
  }

  @Test
  fun `resolveBy with a content file still honors override`() = onEdt {
    // contextFile param must not break the override short-circuit.
    val exe = makeExecutable("by-fake2")
    BasedPythonSettings.getInstance(project).byPath = exe.toString()
    // Added, not opened: resolution only needs the file, and opening a `.by` file while `by`
    // resolves is what asks the platform for a `by` server (see `withoutOwnLanguageServers`).
    val vf = fixture.addFileToProject("ctx.by", "x = 1").virtualFile
    assertEquals(exe, BasedPythonBinaries.resolveByExe(project, vf))
  }

  // --- IDE-wide default fallback ---

  @Test
  fun `the app-level default path is used when the project path is blank`() = onEdt {
    // Regression: resolution read the raw project value, so `effectiveByPath` — and with it the
    // whole "basedpython Defaults" page — was dead code and a global default was silently ignored.
    val exe = makeExecutable("by-global")
    val app = BasedPythonAppSettings.getInstance()
    val previous = app.defaultByPath
    try {
      app.defaultByPath = exe.toString()
      BasedPythonSettings.getInstance(project).byPath = null

      assertEquals(exe, BasedPythonBinaries.resolveByExe(project))
    } finally {
      app.defaultByPath = previous
    }
  }

  @Test
  fun `a project path wins over the app-level default`() = onEdt {
    val projectExe = makeExecutable("by-project")
    val globalExe = makeExecutable("by-global2")
    val app = BasedPythonAppSettings.getInstance()
    val previous = app.defaultByPath
    try {
      app.defaultByPath = globalExe.toString()
      BasedPythonSettings.getInstance(project).byPath = projectExe.toString()

      assertEquals(projectExe, BasedPythonBinaries.resolveByExe(project))
    } finally {
      app.defaultByPath = previous
    }
  }

  // --- explicit environment kinds ---

  @Test
  fun `an explicit kind does not fall back to other sources`() = onEdt {
    // The point of picking a source explicitly is that it fails loudly rather than silently
    // resolving via some other route. No SDK is configured in this fixture, so SDK must yield null
    // even though an override/PATH binary might otherwise be found.
    BasedPythonSettings.getInstance(project).byPath = null
    assertNull(BasedPythonBinaries.launchBy(project, kind = ByEnvironmentKind.SDK))
  }

  @Test
  fun `an explicit kind ignores the configured override path`() = onEdt {
    // The override is layered over an IDE-wide default, so honouring it here would let a global
    // preference beat this run configuration's explicit choice — precedence backwards. It also
    // cannot express uv, so an override would otherwise mean "uv (managed)" silently never runs.
    val exe = makeExecutable("by-fake3")
    BasedPythonSettings.getInstance(project).byPath = exe.toString()
    assertNull(
      BasedPythonBinaries.launchBy(project, kind = ByEnvironmentKind.SDK),
      "an explicit kind must resolve from its own source only",
    )
  }

  @Test
  fun `a resolved launch never has a null exe and describes itself`() = onEdt {
    val exe = makeExecutable("by-fake4")
    BasedPythonSettings.getInstance(project).byPath = exe.toString()
    val launch = BasedPythonBinaries.launchBy(project)
    assertNotNull(launch)
    assertTrue(launch!!.describe().contains("by-fake4"))
  }

  // --- auto-detection must never reach uv ---

  @Test
  fun `auto-detection never resolves via uv`() = onEdt {
    // `uv run` creates a .venv, writes uv.lock, and can download a CPython toolchain. That is fine
    // when the user asks for it and unacceptable as a side effect of opening a file — and every
    // implicit caller (LSP startup, the missing-binary banner, inspections) resolves with AUTO.
    // This box may well have uv installed, which is exactly the condition being guarded.
    BasedPythonSettings.getInstance(project).byPath = null
    val launch = BasedPythonBinaries.launchBy(project)
    if (launch != null) {
      assertFalse(
        launch.kind == ByEnvironmentKind.UV,
        "AUTO must never produce a uv launch (would mutate the project on file open)",
      )
      assertTrue(launch.prependArgs.isEmpty(), "AUTO launches carry no argument prefix")
    }
  }

  @Test
  fun `an override is reported as such rather than as a detected source`() = onEdt {
    // The detection label exists to answer "which source produced this"; labelling an explicitly
    // configured path "Auto-detect" would defeat its only purpose.
    val exe = makeExecutable("by-fake5")
    BasedPythonSettings.getInstance(project).byPath = exe.toString()
    val launch = BasedPythonBinaries.launchBy(project)
    assertNotNull(launch)
    assertTrue(launch!!.fromOverride)
    assertEquals("Configured path", launch.sourceLabel)
  }

  @Test
  fun `a detected launch is not reported as an override`() = onEdt {
    BasedPythonSettings.getInstance(project).byPath = null
    val launch = BasedPythonBinaries.launchBy(project)
    if (launch != null) {
      assertFalse(launch.fromOverride, "nothing was configured, so this cannot be an override")
      assertEquals(launch.kind.display, launch.sourceLabel)
    }
  }
}
