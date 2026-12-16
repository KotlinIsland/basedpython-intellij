package dev.basedpython.pycharm.settings

import dev.basedpython.pycharm.run.test.ByTestCollection
import dev.basedpython.pycharm.run.test.ByTestRunnerChoice
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.xmlb.XmlSerializerUtil
import dev.basedpython.pycharm.debug.bpd.ByDebugBackend
import dev.basedpython.pycharm.lsp.inlay.ByHintKind
import dev.basedpython.pycharm.lsp.inlay.ByHintMode
import dev.basedpython.pycharm.lsp.inlay.ByHintModes
import dev.basedpython.pycharm.lsp.inlay.ByInlayCatalog
import dev.basedpython.pycharm.lsp.inlay.ByPushKey

/**
 * Project-level persistent settings for the basedpython plugin.
 *
 * Persisted to `.idea/basedpython.xml`. Null `byPath` means "autodetect" — see
 * [dev.basedpython.pycharm.lsp.BasedPythonBinaries]. `buff` has no path, switch or arguments of its
 * own: it runs beside `by`, as part of it. A file that still carries `buffPath`, `buffEnabled` or
 * `buffExtraArgs` from before loads without them.
 */
@Service(Service.Level.PROJECT)
@State(name = "BasedPythonSettings", storages = [Storage("basedpython.xml")])
class BasedPythonSettings : PersistentStateComponent<BasedPythonSettings.State> {

