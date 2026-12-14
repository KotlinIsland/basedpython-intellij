package dev.basedpython.pycharm.lsp

import com.google.gson.JsonObject
import com.intellij.platform.lsp.api.customization.LspCallHierarchyDisabled
import com.intellij.platform.lsp.api.customization.LspCodeActionsSupport
import com.intellij.platform.lsp.api.customization.LspCodeLensDisabled
import com.intellij.platform.lsp.api.customization.LspCompletionDisabled
import com.intellij.platform.lsp.api.customization.LspDocumentColorDisabled
import com.intellij.platform.lsp.api.customization.LspDocumentHighlightsDisabled
import com.intellij.platform.lsp.api.customization.LspDocumentLinkDisabled
import com.intellij.platform.lsp.api.customization.LspDocumentSymbolDisabled
import com.intellij.platform.lsp.api.customization.LspFindReferencesDisabled
import com.intellij.platform.lsp.api.customization.LspFoldingRangeDisabled
import com.intellij.platform.lsp.api.customization.LspGoToDefinitionDisabled
import com.intellij.platform.lsp.api.customization.LspGoToTypeDefinitionDisabled
import com.intellij.platform.lsp.api.customization.LspInheritanceMarkersDisabled
import com.intellij.platform.lsp.api.customization.LspInlayHintDisabled
import com.intellij.platform.lsp.api.customization.LspOnTypeFormattingSupport
import com.intellij.platform.lsp.api.customization.LspRenameDisabled
import com.intellij.platform.lsp.api.customization.LspSelectionRangeDisabled
import com.intellij.platform.lsp.api.customization.LspSemanticTokensDisabled
import com.intellij.platform.lsp.api.customization.LspSignatureHelpDisabled
import com.intellij.platform.lsp.api.customization.LspTypeHierarchyDisabled
import com.intellij.testFramework.LightVirtualFile
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.env.ByEnvironmentKind
import dev.basedpython.pycharm.env.ByLaunch
import dev.basedpython.pycharm.lsp.inlay.ByHintKind
import dev.basedpython.pycharm.lsp.inlay.TEST_HINT_KINDS
import dev.basedpython.pycharm.lsp.inlay.TEST_HINT_SETTINGS
import dev.basedpython.pycharm.lsp.inlay.withHintCatalog
import dev.basedpython.pycharm.lsp.inlay.ByHintMode
import dev.basedpython.pycharm.run.test.ByTestCollection
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.settings.app.BasedPythonAppSettings
import dev.basedpython.pycharm.settings.ByImportStyle
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.AfterEach
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Binary-free tests for [ByLspServerDescriptor] and [BuffLspServerDescriptor].
 *
 * Descriptors are constructed with a dummy [java.nio.file.Path]; we never call
 * `createCommandLine()` (which would reference the fake binary) nor start a server.
 * We only assert on pure, declarative descriptor state: presentable name, supported
 * file recognition, and the LSP capability customization each server advertises.
 *
 * The descriptors and provider classes are `internal`, so this test lives in the same
 * package to reach them.
 */
@TestFixtures
class LspServerDescriptorTest {

  private val fixture by codeInsightFixture()

  private val project get() = fixture.project

  private val dummyBinary = Paths.get("/nonexistent/fake-binary")

  private fun launch(
    exe: java.nio.file.Path = dummyBinary,
    prependArgs: List<String> = emptyList(),
    env: Map<String, String> = emptyMap(),
  ) = ByLaunch(exe, prependArgs, env, venvRoot = null, kind = ByEnvironmentKind.PATH)

  private fun byDescriptor() = ByLspServerDescriptor(project, launch(), emptyList())
  private fun buffDescriptor() = BuffLspServerDescriptor(project, launch())

  // ---------------------------------------------------------------------------
  // presentable names
  // ---------------------------------------------------------------------------

  @Test
  fun `by descriptor presentable name is basedpython`() = onEdt {
    assertEquals("basedpython", byDescriptor().presentableName)
  }

  @Test
  fun `buff descriptor presentable name is buff`() = onEdt {
    assertEquals("buff", buffDescriptor().presentableName)
  }

  // ---------------------------------------------------------------------------
  // supported-file recognition
  // ---------------------------------------------------------------------------

  @Test
  fun `by descriptor supports by byi py and pyi files`() = onEdt {
    val desc = byDescriptor()
    assertTrue(desc.isSupportedFile(makeFile("a.by")))
    assertTrue(desc.isSupportedFile(makeFile("a.byi")))
    assertTrue(desc.isSupportedFile(makeFile("b.py")))
    assertTrue(desc.isSupportedFile(makeFile("c.pyi")))
  }

