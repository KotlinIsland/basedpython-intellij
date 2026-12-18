package dev.basedpython.pycharm.lsp

import com.google.gson.JsonObject
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.BaseProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.injected.editor.VirtualFileWindow
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.BaseProjectDirectories
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.Lsp4jClient
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.platform.lsp.api.LspIntegrationProvider.LspClientStarter
import com.intellij.platform.lsp.api.LspServerListener
import com.intellij.platform.lsp.api.LspServerNotificationsHandler
import com.intellij.platform.lsp.api.LspClientDescriptor
import com.intellij.platform.lsp.api.customization.LspCallHierarchyDisabled
import com.intellij.platform.lsp.api.customization.LspCodeActionsDisabled
import com.intellij.platform.lsp.api.customization.LspCodeLensDisabled
import com.intellij.platform.lsp.api.customization.LspCompletionDisabled
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspDocumentColorDisabled
import com.intellij.platform.lsp.api.customization.LspFormattingDisabled
import com.intellij.platform.lsp.api.customization.LspHoverDisabled
import com.intellij.platform.lsp.api.customization.LspOptimizeImportsDisabled
import com.intellij.platform.lsp.api.customization.LspDocumentHighlightsDisabled
import com.intellij.platform.lsp.api.customization.LspDocumentHighlightsSupport
import com.intellij.platform.lsp.api.customization.LspDocumentLinkDisabled
import com.intellij.platform.lsp.api.customization.LspDocumentSymbolDisabled
import com.intellij.platform.lsp.api.customization.LspDocumentSymbolSupport
import com.intellij.platform.lsp.api.customization.LspFindReferencesDisabled
import com.intellij.platform.lsp.api.customization.LspFoldingRangeDisabled
import com.intellij.platform.lsp.api.customization.LspGoToDefinitionDisabled
import com.intellij.platform.lsp.api.customization.LspGoToTypeDefinitionDisabled
import com.intellij.platform.lsp.api.customization.LspCodeActionsSupport
import com.intellij.platform.lsp.api.customization.LspInheritanceMarkersCustomizer
import com.intellij.platform.lsp.api.customization.LspInheritanceMarkersDisabled
import com.intellij.platform.lsp.api.customization.LspInlayHintDisabled
import com.intellij.platform.lsp.api.customization.LspOnTypeFormattingSupport
import com.intellij.platform.lsp.api.customization.LspRenameDisabled
import com.intellij.platform.lsp.api.customization.LspSelectionRangeDisabled
import com.intellij.platform.lsp.api.customization.LspSemanticTokensDisabled
import com.intellij.platform.lsp.api.customization.LspSignatureHelpDisabled
import com.intellij.platform.lsp.api.customization.LspTypeHierarchyDisabled
import com.intellij.platform.lsp.api.lsWidget.LspClientWidgetItem
import dev.basedpython.pycharm.debug.dfa.ByDataFlowServer
import dev.basedpython.pycharm.env.ByLaunch
import dev.basedpython.pycharm.lang.dialect.BasedPythonProjectDetector
import dev.basedpython.pycharm.lsp.diagnostics.ByDiagnosticsSupport
import dev.basedpython.pycharm.run.test.ByTestCollection
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.inspections.rules.ByRuleConfiguration
import dev.basedpython.pycharm.inspections.rules.RuleOwner
import dev.basedpython.pycharm.settings.app.BasedPythonAppSettings
import dev.basedpython.pycharm.ui.log.BasedPythonLog
import dev.basedpython.pycharm.util.BasedPythonBundle
import org.eclipse.lsp4j.ClientCapabilities

private val LOG = Logger.getInstance("dev.basedpython.pycharm.lsp")

/**
 * Mirrors a language server's stderr into the "basedpython" tool window.
 *
 * The servers log to stderr (stdout carries the LSP protocol itself, so it must not be touched).
 * The platform already forwards that to idea.log, but the tool window has its own console, and
 * nothing was writing to it — which is why "Show Logs" opened an empty window.
 *
 * Attaching a listener is additive and does not consume the stream, so the platform's own reader is
 * unaffected.
 */
private fun BaseProcessHandler<*>.mirrorStderrTo(project: Project, serverName: String): BaseProcessHandler<*> {
    val log = BasedPythonLog.getInstance(project)
    addProcessListener(object : ProcessListener {
        override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
            if (outputType != ProcessOutputTypes.STDERR) return
            val text = event.text.trimEnd('\n', '\r')
            if (text.isBlank()) return
            log.serverOutput(serverName, text, isError = isServerError(text))
        }
    })
    return this
}