  data class State(
    var byPath: String? = null,
    /**
     * Whether `by`, and `buff` with it, runs in this project. Null until this project chooses, and
     * the IDE-wide default in [dev.basedpython.pycharm.settings.app.BasedPythonAppSettings] answers
     * until then.
     */
    var byEnabled: Boolean? = null,
    var byExtraArgs: String = "",
    /**
     * Apply every fix the project's lint configuration asks for when a document is saved.
     *
     * There is no companion "format on save": *Reformat code* and *Optimize imports* are rows the
     * platform already offers on the same page, and both reach `buff` for the files this plugin
     * owns, so this plugin only adds what they do not cover.
     */
    var fixAllOnSave: Boolean = false,
    /** Apply every fix the project's lint configuration asks for across the files being committed. */
    var fixAllOnCommit: Boolean = false,
    /** Stop a commit whose `api.lock` is stale, offering to regenerate it. */
    var checkApiLockOnCommit: Boolean = true,
    /** Offer, on the commit that ends a merge, rebase step or cherry-pick, to reconcile merged files' imports. */
    var reconcileMergeImportsOnCommit: Boolean = true,
    /** Offer git merge integration when the project is in a git work tree without it; *Don't ask again* turns it off. */
    var offerGitMergeIntegration: Boolean = true,
    /** Set git merge integration up once `by` runs and the project's repository exists: the New Project wizard's answer. */
    var enableGitMergeIntegration: Boolean = false,
    /**
     * The two toggles that came before the per-kind modes, kept as what an unset kind falls back
     * to: a project configured before this reads exactly as it did, its parameter-ish hints
     * following the first and everything else the second.
     */
    var inlayParameterHints: Boolean = true,
    var inlayTypeHints: Boolean = true,
    /**
     * When each kind of inlay hint is drawn, keyed by the name `by` gives that kind and valued by a
     * [dev.basedpython.pycharm.lsp.inlay.ByHintMode.id].
     *
     * A map rather than a field per kind because the kinds are the server's list, not this
     * plugin's: `by` grows one and the plugin should follow without a settings migration. A kind
     * that is not in the map has never been set and falls back as described above; a key this
     * plugin does not know is left alone rather than dropped, so a settings file written by a newer
     * plugin survives a round trip through an older one.
     */
    var inlayHintModes: MutableMap<String, String> = mutableMapOf(),
    /** The key held to show "on push" hints, as a [dev.basedpython.pycharm.lsp.inlay.ByPushKey.id]. */
    var inlayPushKey: String = "",
    /**
     * When true, the build directories are NOT excluded from indexing,
     * so a Python plugin (PyCharm, or IDEA with the Python plugin) provides full
     * native code intelligence on the transpiled `.py` files. Off by default to
     * keep `.by` files as the single source of truth and avoid duplicate symbols.
     */
    var indexGeneratedPython: Boolean = false,
    /**
     * Who owns `.py` files, as a [dev.basedpython.pycharm.lang.dialect.PyFileHandling.id].
     *
     * A `String` rather than the enum for the same reason as `ByCommonOptions.environment`: the
     * serializer would persist the constant name and throw on any value it cannot match, so a
     * settings file written by a newer plugin would fail to load instead of degrading.
     */
    var pyFileHandling: String = "",
    // ---- Per-server capability toggles (§142). All default-on. ----
    // `by` server capabilities:
    var byCompletion: Boolean = true,
    var byGoToDefinition: Boolean = true,
    var byFindReferences: Boolean = true,
    var byRename: Boolean = true,
    var bySemanticTokens: Boolean = true,
    var byCodeLens: Boolean = true,
    var byDocumentHighlight: Boolean = true,
    /**
     * Read a string `by` says holds another language as that language.
     *
     * Not an LSP capability like its neighbours — `by/injections` is a protocol extension and the
     * injecting is the plugin's — but the same kind of switch, and the one people reach for: an
     * editor that turns a string into html the moment a parameter is annotated somewhere else is a
     * surprise worth being able to turn off.
     */
    var byLanguageInjection: Boolean = true,
    var bySignatureHelp: Boolean = true,
    /**
     * Keep the Problems view's Project Errors tab listing what `by` finds in every file of the
     * project, open or not.
     *
     * Off by default, because it is not free: `by` checks every file rather than the open ones and
     * holds what it inferred about all of them, which measured 4.2 GB for an 8,664-file project
     * against 1.4 GB for `by check` over the same files. *Check Project* turns it on.
     */
    var byProjectDiagnostics: Boolean = false,
    /**
     * Draw what a stopped program's own state settles about the code below it.
     *
     * On by default. It costs a round trip to the debuggee on every stop and every step, made off
     * the EDT and dropped when the program moves on; a debugpy session answers it at once with
     * `unknown command`, and draws nothing.
     */
    var debuggerDataFlow: Boolean = true,
    /**
     * Show why basedpython-ui composables ran: the Recompositions tool window, and a label on
     * each composable that ran in the latest frame while the program is stopped.
     *
     * On by default, as data flow is. It costs one round trip per stop, and only a program with
     * a compose runtime has anything to answer — every other program is refused in one sentence
     * that is logged once and shown in the window. Needs the bpd backend; a debugpy session is
     * asked nothing.
     */
    var debuggerRecompositions: Boolean = true,
    /**
     * Which debugger drives a `.by` session — `bpd` or `debugpy`.
     *
     * A `String` rather than the enum for the same reason `pyFileHandling` is: the serializer
     * persists a constant's name and throws on one it cannot match, so a settings file written by
     * a newer plugin would fail to load instead of falling back. `ByDebugBackend.of` does the
     * falling back.
     */
    var debugBackend: String = "bpd",
    /**
     * [ByImportStyle.id] of how an auto-import brings in a name, sent as `by`'s
     * `completions.importStyle`. A `String` for the same reason as [debugBackend].
     */
    var importStyle: String = ByImportStyle.FROM.id,
    // `buff`'s capabilities, which the settings page lists among `by`'s features:
    var buffFormatting: Boolean = true,
    var buffCodeActions: Boolean = true,
    var buffHover: Boolean = true,
    /** The rule codes `buff` completes in a `# noqa:` comment; an older `buff`, which advertises no completion, is asked nothing. */
    var buffCompletion: Boolean = true,
    /**
     * [ByTestRunnerChoice.id] of what runs the project's tests: empty for what `by` says each project
     * uses. A `String` for the same reason as [debugBackend].
     */
    var testRunner: String = "",
    /**
     * [ByTestCollection.id] of where the test tree comes from: pytest's collection, or `by`'s reading
     * of the text. A `String` for the same reason as [debugBackend].
     */
    var testCollection: String = ByTestCollection.PYTEST.id,
  )

  private var state = State()