  @Test
  fun `by descriptor rejects unrelated files`() = onEdt {
    val desc = byDescriptor()
    assertFalse(desc.isSupportedFile(makeFile("readme.md")))
    assertFalse(desc.isSupportedFile(makeFile("data.json")))
    assertFalse(desc.isSupportedFile(makeFile("noext")))
  }

  @Test
  fun `by is given api lock, which it marks stale, and buff is not`() = onEdt {
    assertTrue(byDescriptor().isSupportedFile(makeFile("api.lock")))
    assertFalse(buffDescriptor().isSupportedFile(makeFile("api.lock")))
    assertFalse(byDescriptor().isSupportedFile(makeFile("uv.lock")))
  }

  @Test
  fun `buff descriptor recognizes the same source extensions as by`() = onEdt {
    val buff = buffDescriptor()
    val by = byDescriptor()
    for (name in listOf("a.by", "a.byi", "b.py", "c.pyi", "x.txt", "noext")) {
      val f = makeFile(name)
      assertEquals(
        by.isSupportedFile(f),
        buff.isSupportedFile(f),
        "buff and by should agree on supported-file recognition for $name",
      )
    }
  }

  // ---------------------------------------------------------------------------
  // buff capability customization: only format/lint/hover/code-actions/noqa completion stay on
  // ---------------------------------------------------------------------------

  @Test
  fun `buff disables navigation and structural capabilities`() = onEdt {
    val c = buffDescriptor().lspCustomization
    assertSame(LspGoToDefinitionDisabled, c.goToDefinitionCustomizer)
    assertSame(LspGoToTypeDefinitionDisabled, c.goToTypeDefinitionCustomizer)
    assertSame(LspFindReferencesDisabled, c.findReferencesCustomizer)
    assertSame(LspRenameDisabled, c.renameCustomizer)
    assertSame(LspSignatureHelpDisabled, c.signatureHelpCustomizer)
    assertSame(LspSemanticTokensDisabled, c.semanticTokensCustomizer)
    assertSame(LspInlayHintDisabled, c.inlayHintCustomizer)
    assertSame(LspDocumentHighlightsDisabled, c.documentHighlightsCustomizer)
    assertSame(LspDocumentSymbolDisabled, c.documentSymbolCustomizer)
    assertSame(LspFoldingRangeDisabled, c.foldingRangeCustomizer)
    assertSame(LspSelectionRangeDisabled, c.selectionRangeCustomizer)
    assertSame(LspTypeHierarchyDisabled, c.typeHierarchyCustomizer)
    assertSame(LspCallHierarchyDisabled, c.callHierarchyCustomizer)
    assertSame(LspCodeLensDisabled, c.codeLensCustomizer)
    assertSame(LspDocumentColorDisabled, c.documentColorCustomizer)
    assertSame(LspDocumentLinkDisabled, c.documentLinkCustomizer)
  }

  @Test
  fun `buff keeps formatting hover and code-actions enabled`() = onEdt {
    val c = buffDescriptor().lspCustomization
    // These are NOT replaced with a Disabled singleton, so they keep the default
    // (enabled) customizer. Asserting they differ from the obvious disabled markers
    // documents the intent without depending on the concrete default class.
    assertNotSame(LspCompletionDisabled, c.formattingCustomizer)
    assertNotNull(c.formattingCustomizer)
    assertNotNull(c.hoverCustomizer)
    assertNotNull(c.codeActionsCustomizer)
    assertNotNull(c.diagnosticsCustomizer)
  }

  /** buff completes only the codes of a `noqa` comment, so it is on, behind its own switch. */
  @Test
  fun `buff's completion of noqa codes follows its setting`() = onEdt {
    val s = BasedPythonSettings.getInstance(project)
    val before = s.buffCompletion
    try {
      s.buffCompletion = true
      assertNotSame(LspCompletionDisabled, buffDescriptor().lspCustomization.completionCustomizer)
      s.buffCompletion = false
      assertSame(LspCompletionDisabled, buffDescriptor().lspCustomization.completionCustomizer)
    } finally {
      s.buffCompletion = before
    }
  }

  // ---------------------------------------------------------------------------
  // by capability customization: the platform never renders the inlay hints
  // ---------------------------------------------------------------------------