/** The servers prefix their own level; a panic has no level but is the thing most worth seeing. */
private fun isServerError(text: String): Boolean =
    text.contains(" ERROR ") || text.contains("panicked")

private val SUPPORTED_EXTENSIONS = setOf("by", "byi", "py", "pyi")

/** Extensions that are basedpython's own, whatever the surrounding project looks like. */
private val OWN_EXTENSIONS = setOf("by", "byi")

/**
 * A fragment injected into a string is not a source: the platform names it after its host with the
 * language's extension (`main.by.by`), but the servers know only the host file, and an offset in the
 * fragment is not one in the host. Their features are asked about the host instead, which the
 * platform falls back to when the fragment has nobody to ask.
 */
private fun VirtualFile.isBasedPythonSource(): Boolean = this !is VirtualFileWindow && extension in SUPPORTED_EXTENSIONS

/**
 * What the `by` server is given: python-ish sources, plus django templates, plus `api.lock`.
 *
 * A template is not python and is never read as one — the server checks it as the template it is —
 * but its completions, navigation and diagnostics all come from the same index as the project's
 * models, views and urls, so it is the same server that answers for it.
 *
 * `api.lock` is generated from the project's sources, and `by` is what generates it: given the
 * lockfile, `by` marks the first line where it differs from what the sources say now
 * (`stale-api-lock`), with a *Regenerate api.lock* fix, and asks to be asked again after any source
 * edit. Every file of that name goes, since only `by` knows which project root it belongs to; one
 * that is no project's lockfile gets nothing.
 */
internal fun VirtualFile.isByServerFile(): Boolean =
  this !is VirtualFileWindow && (isBasedPythonSource() || ByTemplateFiles.isTemplate(this) || name == API_LOCK)

/** The name `by` writes a project's API lockfile under, at the project's root. */
internal const val API_LOCK = "api.lock"

/**
 * Whether [file] is for [project]'s servers, rather than only another open project's.
 *
 * What a descriptor's `isSupportedFile` has to say besides the file's kind, because the platform
 * asks every server of every open project about a file: an edited, unsaved document is opened on
 * each running client whose descriptor supports it (`LspDocumentListener`, and
 * `LspDocumentSyncManager.openForOpenedOrUnsavedFiles` when a client starts), whichever project's
 * editor it is in. Answered by kind alone, editing a `.py` in one project sent its `didOpen` and
 * `didChange`s to `by` and `buff` in every other, which they read as part of their own project, and
 * `by` showed *ty encountered a problem* for each `didChange` it had no document for (measured in
 * the runIde sandbox, IU-263.7307.112, with three projects open).
 *
 * A project claims a file under one of its base directories, or one open in one of its editors: a
 * stub, a library's source or a scratch file opened there. A file another open project claims and
 * this one does not is that project's; one no project claims, whose edit nothing else would tell
 * a server about, is every project's, as it was.
 *
 * Kept to what holds steady while the file is being edited, because the platform remembers a "no"
 * for as long as the client runs (`LspClientImpl.unsupportedFilePaths`): opening another project's
 * file in this project's editor afterwards does not make this project's server sync it, until it
 * restarts.
 *
 * Takes no lock, and not the file index, which would place a library outside every base directory
 * but needs a read lock: [byServerFor] asks this from threads holding none.
 */
internal fun isProjectsFile(project: Project, file: VirtualFile): Boolean {
  if (claims(project, file)) return true
  val open = ProjectManager.getInstanceIfCreated()?.openProjects.orEmpty()
  return open.none { it !== project && !it.isDisposed && claims(it, file) }
}

private fun claims(project: Project, file: VirtualFile): Boolean =
  BaseProjectDirectories.getInstance(project).contains(file) ||
    project.basePath?.let { FileUtil.isAncestor(it, file.path, false) } == true ||
    FileEditorManager.getInstance(project).isFileOpen(file)

/**
 * Whether opening [file] should start a language server for [project].
 *
 * A `.by` file is ours no matter where it lives, so it always does. A `.py` file only does in a
 * project that carries a basedpython marker — otherwise a lone script in a Rust or JS repo would
 * spawn `by`, which is the "don't activate in non-python projects" complaint.
 */
private fun shouldServe(project: Project, file: VirtualFile): Boolean =
  file.extension in OWN_EXTENSIONS || BasedPythonProjectDetector.isBasedPythonProject(project)
// A django template takes the second branch: `.html` is the most common extension there is, so a
// template is only ever ours in a project that already carries a basedpython marker.

private fun splitArgs(raw: String): List<String> =
  raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

// region: `by` server (type checker + general LSP)

/**
 * The descriptor `by` is started from for [project], or `null` — after saying why — when it has no
 * binary to start.
 *
 * What a file being opened starts, and what [startByServer] starts when nothing has been opened.
 */