  override fun getState(): State = state
  override fun loadState(loaded: State) {
    XmlSerializerUtil.copyBean(loaded, state)
    // Return-type hints were stored under the plugin's name for them, which was never `by`'s: the
    // setting switched nothing, since `by` tags them, and reads its option as, `returnTypes`.
    state.inlayHintModes.remove("inferredReturnTypes")?.let { state.inlayHintModes.putIfAbsent("returnTypes", it) }
    // The catch-all for kinds the plugin did not know, which it no longer has: every kind is `by`'s.
    state.inlayHintModes.remove("other")
  }

  var byPath: String?
    get() = state.byPath
    set(value) { state.byPath = value }

  /** Whether the `by` server runs: this project's choice, or the IDE-wide default until it makes one. */
  var byEnabled: Boolean
    get() = dev.basedpython.pycharm.settings.app.BasedPythonDefaults.effectiveByEnabled(state.byEnabled)
    set(value) { state.byEnabled = value }

  var byExtraArgs: String
    get() = state.byExtraArgs
    set(value) { state.byExtraArgs = value }

  var fixAllOnSave: Boolean
    get() = state.fixAllOnSave
    set(value) { state.fixAllOnSave = value }

  var fixAllOnCommit: Boolean
    get() = state.fixAllOnCommit
    set(value) { state.fixAllOnCommit = value }

  var checkApiLockOnCommit: Boolean
    get() = state.checkApiLockOnCommit
    set(value) { state.checkApiLockOnCommit = value }

  var reconcileMergeImportsOnCommit: Boolean
    get() = state.reconcileMergeImportsOnCommit
    set(value) { state.reconcileMergeImportsOnCommit = value }

  var offerGitMergeIntegration: Boolean
    get() = state.offerGitMergeIntegration
    set(value) { state.offerGitMergeIntegration = value }

  var enableGitMergeIntegration: Boolean
    get() = state.enableGitMergeIntegration
    set(value) { state.enableGitMergeIntegration = value }

  var inlayParameterHints: Boolean
    get() = state.inlayParameterHints
    set(value) { state.inlayParameterHints = value }

  var inlayTypeHints: Boolean
    get() = state.inlayTypeHints
    set(value) { state.inlayTypeHints = value }

  /**
   * The mode [kind] is on: what the settings file says, or what the toggle that covered it before
   * the modes existed said.
   */
  fun inlayMode(kind: ByHintKind): ByHintMode =
    ByHintMode.resolve(state.inlayHintModes[kind.setting], legacyInlayMode(kind))

  fun setInlayMode(kind: ByHintKind, mode: ByHintMode) {
    if (kind.isUntagged) return
    state.inlayHintModes[kind.setting] = mode.id
  }

  /**
   * Which of the two old toggles covered [kind].
   *
   * They were "parameter name hints" and "variable type hints", and between them they switched
   * everything `by` sent: the hints it sends as LSP parameters went with the first and the rest with
   * the second, whatever they actually were.
   */
  private fun legacyInlayMode(kind: ByHintKind): ByHintMode =
    ByHintMode.of(if (kind.setting in LEGACY_PARAMETER_HINTS) state.inlayParameterHints else state.inlayTypeHints)

  /**
   * Every kind's mode at once, which is how the hints collector and the server config read them: each
   * kind that has a mode, and each the last catalog named, so a kind that only the legacy toggles
   * switched off is still off.
   */
  val inlayModes: ByHintModes
    get() {
      val known = ByInlayCatalog.getInstance().catalog?.sourceKinds.orEmpty().map { it.setting }
      val keys = (known + state.inlayHintModes.keys + LEGACY_PARAMETER_HINTS).filter { it.isNotEmpty() }.toSet()
      return ByHintModes(keys.associateWith { inlayMode(ByHintKind(it)) }, known)
    }

  var inlayPushKey: ByPushKey
    get() = ByPushKey.fromId(state.inlayPushKey)
    set(value) { state.inlayPushKey = value.id }

  var indexGeneratedPython: Boolean
    get() = state.indexGeneratedPython
    set(value) { state.indexGeneratedPython = value }