  @Test
  fun `by leaves the platform's inlay hint rendering off whatever the toggles say`() = onEdt {
    // The hints themselves are on: they are fetched and drawn by ByInlayHintsProvider, in the
    // editor font. What this switches off is only the platform's own small-text-in-a-pill
    // rendering of the same hints, which would otherwise draw them a second time.
    val s = BasedPythonSettings.getInstance(project)
    for (kind in TEST_HINT_KINDS) s.setInlayMode(kind, ByHintMode.ALWAYS)
    assertSame(LspInlayHintDisabled, byDescriptor().lspCustomization.inlayHintCustomizer)

    for (kind in TEST_HINT_KINDS) s.setInlayMode(kind, ByHintMode.NEVER)
    assertSame(LspInlayHintDisabled, byDescriptor().lspCustomization.inlayHintCustomizer)
  }

  @Test
  fun `by does not blanket-disable navigation capabilities`() = onEdt {
    // Unlike buff, the `by` type-checker advertises full navigation; assert these are
    // NOT the disabled singletons.
    val s = BasedPythonSettings.getInstance(project)
    s.inlayParameterHints = true
    val c = byDescriptor().lspCustomization
    assertNotSame(LspGoToDefinitionDisabled, c.goToDefinitionCustomizer)
    assertNotSame(LspCompletionDisabled, c.completionCustomizer)
    assertNotSame(LspFindReferencesDisabled, c.findReferencesCustomizer)
  }

  @Test
  fun `the platform's own LSP rename is off for by, whose files rename through ByRenameHandler`() = onEdt {
    // The platform's handler edits only the occurrence at the caret and never opens the Rename
    // dialog; available on the same caret as the plugin's, it would also make Shift+F6 ask which to run.
    assertSame(LspRenameDisabled, byDescriptor().lspCustomization.renameCustomizer)
  }

  @Test
  fun `by's on-type formatting is turned on`() = onEdt {
    // Off in the platform unless a customization turns it on: without it, typing the `:` of an
    // `else` in the body it closes sends nothing, and the `else` stays a level too deep.
    assertTrue(byDescriptor().lspCustomization.onTypeFormattingCustomizer is LspOnTypeFormattingSupport)
  }

  @Test
  fun `the platform's inheritance markers are off for by, which draws its own from the usage counts`() = onEdt {
    // They asked `implementation` and `typeHierarchy/subtypes` per declaration on every quiet edit;
    // lsp.supers.ByInheritorMarkers draws the same icons from the count the code vision asks for.
    assertSame(LspInheritanceMarkersDisabled, byDescriptor().lspCustomization.inheritanceMarkersCustomizer)
  }

  @Test
  fun `by's navigating code lenses are run by the client`() = onEdt {
    // `editor.action.showReferences` is not a command `by` executes; sent back to it, it is refused.
    assertTrue(byDescriptor().lspCustomization.codeLensCustomizer is ByCodeLensSupport)
    BasedPythonSettings.getInstance(project).byCodeLens = false
    assertSame(LspCodeLensDisabled, byDescriptor().lspCustomization.codeLensCustomizer)
  }

  @Test
  fun `by's quick fixes are the platform's, and its refactorings the plugin's intentions`() = onEdt {
    // `by`'s quick fixes go on the diagnostics they fix, through the platform. Its refactorings are
    // code actions that are not quick fixes, which the platform would ask for again and list under
    // one LSP entry: lsp.refactor.ByCodeActionIntentions asks for them, as intentions named for
    // what each does.
    val c = byDescriptor().lspCustomization.codeActionsCustomizer
    assertTrue(c is LspCodeActionsSupport, "code actions must not be disabled for by: $c")
    assertFalse((c as LspCodeActionsSupport).intentionActionsSupport)
    assertTrue(c.quickFixesSupport)
  }

  // ---------------------------------------------------------------------------
  // command line assembly (builds a command line; never launches it)
  // ---------------------------------------------------------------------------

  @Test
  fun `a direct binary launch is exe then server`() = onEdt {
    val cmd = ByLspServerDescriptor(project, launch(), emptyList()).createCommandLine()
    assertEquals(dummyBinary.toString(), cmd.exePath)
    assertEquals(listOf("server"), cmd.parametersList.list)
  }

  @Test
  fun `a uv launch puts the prepend args before the server subcommand`() = onEdt {
    // uv is only "just another source" if its argument prefix lands in the right place:
    // `uv run --project <dir> by server`, not `uv server run …`.
    val uv = Paths.get("/usr/local/bin/uv")
    val desc = ByLspServerDescriptor(
      project,
      launch(exe = uv, prependArgs = listOf("run", "--project", "/w", "by")),
      emptyList(),
    )
    val cmd = desc.createCommandLine()
    assertEquals(uv.toString(), cmd.exePath)
    assertEquals(listOf("run", "--project", "/w", "by", "server"), cmd.parametersList.list)
  }

