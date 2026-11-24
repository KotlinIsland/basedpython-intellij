package dev.basedpython.pycharm.lsp

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClientDescriptor
import com.intellij.platform.lsp.api.LspIntegrationProvider.LspClientStarter
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Binary-free guard-logic tests for [ByLspServerSupportProvider] and
 * [BuffLspServerSupportProvider].
 *
 * `fileOpened` is driven with a recording [LspClientStarter] fake that never starts a
 * real process — it just captures whether the provider *decided* to start a server.
 *
 * In CI no `by`/`buff` binary exists, so the "would start" path can't be asserted
 * positively without a real executable. Instead we assert the deterministic
 * early-return guards: wrong extension, and `by` disabled in settings, which `buff` follows. The
 * binary-missing branch is asserted to be graceful (no throw, no server started).
 */
@TestFixtures
class LspServerSupportProviderTest {

  private val fixture by codeInsightFixture()

  private val project get() = fixture.project

  /** Captures descriptors the provider asks to start. */
  private class RecordingStarter : LspClientStarter {
    val started = mutableListOf<LspClientDescriptor>()
    override fun ensureClientStarted(descriptor: LspClientDescriptor) {
      started += descriptor
    }
  }

  private fun byFile(): VirtualFile = LightVirtualFile("module.by", "")
  private fun nonSourceFile(): VirtualFile = LightVirtualFile("notes.md", "")

  @AfterEach
  fun resetSettings() = onEdt {
    val s = BasedPythonSettings.getInstance(project)
    s.byEnabled = true
    s.byPath = null
  }

  // ---------------------------------------------------------------------------
  // extension guard
  // ---------------------------------------------------------------------------

  @Test
  fun `by provider ignores non-source files`() = onEdt {
    val starter = RecordingStarter()
    ByLspServerSupportProvider().fileOpened(project, nonSourceFile(), starter)
    assertTrue(starter.started.isEmpty(), "must not start a server for a .md file")
  }

  @Test
  fun `buff provider ignores non-source files`() = onEdt {
    val starter = RecordingStarter()
    BuffLspServerSupportProvider().fileOpened(project, nonSourceFile(), starter)
    assertTrue(starter.started.isEmpty(), "must not start a server for a .md file")
  }

  // ---------------------------------------------------------------------------
  // settings disabled guard
  // ---------------------------------------------------------------------------

  @Test
  fun `by provider does nothing when by is disabled`() = onEdt {
    BasedPythonSettings.getInstance(project).byEnabled = false
    val starter = RecordingStarter()
    ByLspServerSupportProvider().fileOpened(project, byFile(), starter)
    assertTrue(starter.started.isEmpty(), "disabled `by` must not start a server")
  }

  @Test
  fun `buff provider does nothing when by is disabled`() = onEdt {
    // buff runs beside by, as part of it, and has no switch of its own.
    val s = BasedPythonSettings.getInstance(project)
    s.byEnabled = false
    s.byPath = makeFakeExecutable("by", withBuff = true)
    val starter = RecordingStarter()
    BuffLspServerSupportProvider().fileOpened(project, byFile(), starter)
    assertTrue(starter.started.isEmpty(), "`buff` must not start while `by` is off")
  }

  @Test
  fun `buff provider has no row in the Language Services widget`() = onEdt {
    // The widget asks each provider for an item per client and leaves out the nulls; buff is part
    // of by, whose row stands for both. A client is not needed for an answer that ignores it.
    val client = java.lang.reflect.Proxy.newProxyInstance(
      javaClass.classLoader, arrayOf(com.intellij.platform.lsp.api.LspClient::class.java),
    ) { _, _, _ -> error("the client is not asked about") } as com.intellij.platform.lsp.api.LspClient
    assertNull(BuffLspServerSupportProvider().createWidgetItem(client, byFile()))
  }

  // ---------------------------------------------------------------------------
  // binary-missing branch is graceful
  // ---------------------------------------------------------------------------

  @Test
  fun `by provider handles a missing binary without throwing`() = onEdt {
    val s = BasedPythonSettings.getInstance(project)
    s.byEnabled = true
    // Point at a path guaranteed not to exist so resolution returns null in CI.
    s.byPath = "/definitely/not/here/by"
    val starter = RecordingStarter()
    // Must not throw even though the binary cannot be resolved.
    ByLspServerSupportProvider().fileOpened(project, byFile(), starter)
    // With a bogus override and (in CI) nothing on PATH, no server should start.
    // On a dev box `by` could be on PATH; tolerate that by only asserting no crash.
    if (!BasedPythonBinaries.isByAvailable(project)) {
      assertTrue(starter.started.isEmpty(), "missing `by` binary must not start a server")
    }
  }

  @Test
  fun `buff provider starts nothing with no buff beside by`() = onEdt {
    val s = BasedPythonSettings.getInstance(project)
    s.byEnabled = true
    s.byPath = makeFakeExecutable("by", withBuff = false)
    val starter = RecordingStarter()
    BuffLspServerSupportProvider().fileOpened(project, byFile(), starter)
    assertTrue(starter.started.isEmpty(), "missing `buff` binary must not start a server")
  }

  @Test
  fun `buff provider starts the buff beside by`() = onEdt {
    val s = BasedPythonSettings.getInstance(project)
    s.byEnabled = true
    val by = makeFakeExecutable("by", withBuff = true)
    s.byPath = by
    val starter = RecordingStarter()
    BuffLspServerSupportProvider().fileOpened(project, byFile(), starter)
    val desc = starter.started.single() as BuffLspServerDescriptor
    assertEquals(
      java.nio.file.Path.of(by).resolveSibling("buff").toString(),
      desc.createCommandLine().exePath,
    )
  }

  // ---------------------------------------------------------------------------
  // when a binary IS available, the provider starts the matching descriptor type
  // ---------------------------------------------------------------------------

  @Test
  fun `by provider starts a basedpython descriptor when a binary resolves`() = onEdt {
    val s = BasedPythonSettings.getInstance(project)
    s.byEnabled = true
    val exe = makeFakeExecutable("by")
    s.byPath = exe
    val starter = RecordingStarter()
    ByLspServerSupportProvider().fileOpened(project, byFile(), starter)
    // The fake executable resolves, so exactly one `by` descriptor should be requested.
    assertEquals(1, starter.started.size)
    val desc = starter.started.single()
    assertTrue(desc is ByLspServerDescriptor)
    assertEquals("basedpython", desc.presentableName)
  }

  /** Writes a temp file marked executable; returns its absolute path. */
  private fun makeFakeExecutable(name: String): String {
    val f = java.io.File.createTempFile("fake-$name", "")
    f.deleteOnExit()
    f.setExecutable(true)
    return f.absolutePath
  }

  /** An executable `by` in a directory of its own, with an executable `buff` beside it if [withBuff]. */
  private fun makeFakeExecutable(name: String, withBuff: Boolean): String {
    val dir = java.nio.file.Files.createTempDirectory("fake-$name").toFile()
    dir.deleteOnExit()
    val names = if (withBuff) listOf(name, BasedPythonBinaries.BIN_BUFF) else listOf(name)
    for (n in names) {
      val f = java.io.File(dir, n)
      f.writeText("#!/bin/sh\n")
      f.setExecutable(true)
      f.deleteOnExit()
    }
    return java.io.File(dir, name).absolutePath
  }
}