private fun byDescriptor(project: Project): ByLspServerDescriptor? {
  val launch = BasedPythonBinaries.launchBy(project)
  if (launch == null) {
    LOG.warn("`by` binary not found — not starting its language server")
    BasedPythonNotifications.warnBinaryMissing(project, "by")
    return null
  }
  return ByLspServerDescriptor(project, launch, splitArgs(BasedPythonSettings.getInstance(project).effectiveByExtraArgs))
}

/**
 * Asks the platform to start `by` for [project] if it is not running, for work that asks about the
 * whole project rather than about a file somebody opened. Returns why it cannot be started — turned
 * off in settings, or no binary — or `null` once the start has been asked for. The start itself is
 * the platform's and asynchronous; [awaitByServer] is what waits for it.
 */
internal fun startByServer(project: Project): String? {
  if (!BasedPythonSettings.getInstance(project).byEnabled) return BasedPythonBundle.message("by.start.disabled")
  val descriptor = byDescriptor(project) ?: return BasedPythonBundle.message("by.start.noBinary")
  LspClientManager.getInstance(project).ensureClientStarted(ByLspServerSupportProvider::class.java, descriptor)
  return null
}

/**
 * `testCollection`, `by`'s own setting for where `by/testItems` takes the tests from, when Settings'
 * *Collect tests with* chose its reading of the text; nothing otherwise, as pytest is `by`'s default.
 *
 * A request's `testCollection` is not enough for that: the setting decides whether `by` runs pytest's
 * collection in the background at all, and once one request has asked for pytest it collects from then
 * on. Sent only in requests, a project set to static still had `by collect-tests` import its test
 * modules each time one changed (measured with `by` from main at `34465044035d`: 514 ms after a test
 * file changed on disk), and typing a test changed nothing in the tree, as `by` sends
 * `by/testItemsChanged` for an edit only while the setting says static. Read at start, like every
 * option here; a change restarts the server ([dev.basedpython.pycharm.settings.BasedPythonSettingsEffects]).
 *
 * Left out rather than sent as `pytest`: a `by` from before the setting, 0.0.3 among them, shows *Received
 * unknown options during initialization* for it (measured), and such a `by` collects nothing either way.
 */
internal fun testCollectionOption(project: Project): Map<String, String> =
  when (BasedPythonSettings.getInstance(project).testCollection) {
    ByTestCollection.STATIC -> mapOf("testCollection" to ByTestCollection.STATIC.id)
    ByTestCollection.PYTEST -> emptyMap()
  }

internal class ByLspServerSupportProvider : LspIntegrationProvider {
  override fun fileOpened(project: Project, file: VirtualFile, clientStarter: LspClientStarter) {
    if (!file.isByServerFile()) return
    if (!shouldServe(project, file)) return
    val settings = BasedPythonSettings.getInstance(project)
    if (!settings.byEnabled) return
    // Resolved for the project, not for `file`. The descriptor is project-wide, so the platform
    // keeps whichever one started first and ignores the rest: resolving from the file's content
    // root would make the whole project's server run from the `.venv` of whichever module happened
    // to have a file opened first. One server serves every module, so it resolves the way the
    // project does.
    val descriptor = byDescriptor(project) ?: return
    clientStarter.ensureClientStarted(descriptor)
  }

  /** The `by` row in the language services popup; see [ByLspWidgetItem]. */
  override fun createWidgetItem(lspClient: LspClient, currentFile: VirtualFile?): LspClientWidgetItem =
    ByLspWidgetItem(lspClient, currentFile)
}

/**
 * Every kind of folding range `by` sends: LSP's three and basedpython's own, as `by`'s
 * `docs/basedpython/features/editor.md` lists them.
 */
private val FOLDING_RANGE_KINDS =
  listOf("imports", "region", "comment", "docstring", "function", "class", "string", "collection", "annotation")