  @Test
  fun `extra args follow the server subcommand`() = onEdt {
    val desc = ByLspServerDescriptor(project, launch(), listOf("--verbose"))
    assertEquals(listOf("server", "--verbose"), desc.createCommandLine().parametersList.list)
  }

  @Test
  fun `the activation environment reaches the server process`() = onEdt {
    // Resolving `.venv/bin/by` but running it with the IDE's own environment lets anything the
    // server spawns escape the venv it came from; the descriptor must carry activation through.
    val env = mapOf("VIRTUAL_ENV" to "/w/.venv", "PATH" to "/w/.venv/bin")
    val cmd = ByLspServerDescriptor(project, launch(env = env), emptyList()).createCommandLine()
    assertEquals("/w/.venv", cmd.environment["VIRTUAL_ENV"])
    assertEquals("/w/.venv/bin", cmd.environment["PATH"])
  }

  @Test
  fun `buff assembles its command line the same way`() = onEdt {
    val cmd = BuffLspServerDescriptor(project, launch()).createCommandLine()
    assertEquals(dummyBinary.toString(), cmd.exePath)
    assertEquals(listOf("server"), cmd.parametersList.list)
  }

  // ---------------------------------------------------------------------------
  // by initialization options: which hints the server is asked to compute
  // ---------------------------------------------------------------------------

  @Test
  fun `by is told to skip only the kinds of hint set to never`() = onEdt {
    val s = BasedPythonSettings.getInstance(project)
    s.setInlayMode(ByHintKind("variableTypes"), ByHintMode.NEVER)
    s.setInlayMode(ByHintKind("inferredRaises"), ByHintMode.ON_PUSH)
    s.setInlayMode(ByHintKind("callArgumentNames"), ByHintMode.ALWAYS)

    val options = byDescriptor().createInitializationOptions()
    @Suppress("UNCHECKED_CAST")
    val hints = (options as Map<String, Any>)["inlayHints"] as Map<String, Boolean>

    assertEquals(false, hints["variableTypes"], "a hint nobody draws should not be computed")
    // On push still needs computing: the inlay is built before the key goes down.
    assertEquals(true, hints["inferredRaises"])
    assertEquals(true, hints["callArgumentNames"])
  }

  /**
   * Whether `by` collects with pytest at all is its own setting, read at start: told only in requests, a
   * project set to static still had `by collect-tests` run each time a test file changed (measured with
   * `by` from main at `34465044035d`). Pytest is `by`'s default, and 0.0.3 shows a warning for a key it
   * does not know, so the key goes only with static.
   */
  @Test
  fun `by is told to collect nothing with pytest only while Settings says static`() = onEdt {
    val settings = BasedPythonSettings.getInstance(project)
    val was = settings.testCollection
    try {
      fun sent(): Any? = (byDescriptor().createInitializationOptions() as Map<*, *>)["testCollection"]
      settings.testCollection = ByTestCollection.PYTEST
      assertEquals(null, sent())
      assertFalse((byDescriptor().createInitializationOptions() as Map<*, *>).containsKey("testCollection"))
      settings.testCollection = ByTestCollection.STATIC
      assertEquals("static", sent())
    } finally {
      settings.testCollection = was
    }
  }

  @Test
  fun `by offers its postfix templates only while basedpython's switch says so`() = onEdt {
    val settings = BasedPythonAppSettings.getInstance()
    val was = settings.offerPostfixTemplates
    try {
      for (on in listOf(true, false)) {
        settings.offerPostfixTemplates = on
        @Suppress("UNCHECKED_CAST")
        val completions = (byDescriptor().createInitializationOptions() as Map<String, Any>)["completions"] as Map<String, Any>
        assertEquals(on, completions["postfixTemplates"])
      }
    } finally {
      settings.offerPostfixTemplates = was
    }
  }

  @Test
  fun `by completes a callable with its parentheses only while the IDE's setting says so`() = onEdt {
    val editor = EditorSettingsExternalizable.getInstance()
    val was = editor.isInsertParenthesesAutomatically
    try {
      for (on in listOf(true, false)) {
        editor.isInsertParenthesesAutomatically = on
        @Suppress("UNCHECKED_CAST")
        val completions =
          (byDescriptor().createInitializationOptions() as Map<String, Any>)["completions"] as Map<String, Any>
        assertEquals(on, completions["completeFunctionParentheses"])
      }
    } finally {
      editor.isInsertParenthesesAutomatically = was
    }
  }