  /** [State.pyFileHandling] as an enum. Not serialised — the string is the persisted form. */
  var pyFileHandling: dev.basedpython.pycharm.lang.dialect.PyFileHandling
    get() = dev.basedpython.pycharm.lang.dialect.PyFileHandling.fromId(state.pyFileHandling)
    set(value) {
      state.pyFileHandling =
        if (value == dev.basedpython.pycharm.lang.dialect.PyFileHandling.AUTO) "" else value.id
    }

  /** [State.importStyle] as an enum. Not serialised — the string is the persisted form. */
  var importStyle: ByImportStyle
    get() = ByImportStyle.fromId(state.importStyle)
    set(value) { state.importStyle = value.id }

  // ---- Per-server capability toggles (§142) ----

  var byCompletion: Boolean
    get() = state.byCompletion
    set(value) { state.byCompletion = value }
  var byGoToDefinition: Boolean
    get() = state.byGoToDefinition
    set(value) { state.byGoToDefinition = value }
  var byFindReferences: Boolean
    get() = state.byFindReferences
    set(value) { state.byFindReferences = value }
  var byRename: Boolean
    get() = state.byRename
    set(value) { state.byRename = value }
  var bySemanticTokens: Boolean
    get() = state.bySemanticTokens
    set(value) { state.bySemanticTokens = value }
  var byCodeLens: Boolean
    get() = state.byCodeLens
    set(value) { state.byCodeLens = value }
  var byDocumentHighlight: Boolean
    get() = state.byDocumentHighlight
    set(value) { state.byDocumentHighlight = value }
  var byLanguageInjection: Boolean
    get() = state.byLanguageInjection
    set(value) { state.byLanguageInjection = value }
  var bySignatureHelp: Boolean
    get() = state.bySignatureHelp
    set(value) { state.bySignatureHelp = value }
  var byProjectDiagnostics: Boolean
    get() = state.byProjectDiagnostics
    set(value) { state.byProjectDiagnostics = value }
  var debuggerDataFlow: Boolean
    get() = state.debuggerDataFlow
    set(value) { state.debuggerDataFlow = value }
  var debuggerRecompositions: Boolean
    get() = state.debuggerRecompositions
    set(value) { state.debuggerRecompositions = value }
  var debugBackend: ByDebugBackend
    get() = ByDebugBackend.of(state.debugBackend)
    set(value) { state.debugBackend = ByDebugBackend.settingFor(value) }
  var testRunner: ByTestRunnerChoice
    get() = ByTestRunnerChoice.of(state.testRunner)
    set(value) { state.testRunner = value.id }
  var testCollection: ByTestCollection
    get() = ByTestCollection.of(state.testCollection)
    set(value) { state.testCollection = value.id }
  var buffFormatting: Boolean
    get() = state.buffFormatting
    set(value) { state.buffFormatting = value }
  var buffCodeActions: Boolean
    get() = state.buffCodeActions
    set(value) { state.buffCodeActions = value }
  var buffHover: Boolean
    get() = state.buffHover
    set(value) { state.buffHover = value }
  var buffCompletion: Boolean
    get() = state.buffCompletion
    set(value) { state.buffCompletion = value }

  // ---- Effective values: project value, else IDE-wide default (see settings.app) ----

  /** `by` path: project value, or the application-level default, or null (autodetect). */
  val effectiveByPath: String?
    get() = dev.basedpython.pycharm.settings.app.BasedPythonDefaults.effectiveByPath(state.byPath)

  val effectiveByExtraArgs: String
    get() = dev.basedpython.pycharm.settings.app.BasedPythonDefaults.effectiveByExtraArgs(state.byExtraArgs)

  companion object {
    /**
     * The kinds the old "parameter hints" toggle covered — the ones `by` sends as LSP parameters — so
     * a settings file from before the per-kind modes carries over; every other kind was a "type hint".
     */
    private val LEGACY_PARAMETER_HINTS = setOf(
      "callArgumentNames", "implicitParameters", "implicitSelf", "implicitArguments", "inheritedParameterDefaults",
    )

    @JvmStatic
    fun getInstance(project: Project): BasedPythonSettings = project.service()
  }
}