internal class ByLspServerDescriptor(
  project: Project,
  private val launch: ByLaunch,
  private val extraArgs: List<String>,
) : LspClientDescriptor(project, "basedpython", *ByServerRoots.of(project)) {

  override fun isSupportedFile(file: VirtualFile): Boolean = file.isByServerFile() && isProjectsFile(project, file)

  /** Start/stop for [dev.basedpython.pycharm.lsp.reload.BasedPythonLspReloader] and the rest of [ByLspLifecycleListener.TOPIC]. */
  override val lspServerListener: LspServerListener =
    ByLspLifecycleListener.Broadcaster(ByLspLifecycle.getInstance(project), "by", ByProjectModelOptions.getInstance(project)::initialized)

  override fun createCommandLine(): GeneralCommandLine =
    GeneralCommandLine(buildList(2 + launch.prependArgs.size + extraArgs.size) {
      add(launch.exe.toString())
      addAll(launch.prependArgs)
      add("server")
      addAll(extraArgs)
    }).withEnvironment(launch.env).withWorkingDirectory(ByServerRoots.workingDirectory(project))

  override fun startServerProcess(): BaseProcessHandler<*> =
    super.startServerProcess().mirrorStderrTo(project, "by")

  /** Hears `workspace/inlayHint/refresh` for the hints this plugin draws, and `by`'s own notifications; see [ByLspClient]. */
  override fun createLsp4jClient(handler: LspServerNotificationsHandler): Lsp4jClient =
    ByLspClient(project, handler)

  /**
   * Which kinds of inlay hint `by` should bother computing.
   *
   * `by` has a switch per kind of hint it produces (`inlayHints.variableTypes`,
   * `inlayHints.inferredRaises`, …) and this is what turns off the ones set to "never": a hint
   * nobody will draw is better not inferred than inferred and dropped. Everything else stays on,
   * push-to-hint included — those hints are drawn from inlays built before the key goes down.
   *
   * Sent as initialization options rather than pushed later because `by` does not implement
   * `workspace/didChangeConfiguration` yet (its own VS Code extension restarts the server on these
   * settings for the same reason, and so does this plugin — see `BasedPythonLspReloader`).
   */
  /**
   * Adds `by/dataFlowAt`; see [dev.basedpython.pycharm.debug.dfa.ByDataFlowServer].
   *
   * LSP has no request whose shape fits "what does this program's own state settle about the code
   * below it" — an `inlayHint` carries a range and nowhere to put what a debugger saw — so it is a
   * protocol extension, which is what `lsp4jServerClass` is for.
   */
  override val lsp4jServerClass: Class<out org.eclipse.lsp4j.services.LanguageServer> =
    ByDataFlowServer::class.java

  /**
   * The platform's capabilities, with every kind of folding range `by` has listed: `by` sends a
   * kind of its own — a docstring, a function's body, a long string — only to a client that lists
   * it, and the folding builder folds each by default under its own option. The platform lists
   * `imports` and `region` only.
   *
   * And `experimental.languageInjection` while *Language injection* is on: it tells `by` that this
   * client injects the fragments `by/injections` reports, so `by` leaves such a string without its
   * `string` semantic token. The platform draws every semantic token above an injected fragment's
   * own highlighting, so with the token there the fragment was drawn in the string's green: a
   * `# language=javascript` string had JavaScript's background and none of its colours (measured
   * in PyCharm 263.7607 on `by` a110d7d8). With injection off nothing paints the fragment, and
   * `by` keeps the token.
   *
   * And `experimental.unreachableWithoutSemanticTokens`, always: it asks `by` to leave out the
   * semantic tokens inside a range it reports as unreachable. The platform draws such a range,
   * a hint tagged `Unnecessary`, as unused on the weak-warning layer, the same layer as every
   * semantic token, where the narrower highlighter's colour wins: `print(1)` under a `return`
   * greyed only its `(` and `)` (measured in PyCharm 263.7607 on `by` a110d7d8). Without tokens
   * the range is grey over the lexer's colours, as PyCharm greys unreachable code in a `.py`.
   *
   * And `experimental.unreachableSemanticTokenModifier`, always, which a `by` that knows it puts
   * first: the tokens inside an unreachable range are sent after all, every lexical token of it,
   * each with the `unreachable` modifier, and the hint gets the code `unreachable-code`. The tokens
   * are then drawn in their kinds' faded colours ([dev.basedpython.pycharm.editor.colors.ByUnreachableColors])
   * and the hint draws none of its own. A `by` that knows only the first leaves the tokens out, and
   * the range is grey, as before.
   */
  override val clientCapabilities: ClientCapabilities
    get() = super.clientCapabilities.apply {
      textDocument.foldingRange.foldingRangeKind.valueSet = FOLDING_RANGE_KINDS
      experimental = JsonObject().apply {
        if (BasedPythonSettings.getInstance(project).byLanguageInjection) addProperty("languageInjection", true)
        addProperty("unreachableWithoutSemanticTokens", true)
        addProperty("unreachableSemanticTokenModifier", true)
      }
    }

  override fun createInitializationOptions(): Any {
    val model = ByProjectModelOptions.getInstance(project).current()
    return mapOf(
      "inlayHints" to BasedPythonSettings.getInstance(project).inlayModes.serverOptions(),
      // Every file checked when a whole-project request asks — `workspace/diagnostic`, for
      // Problems | Project Errors, and `by/checkWorkspace`, for an inspection run. The mode costs
      // nothing until one is sent: it chooses which files a check reports, and the per-document
      // requests the editor sends answer the same in either mode. Always on rather than following
      // the setting, so turning the setting on needs no restart, and Inspect Code works without it.
      "diagnosticMode" to "workspace",
      // *Settings | Editor | General | Code Completion | Insert parentheses automatically*: `by`
      // completes a callable as its call — `total()`, the caret after the parentheses when it
      // takes no arguments — only while it is on. Read once, at start; BasedPythonLspReloader
      // restarts the server when it changes.
      // *Import a name with*, on basedpython's page and on *Editor | General | Auto Import*: how a
      // name is imported from a module the file imports nothing from yet, `from m import name` or
      // `import m`. Read at start too; importStyleRow restarts the servers when it changes.
      // *Settings | Editor | General | Code Completion | basedpython | Suggest importable names*:
      // whether completion offers names the file does not import yet, with the import. Read at
      // start; ByCodeCompletionOptions restarts the servers when it changes.
      // *Postfix templates*, on the same page: whether completion offers `by`'s `xs.for` and the
      // rest (`.await`, which is syntax, either way). Read at start, restarted on change, the same.
      "completions" to mapOf(
        "autoImport" to BasedPythonAppSettings.getInstance().suggestImportableNames,
        "completeFunctionParentheses" to EditorSettingsExternalizable.getInstance().isInsertParenthesesAutomatically,
        "importStyle" to BasedPythonSettings.getInstance(project).importStyle.id,
        "postfixTemplates" to BasedPythonAppSettings.getInstance().offerPostfixTemplates,
      ),
      // The rules the inspection profile changes from their defaults, a rule switched off as
      // `ignore`, above the project's own configuration; ByRuleConfiguration restarts the servers
      // when a profile change changes them.
      // And what the IDE excludes, as `src.exclude`, after the configuration file's own; see
      // ByProjectModelOptions, which restarts the servers when the roots change it, and adds the
      // source roots beside `configuration` for a `by` that takes them.
      "configuration" to buildMap {
        put("rules", ByRuleConfiguration.getInstance(project).current())
        if (model.exclude.isNotEmpty()) put("src", mapOf("exclude" to model.exclude))
      },
    ) + model.topLevel + testCollectionOption(project)
  }

  // `by` advertises: completion, hover, goto-def/decl/type-def, references, rename,
  // doc highlight, signature help, diagnostics, inlay hints, semantic tokens,
  // code actions, doc/workspace symbols, selection/folding range, type hierarchy.
  // Per-capability toggles (§142) let the user disable individual features;
  // inlay hints are rendered by the plugin itself (see `lsp.inlay.ByInlayHintsProvider`).
  override val lspCustomization: LspCustomization =
    ByCapabilityCustomization(project, BasedPythonSettings.getInstance(project))

  /** Disables only the `by` capabilities the user turned off in settings. */
  private class ByCapabilityCustomization(project: Project, private val s: BasedPythonSettings) : LspCustomization() {
    /** Not a toggle: `by`'s messages are written in markdown, and a tooltip is HTML. */
    override val diagnosticsCustomizer = ByDiagnosticsSupport(RuleOwner.BY)

    /** `by`'s completion, which smart completion leaves to `by/smartCompletion` — see [dev.basedpython.pycharm.lsp.completion.ByCompletionSupport]. */
    override val completionCustomizer
      get() = if (s.byCompletion) dev.basedpython.pycharm.lsp.completion.ByCompletionSupport else LspCompletionDisabled
    override val goToDefinitionCustomizer
      get() = if (s.byGoToDefinition) super.goToDefinitionCustomizer else LspGoToDefinitionDisabled
    override val goToTypeDefinitionCustomizer
      get() = if (s.byGoToDefinition) super.goToTypeDefinitionCustomizer else LspGoToTypeDefinitionDisabled
    override val findReferencesCustomizer
      get() = if (s.byFindReferences) super.findReferencesCustomizer else LspFindReferencesDisabled
    /**
     * Not the platform's LSP rename, which edits only the occurrence under the caret and ignores
     * *Specify refactoring options*: Shift+F6 in a `.by` file is
     * [dev.basedpython.pycharm.lsp.refactor.ByRenameHandler], which renames through the same
     * `by` requests the way a `.py` file renames. Off here, the platform's handler is never also
     * available on the same caret, which would make it ask which of the two to run.
     */
    override val renameCustomizer = LspRenameDisabled

    /**
     * `by`'s quick fixes as the platform attaches them to the diagnostics they fix, and none of its
     * other code actions: those are each an intention of the plugin's, named for what it does
     * ([dev.basedpython.pycharm.lsp.refactor.ByCodeActionIntentions]), where the platform would show
     * them all under one *LSP* entry of the settings and ask `by` for them a second time.
     */
    override val codeActionsCustomizer = object : LspCodeActionsSupport() {
      override val intentionActionsSupport: Boolean = false
    }
    override val semanticTokensCustomizer
      get() = if (s.bySemanticTokens) {
        dev.basedpython.pycharm.lsp.semantic.BasedPythonLspSemanticTokensSupport()
      } else {
        LspSemanticTokensDisabled
      }
    private val codeLenses = ByCodeLensSupport(project)

    /** `by`'s lenses, with the navigating ones navigated here rather than sent back to it. */
    override val codeLensCustomizer
      get() = if (s.byCodeLens) codeLenses else LspCodeLensDisabled
    /**
     * `by`'s document highlights, asked for in `.by` files too.
     *
     * The platform's [LspDocumentHighlightsSupport] only asks for plain-text and TextMate files,
     * on the assumption that a language with PSI highlights usages itself — and `.by`'s PSI is flat,
     * so nothing did: the toggle above switched a request that was never sent. `by` answers it for
     * symbols and for keywords, where it lights up an `if` with its `elif`s and `else`, a `def` with
     * its `return`s and a loop with its `break`s.
     */
    override val documentHighlightsCustomizer
      get() = if (s.byDocumentHighlight) ByDocumentHighlights else LspDocumentHighlightsDisabled
    override val signatureHelpCustomizer
      get() = if (s.bySignatureHelp) super.signatureHelpCustomizer else LspSignatureHelpDisabled
    /**
     * The platform's *is overridden*, *is implemented* and *is subclassed* icons, off: they are
     * [dev.basedpython.pycharm.lsp.supers.ByInheritorMarkers], drawn from the count the
     * *Inheritors* code vision already asks for. The platform's asked `documentSymbol`, then
     * `textDocument/implementation` for each method of a class with subclasses and
     * `prepareTypeHierarchy` + `typeHierarchy/subtypes` for each class, every edit once the document
     * had been still for a second: ~240 `implementation` and ~150 `subtypes` per quiet edit on
     * fastapi's `applications.py`.
     */
    override val inheritanceMarkersCustomizer: LspInheritanceMarkersCustomizer = LspInheritanceMarkersDisabled
    /**
     * Always off — and that is not the feature being switched off, only the platform's rendering
     * of it.
     *
     * The platform draws every LSP hint through `PresentationFactory.smallText`: the UI label font
     * at four-fifths of the editor size, in a rounded grey pill. `LspInlayHintCustomizer` offers no
     * way to change that, so the hints are fetched and drawn by `lsp.inlay.ByInlayHintsProvider`
     * instead, in the editor's own font. The three settings toggles moved with them.
     *
     * Costs nothing on the wire: the `inlayHint` *client capability* is advertised whatever this
     * returns (`LspClientCapabilities` sets it unconditionally), so `by` still answers the requests
     * the provider sends.
     */
    override val inlayHintCustomizer = LspInlayHintDisabled

    /**
     * Off: folding is [dev.basedpython.pycharm.editor.folding.ByFoldingBuilder], over the same
     * `textDocument/foldingRange`. The platform's asked once a file was in an editor and folded what
     * came back in passes after the first, the only one that folds by default.
     */
    override val foldingRangeCustomizer = LspFoldingRangeDisabled

    /**
     * `by`'s `textDocument/onTypeFormatting`, which the platform leaves off unless a customization
     * turns it on: typing the `:` that ends an `else`, `elif`, `except`, `finally` or a further
     * `case` header moves the clause out to the statement it continues, which is where Enter left
     * it one level too deep. Which statement that is, and whether the `:` ends the header at all, is
     * `by`'s parse.
     *
     * `by` triggers on `:` alone. The platform also runs on-type formatting from Enter when a server
     * lists `\n`, which `by` does not, so [dev.basedpython.pycharm.editor.smart.BasedPythonEnterHandler]
     * stays the only thing that indents a new line. The request goes out after the key's own
     * handling and its edit is applied only if nothing has been typed since, so a quick next key
     * leaves the clause where it is.
     */
    override val onTypeFormattingCustomizer = LspOnTypeFormattingSupport()

    /**
     * Document symbols for the Structure view and the File Structure popup, but not breadcrumbs:
     * those, and the sticky lines, diff headers and Recent Locations entries the same switch
     * controls, are [dev.basedpython.pycharm.editor.ByBreadcrumbsProvider], from `by`'s outline. The
     * platform's made a crumb and a sticky line of every symbol whatever its kind, so a multi-line
     * constant and each of a class's fields were pinned to the top of the editor.
     */
    override val documentSymbolCustomizer = object : LspDocumentSymbolSupport() {
      override val breadcrumbsSupport: Boolean = false
    }

    /**
     * `by`'s workspace symbols, each placed in its `containerName` and given a qualified name to
     * match a dotted query against — [dev.basedpython.pycharm.navigation.ByWorkspaceSymbols].
     */
    override val workspaceSymbolCustomizer = dev.basedpython.pycharm.navigation.ByWorkspaceSymbols
  }

  private object ByDocumentHighlights : LspDocumentHighlightsSupport() {
    override fun shouldAskServerForDocumentHighlights(psiFile: PsiFile): Boolean = true
  }
}