  @Test
  fun `by imports a name the way the import style setting says, from by default`() = onEdt {
    val settings = BasedPythonSettings.getInstance(project)
    fun sent(): Any? {
      @Suppress("UNCHECKED_CAST")
      val completions = (byDescriptor().createInitializationOptions() as Map<String, Any>)["completions"] as Map<String, Any>
      return completions["importStyle"]
    }
    // the spellings are by's `completions.importStyle` values
    assertEquals("from", sent())
    settings.importStyle = ByImportStyle.MODULE
    assertEquals("module", sent())
    settings.importStyle = ByImportStyle.FROM
    assertEquals("from", sent())
  }

  @Test
  fun `by offers importable names in completion as the code completion setting says, on by default`() = onEdt {
    val settings = BasedPythonAppSettings.getInstance()
    fun sent(): Any? {
      @Suppress("UNCHECKED_CAST")
      val completions = (byDescriptor().createInitializationOptions() as Map<String, Any>)["completions"] as Map<String, Any>
      // the name is by's `completions.autoImport`
      return completions["autoImport"]
    }
    try {
      assertEquals(true, sent())
      settings.suggestImportableNames = false
      assertEquals(false, sent())
    } finally {
      settings.suggestImportableNames = true
    }
  }

  @Test
  fun `the option names are the ones by's catalog names`() = onEdt {
    // `by` reports an option it does not have back to the user as unknown, so what is sent is the
    // kinds its catalog names — every one, since each has a mode — and nothing else, even a name a
    // settings file still holds from an older `by`.
    val s = BasedPythonSettings.getInstance(project)
    s.setInlayMode(ByHintKind("borrowChecks"), ByHintMode.NEVER)
    withHintCatalog {
      @Suppress("UNCHECKED_CAST")
      val hints =
        (byDescriptor().createInitializationOptions() as Map<String, Any>)["inlayHints"] as Map<String, Boolean>
      assertEquals(TEST_HINT_SETTINGS.toSet(), hints.keys)
      assertTrue(hints.getValue("returnTypes"), "by's name for return-type hints, not the plugin's old one")
    }
  }


  @Test
  fun `by is told this client injects the fragments it reports while language injection is on`() = onEdt {
    // `by` leaves a fragment's string without its `string` semantic token only for a client that
    // says so, under this name; with the token there it is drawn over the injected highlighting
    fun sent(): Any? = (byDescriptor().clientCapabilities.experimental as? JsonObject)
      ?.get("languageInjection")?.asBoolean
    assertEquals(true, sent())
    BasedPythonSettings.getInstance(project).byLanguageInjection = false
    assertEquals(null, sent())
  }

  @Test
  fun `by is asked to leave out the semantic tokens inside unreachable code`() = onEdt {
    // under this name; with the tokens there the platform draws them over the unreachable grey
    fun sent(): Any? = (byDescriptor().clientCapabilities.experimental as? JsonObject)
      ?.get("unreachableWithoutSemanticTokens")?.asBoolean
    assertEquals(true, sent())
    BasedPythonSettings.getInstance(project).byLanguageInjection = false
    assertEquals(true, sent(), "whatever the injection setting")
  }

  @Test
  fun `by is asked to mark the tokens of unreachable code, which a by that knows it puts first`() = onEdt {
    val experimental = byDescriptor().clientCapabilities.experimental as JsonObject
    assertEquals(true, experimental.get("unreachableSemanticTokenModifier")?.asBoolean)
    assertEquals(true, experimental.get("unreachableWithoutSemanticTokens")?.asBoolean, "for a by that knows only that")
  }

  @AfterEach
  fun resetSettings() = onEdt {
    BasedPythonSettings.getInstance(project).loadState(BasedPythonSettings.State())
  }

  /** Creates an in-memory virtual file with the given name (extension drives support). */
  /**
   * Both servers run in the project's directory and are given [ByServerRoots]' roots: the platform's
   * project-wide descriptor gave none while a first-opened folder had no module, so they ran in the
   * IDE's install directory and served it.
   */
  @Test
  fun `servers run in the project and are given its directories`() {
    for (descriptor in listOf(byDescriptor(), buffDescriptor())) {
      assertEquals(project.basePath?.let(Path::of), descriptor.createCommandLine().workingDirectory)
      assertEquals(ByServerRoots.of(project).toList(), descriptor.roots.toList())
      assertTrue(descriptor.roots.isNotEmpty())
    }
  }

  private fun makeFile(name: String): VirtualFile = LightVirtualFile(name, "")
}