// endregion

// region: `buff` server (ruff fork — formatter / linter)
//
// An implementation detail of `by`, to be merged into it: it runs whenever `by` does, from the
// binary beside `by`'s ([BasedPythonBinaries.buffBeside]), and has no settings of its own but which
// of its features are on. Nothing names it to the user as a server of its own: not the settings
// pages, and not the Language Services widget, where `by`'s row stands for it.

/**
 * Starts `buff` for [project] with no file opened, as [startByServer] starts `by`: when `by` is
 * switched on and `buff` is beside it, or nothing, after saying it is missing. Not through the
 * platform's `startClientsIfNeeded`, which starts a server only for open files that are project
 * content.
 */
internal fun startBuffServer(project: Project) {
  if (!BasedPythonSettings.getInstance(project).byEnabled) return
  val launch = BasedPythonBinaries.launchBuff(project) ?: run {
    BasedPythonNotifications.warnBinaryMissing(project, BasedPythonBinaries.BIN_BUFF)
    return
  }
  LspClientManager.getInstance(project).ensureClientStarted(
    BuffLspServerSupportProvider::class.java,
    BuffLspServerDescriptor(project, launch),
  )
}

internal class BuffLspServerSupportProvider : LspIntegrationProvider {
  override fun fileOpened(project: Project, file: VirtualFile, clientStarter: LspClientStarter) {
    if (!file.isBasedPythonSource()) return
    if (!shouldServe(project, file)) return
    if (!BasedPythonSettings.getInstance(project).byEnabled) return
    // For the project rather than `file`, for the same reason as `by`'s above.
    val launch = BasedPythonBinaries.launchBuff(project)
    if (launch == null) {
      LOG.warn("`buff` binary not found beside `by` — skipping LSP startup for ${file.path}")
      BasedPythonNotifications.warnBinaryMissing(project, BasedPythonBinaries.BIN_BUFF)
      return
    }
    clientStarter.ensureClientStarted(BuffLspServerDescriptor(project, launch))
  }

  /**
   * No row in the Language Services status bar widget: `buff` is part of `by`, whose row stands for
   * both. The platform leaves out a client whose provider gives no item
   * (`LspIntegrationProvider.createWidgetItems` drops the nulls).
   */
  override fun createWidgetItem(lspClient: LspClient, currentFile: VirtualFile?): LspClientWidgetItem? = null
}

internal class BuffLspServerDescriptor(
  project: Project,
  private val launch: ByLaunch,
) : LspClientDescriptor(project, "buff", *ByServerRoots.of(project)) {

  override fun isSupportedFile(file: VirtualFile): Boolean = file.isBasedPythonSource() && isProjectsFile(project, file)

  /** Start/stop for [dev.basedpython.pycharm.lsp.reload.BasedPythonLspReloader] and the rest of [ByLspLifecycleListener.TOPIC]. */
  override val lspServerListener: LspServerListener = ByLspLifecycleListener.Broadcaster(ByLspLifecycle.getInstance(project), "buff")

  override fun createCommandLine(): GeneralCommandLine =
    GeneralCommandLine(buildList(2 + launch.prependArgs.size) {
      add(launch.exe.toString())
      addAll(launch.prependArgs)
      add("server")
    }).withEnvironment(launch.env).withWorkingDirectory(ByServerRoots.workingDirectory(project))

  override fun startServerProcess(): BaseProcessHandler<*> =
    super.startServerProcess().mirrorStderrTo(project, "buff")

  /**
   * The rules the inspection profile switches on or off against the default selection, as the
   * editor's `lint.extendSelect` and `lint.ignore`: `buff` applies an editor's selections after the
   * project's own (its default `configurationPreference`, `editorFirst`), so they stand above
   * `[tool.ruff.lint]` as `by`'s `configuration.rules` stand above `[tool.basedpython.rules]`. Read
   * once, at start; ByRuleConfiguration restarts the servers when a profile change changes them.
   */
  override fun createInitializationOptions(): Any {
    val selection = ByRuleConfiguration.getInstance(project).currentBuff()
    val lint = buildMap {
      if (selection.extendSelect.isNotEmpty()) put("extendSelect", selection.extendSelect)
      if (selection.ignore.isNotEmpty()) put("ignore", selection.ignore)
    }
    return mapOf("settings" to if (lint.isEmpty()) emptyMap() else mapOf("lint" to lint))
  }

  /**
   * Adds `buff/explainRule`, `buff/formatSettings` and `buff/formatSample`; see
   * [dev.basedpython.pycharm.lsp.ext.BuffServerExtensions].
   *
   * LSP has no request for "what does this rule mean" — a diagnostic's `codeDescription` is a URL,
   * which sends the reader to a browser for prose the server is already holding — nor for the
   * settings a document is formatted with, or for formatting a text that is no document, so they are
   * protocol extensions, which is what `lsp4jServerClass` is for.
   */
  override val lsp4jServerClass: Class<out org.eclipse.lsp4j.services.LanguageServer> =
    dev.basedpython.pycharm.lsp.ext.BuffLanguageServer::class.java

  // `buff` advertises formatting + code actions + hover + diagnostics + completion in `noqa` comments.
  // Everything the type-checker (`by`) handles better stays disabled; each of buff's
  // that is shown, but diagnostics, is user-gated (§142).
  override val lspCustomization: LspCustomization =
    BuffCapabilityCustomization(BasedPythonSettings.getInstance(project))

  private class BuffCapabilityCustomization(private val s: BasedPythonSettings) : LspCustomization() {
    // `buff`'s messages quote names in backticks the same way `by`'s do (it is a ruff fork), so
    // its tooltips are rendered the same way.
    override val diagnosticsCustomizer = ByDiagnosticsSupport(RuleOwner.BUFF)

    // Always-off (handled by `by`):
    override val goToDefinitionCustomizer = LspGoToDefinitionDisabled
    override val goToTypeDefinitionCustomizer = LspGoToTypeDefinitionDisabled
    override val findReferencesCustomizer = LspFindReferencesDisabled
    override val renameCustomizer = LspRenameDisabled
    override val signatureHelpCustomizer = LspSignatureHelpDisabled
    override val semanticTokensCustomizer = LspSemanticTokensDisabled
    override val inlayHintCustomizer = LspInlayHintDisabled
    override val documentHighlightsCustomizer = LspDocumentHighlightsDisabled
    override val documentSymbolCustomizer = LspDocumentSymbolDisabled
    override val foldingRangeCustomizer = LspFoldingRangeDisabled
    override val selectionRangeCustomizer = LspSelectionRangeDisabled
    override val typeHierarchyCustomizer = LspTypeHierarchyDisabled
    override val callHierarchyCustomizer = LspCallHierarchyDisabled
    override val codeLensCustomizer = LspCodeLensDisabled
    override val documentColorCustomizer = LspDocumentColorDisabled
    override val documentLinkCustomizer = LspDocumentLinkDisabled

    /**
     * Always off, and that is not formatting being switched off.
     *
     * The platform's LSP formatting sends `textDocument/formatting`, which is the formatter and
     * nothing else, and it claims a file ahead of any formatting service this plugin registers. So
     * *Reformat Code* laid the file out and left the imports where it found them.
     * [dev.basedpython.pycharm.editor.format.BuffFormattingService] owns the action instead, and
     * asks for the pass that sorts as well — it is gated on `buffFormatting` in its own `canFormat`.
     */
    override val formattingCustomizer = LspFormattingDisabled

    /**
     * Likewise: the platform's LSP optimize-imports sends `source.organizeImports`, which only
     * sorts, and *Optimize Imports* means sort **and** drop the unused.
     * [dev.basedpython.pycharm.format.BuffImportOptimizer] asks for the pass that does both.
     */
    override val optimizeImportsCustomizer = LspOptimizeImportsDisabled
    override val codeActionsCustomizer
      get() = if (s.buffCodeActions) super.codeActionsCustomizer else LspCodeActionsDisabled
    override val hoverCustomizer
      get() = if (s.buffHover) super.hoverCustomizer else LspHoverDisabled

    /**
     * The rule codes of a `# noqa:` comment, each documented as `buff rule` prints it. `buff` answers
     * an empty list everywhere else, so it adds nothing to `by`'s completion of code, and `by` answers
     * nothing among `noqa` codes: no position is offered items by both.
     */
    override val completionCustomizer
      get() = if (s.buffCompletion) super.completionCustomizer else LspCompletionDisabled
  }
}

// endregion
