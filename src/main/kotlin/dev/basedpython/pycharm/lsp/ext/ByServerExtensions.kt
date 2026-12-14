package dev.basedpython.pycharm.lsp.ext

import com.google.gson.JsonObject
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.DocumentDiagnosticParams
import org.eclipse.lsp4j.DocumentSymbolParams
import org.eclipse.lsp4j.FoldingRangeRequestParams
import org.eclipse.lsp4j.FormattingOptions
import org.eclipse.lsp4j.ImplementationParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ReferenceParams
import org.eclipse.lsp4j.RenameParams
import org.eclipse.lsp4j.SemanticTokensParams
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.WorkspaceDiagnosticParams
import org.eclipse.lsp4j.WorkspaceDiagnosticReport
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest
import java.util.concurrent.CompletableFuture

// ---------------------------------------------------------------------------
// `by`
// ---------------------------------------------------------------------------

/**
 * The requests `by` answers that LSP has no shape for.
 *
 * Declared as lsp4j protocol extensions and reached through
 * `LspClientDescriptor.lsp4jServerClass`, which is the supported way to add a request the base
 * protocol does not define.
 *
 * Each of these was a subprocess once, and that is what they have in common. A subprocess reads the
 * file, and an editor's copy of a file is the buffer — so it answered about the last save rather
 * than about what is on screen. It also resolves the project's configuration by a route the editor
 * does not use, and can disagree with the diagnostics in the same window about what the file means.
 */
interface ByServerExtensions {

    /**
     * The python a document lowers to, or the basedpython a python file reverses into.
     *
     * A `null` answer means the server declined — the document is not one it serves. A response
     * carrying [ByTranspileResponse.error] means it looked and the source does not lower yet, which
     * is an ordinary state for a file being edited rather than a failure of the request.
     */
    @JsonRequest("by/transpile")
    fun transpile(args: ByTranspileParams): CompletableFuture<ByTranspileResponse?>

    /** What one of the type checker's rules means, or `null` if this server does not own it. */
    @JsonRequest("by/explainRule")
    fun explainRule(args: ByExplainRuleParams): CompletableFuture<ByRuleExplanation?>

    /**
     * Every basedpython-specific construct the document uses, and what each lowers to.
     *
     * Answered off the parse tree the transpiler itself runs on, which is why it is asked of the
     * server rather than worked out here: recognising these from the source text means a regex per
     * construct, and a regex cannot tell an operator from the same characters in a string or a
     * comment, nor keep up with a language that grows one.
     */
    @JsonRequest("by/explainTranspilation")
    fun explainTranspilation(
        args: ByExplainTranspilationParams,
    ): CompletableFuture<List<ByTranspilationNote>?>

    /**
     * What every edited file's slot in a running build's tree should now contain, and the one
     * `_by_sourcemap.py` describing them together.
     *
     * Asked of the server rather than of `by` on the command line, and the reason is measured: a
     * full build of a 97-file project takes 24.9 seconds, of which `by check` is 8.5. A subprocess
     * would pay project discovery and that whole check on every press of a button. The server has
     * already paid both — it holds the project database, warm — so what is left is the edit's emit.
     *
     * It **writes nothing**. The answer is the bytes and where they go, and the caller writes them,
     * because the caller is the only one that can undo that write together with the debugger
     * request that follows it.
     *
     * A response carrying [ByRestage.refusals] means it looked and would not: a tree built by a
     * different `by`, a `--compiled` build whose modules are native extensions with no `__code__` to
     * assign, a document with no file behind it, or a file that does not check.
     */
    @JsonRequest("by/transpileForBuild")
    fun transpileForBuild(args: ByTranspileForBuildParams): CompletableFuture<ByRestage?>

    /**
     * Every saved `.by` module of an edit transpiled again into the run directory of a program
     * `by run --in-place` runs, as `by retranspile RUN_DIR FILE…` does it, with the configuration, the
     * environment and the `PYTHONPATH` the run recorded and out of the files on disk — the sibling of
     * [transpileForBuild] for a run with no staged tree to rewrite.
     *
     * One answer for each document, in their order, each as `by retranspile` prints it: a module
     * transpiled again (`key`, `byPath`, `lines`, `columns`, `digests`, `packages`), which a debugger
     * is handed as it came, or why not (`refused`, `diagnostics`) — the server answers a module that
     * does not parse, and a file that is no basedpython source, as refused. `by retranspile` answers
     * a directory asked about with whether it is a package (`package`, `tree`); nothing here asks
     * about one. Kept as the server's own json rather than read
     * into a class here, because bpd is handed each entry exactly as `by` wrote it and refuses a field
     * it does not know: the plugin reads which shape an entry is and passes it on untouched.
     */
    @JsonRequest("by/retranspile")
    fun retranspile(args: ByRetranspileParams): CompletableFuture<List<JsonObject>?>

    /**
     * Which assignments share an `=` column, so that drawing inlay hints does not take the column
     * apart — see [dev.basedpython.pycharm.lsp.inlay.ByAlignment].
     *
     * **Why not `textDocument/inlayHint`.** That request can only answer *about hints*, and the
     * lines that matter most here are the ones with no hint at all: in
     *
     * ```
     * a     = [1, 2]
     * basdf = 1
     * ```
     *
     * it is `basdf` that has to move, and `basdf` gets no hint, because `by` suppresses the type of
     * a bare literal. There is nowhere in an inlay hint reply to hang a line that has no hint.
     *
     * **Why the server at all.** Whether a run of assignments is a block the author aligned is a
     * question about the source — which statements are siblings, where a suite ends, what is an
     * assignment and what merely looks like one — and the server is holding the parse. Recovering
     * that from the document text means a regex, and a regex cannot tell an `=` in code from one in
     * a string. What the server deliberately does *not* decide is how wide anything ends up: only
     * the client knows which hints are on screen this instant.
     *
     * A `null` answer means the server declined — language services or every hint kind are off.
     */
    @JsonRequest("by/alignmentGroups")
    fun alignmentGroups(args: ByAlignmentGroupsParams): CompletableFuture<List<ByAlignmentGroup>?>

    /**
     * Where this document holds a fragment of another language, and which language each is in —
     * see [dev.basedpython.pycharm.lsp.inject.BasedPythonLanguageInjector].
     *
     * **Why the server.** Which language a string is written in is a question about the program,
     * not about the text: the marker may be a comment on the statement above it, or the annotation
     * on a parameter in another module, reached through a function that only hands the value on.
     * The first of those an editor could find for itself; the other two need the resolved project
     * the diagnostics in the same window came from, and re-deriving them here would mean the plugin
     * carrying its own half-answer to a question `by` answers exactly.
     *
     * **Why not `textDocument/semanticTokens`.** A semantic token colours a span with one of a
     * fixed set of kinds. This has to name a language the server has never heard of and that only
     * the editor can act on.
     *
     * A `null` answer means the server declined — language services are off, or the document is not
     * one it serves. An **empty** list is the ordinary answer for a file with no fragments in it.
     */
    @JsonRequest("by/injections")
    fun injections(args: ByInjectionsParams): CompletableFuture<ByInjectionsResponse?>

    /**
     * Where a path stands in its project's build: the directory `by build` writes, the file a
     * source is written to, the source a generated file came from — see
     * [dev.basedpython.pycharm.lsp.build.ByBuildOutputs].
     *
     * **Why the server.** The layout is the build's, and only the build knows which files it
     * carries: the directory is `build/`, which mirrors the project — a src-layout project's
     * `src/pkg/main.by` is written to `build/src/pkg/main.py`, and `_by_launch.py` beside it puts the
     * module roots on `sys.path` — and an older `by` laid it out by the *module* tree instead
     * (`build/pkg/main.py`). The server holds the same project database, module roots and file set
     * the build reads, so its answer is the build's, whichever layout that is.
     *
     * Not a document request: a directory, or a generated file the editor has never opened, is
     * asked about as often as a source.
     *
     * A `null` answer means no project in the session holds the path.
     */
    @JsonRequest("by/buildOutput")
    fun buildOutput(args: ByBuildOutputParams): CompletableFuture<ByBuildOutput?>

    /**
     * How a module runs as a program: its top-level `main` as the transpiler reads it, and its
     * hand-written `__main__` guards — see [dev.basedpython.pycharm.run.model.ByProgramModel].
     *
     * **Why the server.** Which `main` counts, whether the module already calls it, which parameters
     * the command line fills and how each is spelled are decisions of the transpiler pass that
     * generates the entry point and its argument parser. The answer is that pass's own reading, so it
     * cannot drift from what `by run` then does — as a regex over the source did, on a generic
     * `def main[T](…)` and on a `main(` at the start of a docstring line.
     *
     * Asked by file URI rather than by open document: a run configuration names a module, and the
     * file behind it is usually not open. A `null` answer means no project holds the file.
     */
    @JsonRequest("by/entryPoint")
    fun entryPoint(args: ByEntryPointParams): CompletableFuture<ByEntryPointResponse?>

    /**
     * The tests of one file, or of every file of every project: what `by`'s last pytest collection
     * found where `testCollection` is `pytest` (it collects in the background, in a trusted workspace
     * only, since collecting imports every test module and so runs the project's code), else its
     * static model of pytest's collection rules. The plugin never collects itself.
     *
     * **Why not `textDocument/documentSymbol`.** Whether a declaration is collected depends on
     * nesting, inheritance, constructors and fixtures — not on anything a symbol outline carries.
     */
    @JsonRequest("by/testItems")
    fun testItems(args: ByTestItemsParams): CompletableFuture<ByTestItemsResponse?>

    /**
     * What the last pytest collection of a project wrote and how it ran, for the *basedpython Tests*
     * window's *View Collection Output*: `by`'s own staging output and pytest's, in the order written.
     *
     * Always asked with a `uri`: without one `by` answers for its first project, which in a workspace
     * of several is not the one the tree is showing. `null` before any collection of that project has
     * finished, and for a `uri` no project holds; not advertised, like the other `by/` requests. The
     * contract is `editor.md`'s *what the collection wrote*.
     */
    @JsonRequest("by/testCollectionOutput")
    fun testCollectionOutput(args: ByTestCollectionOutputParams): CompletableFuture<ByTestCollectionOutput?>

    /**
     * Has pytest collect the tests again at once, ending a collection already running, and answers once
     * that collection, or one that took its place, has finished: with what `by/testItems` answers for
     * every file, the tests as pytest collected them, even where `by/testItems` reads them from the text.
     * `null` for a `uri` no project holds. Without a `uri` every project is collected. No time limit:
     * the client cancels it. Advertised as [dev.basedpython.pycharm.lsp.ByExperimental.COLLECT_TESTS];
     * the contract is `editor.md`'s *collecting again*.
     */
    @JsonRequest("by/collectTests")
    fun collectTests(args: ByCollectTestsParams): CompletableFuture<ByTestItemsResponse?>

    /**
     * The module names `by run` runs each project file under, the project's configured `run.main`,
     * and optionally one name resolved to its file — all as `by run` itself resolves them.
     */
    @JsonRequest("by/runModules")
    fun runModules(args: ByRunModulesParams): CompletableFuture<ByRunModulesResponse?>

    /**
     * A document's block structure and string literals, as the parser reads them — see
     * [dev.basedpython.pycharm.lsp.outline.ByOutlines].
     *
     * **Why the server.** Which line opens a suite, which `else` belongs to which statement, where
     * a string's escapes are and how much indentation basedpython strips from it are all decided
     * by the parser and the transpiler. Every scanner this plugin carried to answer them from the
     * text answered some of them differently: `match: int = 1` read as a match statement, a `"`
     * toggled with no regard for escapes, a margin drawn on a docstring nothing is stripped from.
     *
     * **Why not the standard requests.** `foldingRange` and `selectionRange` give ranges without
     * saying which is a header or a suite, and semantic tokens cannot overlap, which an
     * interpolation's tokens inside its braces do. The keyword pairs a caret lights up *are* a
     * standard request, `textDocument/documentHighlight`, and are asked for there.
     *
     * A `null` answer means the server declined — language services are off, or the document is a
     * notebook or a template.
     */
    @JsonRequest("by/syntaxOutline")
    fun syntaxOutline(args: BySyntaxOutlineParams): CompletableFuture<BySyntaxOutlineResponse?>

    /**
     * The superclass members a class member overrides — see
     * [dev.basedpython.pycharm.lsp.supers.BySupers].
     *
     * **Why the server.** What a member overrides is the override checks' answer: which bases count,
     * which declarations along the MRO a member is compared with, what a `private` member or a
     * synthesized one does. `by` answers it from the checks' own walk, so Go to Super goes to exactly
     * what `invalid-method-override` holds the member to.
     *
     * **Why not the standard requests.** `textDocument/implementation` goes the other way, from a
     * member to the members that override it, and `typeHierarchy/supertypes` answers about classes,
     * not their members.
     *
     * A `null` answer means no class member is declared at the position; an **empty** list is a
     * member that overrides nothing. A `by` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/superMembers")
    fun superMembers(args: BySuperMembersParams): CompletableFuture<List<BySuperMember>?>

    /**
     * Every class member of a document that overrides something, each with what `by/superMembers`
     * answers for it — see [dev.basedpython.pycharm.lsp.supers.ByOverridingMarkers], which draws
     * the gutter's *overrides* and *implements* icons from it.
     *
     * **Why one request for the document.** The icons are drawn on every highlighting pass, so
     * `by/superMembers` per member would be a request per member per pass, most of them answered
     * with an empty list. `by` answers this from the same code in one pass over the document.
     *
     * A `null` answer means the server declined — language services are off, or the document is not
     * one it answers for. An **empty** list is a document none of whose members overrides anything.
     * A `by` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/documentSuperMembers")
    fun documentSuperMembers(args: ByDocumentSuperMembersParams): CompletableFuture<List<ByOverridingMember>?>

    /**
     * The methods the class at a position inherits and could override, the abstract ones — those it
     * has to implement — marked, each with the declaration `by/overrideMembers` writes for it — see
     * [dev.basedpython.pycharm.lsp.supers.ByOverrideMembers], behind Override Methods (Ctrl+O) and
     * Implement Methods (Ctrl+I).
     *
     * **Why not a code action.** A code action's edit is worked out before anything is picked, and
     * here the edit is what the user picks from this list.
     *
     * A `null` answer means there is no class at the position, or the server declined. A `by` from
     * before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/overridableMembers")
    fun overridableMembers(args: ByOverridableMembersParams): CompletableFuture<ByOverridableMembers?>

    /**
     * The declarations overriding the members picked from `by/overridableMembers`, written the way
     * basedpython writes them, as edits — with the imports they need — and the first one's body,
     * where the caret goes. `null` when none of them is a member the class could override.
     */
    @JsonRequest("by/overrideMembers")
    fun overrideMembers(args: ByOverrideMembersParams): CompletableFuture<ByOverrideMembers?>

    /**
     * The expression a debugger evaluates for a position: on `d` in `a.b[c].d`, all of `a.b[c].d` —
     * see [dev.basedpython.pycharm.debug.ByDapEvaluator], which a stopped session's value tooltip,
     * *Evaluate Expression* and *Quick Evaluate* start from.
     *
     * A `null` answer means there is nothing to evaluate there: a literal, an operator, a keyword, a
     * comment, or a name a `def`, a class, an import or a keyword argument declares. A `by` from
     * before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/evaluatableExpression")
    fun evaluatableExpression(args: ByEvaluatableExpressionParams): CompletableFuture<ByEvaluatableExpression?>

    /**
     * Each declaration of a document — its classes and functions, and the methods and properties of
     * those classes — with how many places use it and how many classes subclass it or members
     * override it: the code vision above each one, drawn by
     * [dev.basedpython.pycharm.lsp.vision.ByUsagesCodeVisionProvider] and
     * [dev.basedpython.pycharm.lsp.vision.ByInheritorsCodeVisionProvider].
     *
     * **Why not `textDocument/codeLens`.** The platform asks for a document's lenses again only when
     * that document changes, so a count would stay as it was while another file gained or lost a
     * usage; and it draws every lens under the one *LSP Code Lens* setting. These are drawn on every
     * highlighting pass instead, under the *Usages* and *Inheritors* settings Java, Kotlin and Python
     * share. Each count is what `textDocument/references` or `textDocument/implementation` answers at
     * the declaration, from the same code, which is what a click on it asks.
     *
     * Only the [ByDocumentUsageCountsParams.counts] named are worked out: each is a search of the
     * workspace per declaration. A `null` answer means the server declined — language services are
     * off, or the document is not one it answers for. A `by` from before the request answers
     * `MethodNotFound`.
     */
    @JsonRequest("by/documentUsageCounts")
    fun documentUsageCounts(args: ByDocumentUsageCountsParams): CompletableFuture<List<ByDeclarationUsages>?>

    /**
     * What a stub and the module it describes have to do with each other, from either side: whether
     * the document is a stub with a runtime module or a runtime module with a stub, which file or
     * files are the other side, and for each declaration of the document that has a counterpart
     * there, where that counterpart is — what the gutter's stub icons, Go to Related Symbol and the
     * jump to the other module are drawn from
     * ([dev.basedpython.pycharm.lsp.counterparts.ByCounterparts]).
     *
     * `null` when the document is neither, or is not one the server answers for. A `by` from before
     * the request answers `MethodNotFound`.
     */
    @JsonRequest("by/documentCounterparts")
    fun documentCounterparts(args: ByDocumentCounterpartsParams): CompletableFuture<ByDocumentCounterparts?>

    /**
     * Every file of the workspace checked, answered as soon as the check is done.
     *
     * The same parameters and report as `workspace/diagnostic`, which `by` long-polls: a request
     * whose answer the client already has — no file changed, or no file has anything wrong — is
     * held open until that stops being so. That keeps a problems list current, and it is what
     * [dev.basedpython.pycharm.lsp.diagnostics.ByProjectDiagnostics] uses. An inspection run asks
     * once and needs the answer, including "nothing", so it asks this instead.
     *
     * Refused with an error, rather than answered empty, when the server is not checking the
     * workspace at all.
     */
    @JsonRequest("by/checkWorkspace")
    fun checkWorkspace(params: WorkspaceDiagnosticParams): CompletableFuture<WorkspaceDiagnosticReport?>

    /**
     * The dotted name a file or a directory is imported by — see
     * [dev.basedpython.pycharm.navigation.ByQualifiedNameProvider].
     *
     * **Why the server.** The name is the module resolver's: which search path the file is under, a
     * src layout's `src/` included, and whether resolution reaches the file at all. A name worked out
     * here from the path relative to some root agrees with it only until a project has two roots.
     *
     * A `null` answer is a path nothing is imported from. A `by` from before the request answers
     * `MethodNotFound`.
     */
    @JsonRequest("by/moduleName")
    fun moduleName(args: ByModuleNameParams): CompletableFuture<String?>

    /**
     * What the name at a position declares or refers to: its kind, its name, its dotted name, and
     * where it is declared — for Copy Reference and for naming what a usage search searched for.
     *
     * **Why the server.** Which declaration a use refers to is resolution, and a dotted name is the
     * module resolver's name for the file plus the classes the declaration is made in. A `.by` file's
     * PSI has neither.
     *
     * A `null` answer is a position on no name, or on a name whose definitions declare different
     * things; `qualifiedName` is `null` for a name local to a function. A `by` from before the
     * request answers `MethodNotFound`.
     */
    @JsonRequest("by/declaration")
    fun declaration(args: ByDeclarationParams): CompletableFuture<ByDeclaration?>

    /**
     * The class a dotted type name names, `pkgx.model.Box.Meta`, described as [declaration] describes
     * one — for a debugger's *Jump to Type Source*, which knows a value's type only by its module and
     * qualified name and has no position in a document to ask [declaration] about.
     *
     * **Why the server.** The name is resolved as an import of it would be, through submodules and
     * re-exports to the class's source, or its stub where it has none: `builtins.int` answers
     * `builtins.byi`. That is the module resolver's work.
     *
     * A `null` answer is a name that reaches no class, `make.<locals>.Local` among them. A `by` from
     * before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/typeDeclaration")
    fun typeDeclaration(args: ByTypeDeclarationParams): CompletableFuture<ByDeclaration?>

    /**
     * `textDocument/rename`'s answer, from the same code, with the renames that go with it — the
     * methods that override a renamed method, the same parameter of each, the module a renamed class
     * is named after — as change annotations the user confirms: each such edit an `AnnotatedTextEdit`,
     * and a module's move an annotated `RenameFile`, under a `ChangeAnnotation` with
     * `needsConfirmation`, one label per group. A request of its own because lsp4j reads every
     * `AnnotatedTextEdit` of `textDocument/rename` as a plain `TextEdit` and drops its
     * `annotationId` (its `TextEditListAdapter`), and the response type of a method is fixed by its
     * name, so the answer is taken as JSON and read by
     * [dev.basedpython.pycharm.lsp.refactor.ByAnnotatedRename]. Asked only of a `by` that advertises
     * `experimental.renameChangeAnnotations`.
     */
    @JsonRequest("by/rename")
    fun annotatedRename(args: ByNamedRenameParams): CompletableFuture<com.google.gson.JsonElement?>

    /**
     * Why `textDocument/rename` would refuse [ByCheckNameParams.newName] for the symbol at a position
     * — a python name is an identifier that is not a keyword, a django name any text — or `null` when
     * it would take it. Asked by [dev.basedpython.pycharm.lsp.refactor.ByRenameNames] as the name is
     * typed, of a `by` that advertises `experimental.checkName`.
     */
    @JsonRequest("by/checkName")
    fun checkName(args: ByCheckNameParams): CompletableFuture<ByCheckNameResult?>

    /**
     * Names the symbol at a position could be renamed to, best first. Asked by
     * [dev.basedpython.pycharm.lsp.refactor.ByRenameNames] of a `by` that advertises
     * `experimental.nameSuggestions`.
     */
    @JsonRequest("by/nameSuggestions")
    fun nameSuggestions(args: ByNameSuggestionsParams): CompletableFuture<ByNameSuggestionsResult?>

    /**
     * The boolean variable, parameter or function at a position that Invert Boolean would invert:
     * its [ByPreparedInvertBoolean.name], the [ByPreparedInvertBoolean.range] of that name and the
     * name `by` proposes for the inverted one; `null` where there is nothing to invert. Asked by
     * [dev.basedpython.pycharm.lsp.refactor.ByInvertBoolean] of a `by` that advertises
     * `experimental.invertBoolean`.
     */
    @JsonRequest("by/prepareInvertBoolean")
    fun prepareInvertBoolean(args: ByPrepareInvertBooleanParams): CompletableFuture<ByPreparedInvertBoolean?>

    /**
     * The edit that inverts the boolean at a position and renames it to [ByInvertBooleanParams.newName]:
     * every assignment and `return` negated, every read too. Refused with the reason where it cannot.
     */
    @JsonRequest("by/invertBoolean")
    fun invertBoolean(args: ByInvertBooleanParams): CompletableFuture<org.eclipse.lsp4j.WorkspaceEdit?>

    /**
     * `textDocument/references` with what each reference does with the name: the same references in
     * the same order, each with its [ByReference.kind]. `null` where `textDocument/references` is. A
     * `by` from before the request answers `MethodNotFound`.
     */
    /**
     * Every class the class whose name is at the position inherits from, in its method resolution
     * order without itself, as `typeHierarchy/supertypes` items. `null` where there is no class. A
     * `by` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/mro")
    fun mro(args: ByMroParams): CompletableFuture<List<TypeHierarchyItem>?>

    /**
     * `textDocument/completion` kept to the items that fit the type the position expects, or `null`
     * where it expects none. A `by` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/smartCompletion")
    fun smartCompletion(params: org.eclipse.lsp4j.CompletionParams): CompletableFuture<org.eclipse.lsp4j.CompletionList?>

    /**
     * Every rule `by` reports diagnostics under, by name, with its summary, default level and status.
     * A `by` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/rules")
    fun rules(): CompletableFuture<List<ByRule>?>

    /**
     * Every kind of inlay hint `by` computes: its option name, title, group and description, and an
     * example program with the hints `by` computes for it. What the Inlay Hints settings page is
     * built from. A `by` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/inlayHintCatalog")
    fun inlayHintCatalog(): CompletableFuture<dev.basedpython.pycharm.lsp.inlay.ByInlayHintCatalog?>

    /**
     * `by`'s whole command line, as data: every command with its options, positionals and
     * subcommands, for completing `by` typed in a terminal ([dev.basedpython.pycharm.terminal.ByCommand]
     * reads it). No parameters. It is the command line of the `by` the server is, so one server's
     * answer never changes. A `by` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/commandLine")
    fun commandLine(): CompletableFuture<com.google.gson.JsonObject?>

    /**
     * Every HTTP route the session's projects serve, FastAPI's and django's, ordered by path and
     * method. Takes `{}`. A `by` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/endpoints")
    fun endpoints(params: Map<String, Any>): CompletableFuture<List<ByEndpoint>?>

    /**
     * The django projects of the session, as django sees them: each settings module, its installed
     * apps in order, and per app its models (with their fields and relations), admin classes, the
     * views a route reaches, forms, serializers, signal receivers and management commands, each
     * with where it is. `null` when no project is a django one; `MethodNotFound` from a `by` before
     * the request. What the *Django* tool window draws
     * ([dev.basedpython.pycharm.navigation.django.ByDjangoStructureToolWindowFactory]); the contract
     * is `scratch.django.md`'s *`by/djangoStructure` — the contract*.
     */
    @JsonRequest("by/djangoStructure")
    fun djangoStructure(params: Map<String, Any>): CompletableFuture<ByDjangoStructure?>

    /**
     * A management command's arguments, as its own parser declares them, or `null` for no such
     * command; `MethodNotFound` from a `by` before the request. The contract is `scratch.django.md`'s
     * *`by/djangoCommand` — the contract*.
     */
    @JsonRequest("by/djangoCommand")
    fun djangoCommand(params: ByDjangoCommandParams): CompletableFuture<ByDjangoCommandArguments?>

    /**
     * For each of a merge's conflicts, the text that replaces its lines, or `null` where it cannot be
     * resolved. A `by` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/resolveMergeConflicts")
    fun resolveMergeConflicts(params: ByMergeConflictsParams): CompletableFuture<List<String?>?>

    /**
     * What a diff ignoring imports and formatting may ignore in a text: its import statements, and the
     * whitespace its tokenizer discards. A `by` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/diffIgnoredRanges")
    fun diffIgnoredRanges(params: ByDiffIgnoredRangesParams): CompletableFuture<ByDiffIgnoredRanges?>

    /**
     * The project's `api.lock` as `by` would generate it now, from what it holds — unsaved edits
     * included — for the python target the lockfile on disk names, and whether that lockfile is
     * stale. `null` when [ByApiLockParams.uri] is in no project. Refused with an error when the
     * lockfile's `#python:` header names a version `by` cannot read; a `by` from before the request
     * answers `MethodNotFound`.
     */
    @JsonRequest("by/apiLock")
    fun apiLock(params: ByApiLockParams): CompletableFuture<ByApiLock?>

    /**
     * The edits to a merged file that make its module-level imports say what its code reads, from the
     * merge's three versions: an import a clean line merge dropped that the code still reads added, one
     * a side removed that nothing mentions dropped, the leading imports sorted as buff's isort
     * configuration sorts them. Where the versions import a name from different places, or the merged
     * imports bind one name twice, no edits and a [ByReconciledImports.choice]. A `by` from before the
     * request answers `MethodNotFound`.
     */
    @JsonRequest("by/reconcileMergeImports")
    fun reconcileMergeImports(params: ByReconcileMergeImportsParams): CompletableFuture<ByReconciledImports?>

    /**
     * Whether git merges the project's python files and `api.lock` with `by merge-driver`, and with
     * [ByGitMergeIntegrationParams.enable] sets that up first, as `by init --git-merge` does: the
     * missing `.gitattributes` lines appended and `merge.by.*` written to the repository's local
     * configuration, the driver naming the `by` the server is. `null` without a project; refused with
     * an error, when enabling, outside a git work tree. A `by` from before the request answers
     * `MethodNotFound`.
     */
    @JsonRequest("by/gitMergeIntegration")
    fun gitMergeIntegration(params: ByGitMergeIntegrationParams): CompletableFuture<ByGitMergeIntegration?>

    @JsonRequest("by/references")
    fun references(args: ReferenceParams): CompletableFuture<List<ByReference>?>

    /**
     * Every class of the document, in source order, with the members it inherits: what each class of
     * its MRO declares, from the first to declare the name, none it declares itself, `object`'s last.
     * Depends on every file the classes inherit from. A `by` from before the request answers
     * `MethodNotFound`.
     */
    @JsonRequest("by/documentInheritedMembers")
    fun documentInheritedMembers(args: BySyntaxOutlineParams): CompletableFuture<List<ByInheritingClass>?>

    /**
     * Every expression of the statement that contains a range, innermost first, each with its type
     * as the document's language spells it — Type Info's chooser, and Surround With's test for an
     * expression.
     *
     * An empty answer is a range in no expression; `null` is language services being off. A `by`
     * from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/expressionTypes")
    fun expressionTypes(args: ByExpressionTypesParams): CompletableFuture<List<ByExpressionType>?>

    /**
     * The code a test, a class of tests or a test module exercises: the project's own functions,
     * methods and classes it calls — see [dev.basedpython.pycharm.navigation.tests.ByTestFinder].
     *
     * **Why the server.** A test exercises what it calls, which is call hierarchy's answer, and which
     * declarations are tests is pytest's collection as `by/testItems` models it. Neither is a file
     * name: `test_circle.by` tests whatever it calls, wherever that is.
     *
     * A `null` answer means no test is collected from the document. A `by` from before the request
     * answers `MethodNotFound`.
     */
    @JsonRequest("by/testSubjects")
    fun testSubjects(args: ByTestLinksParams): CompletableFuture<List<ByTestLink>?>

    /**
     * Whether the text typed into a basedpython console is a whole input yet — see
     * [dev.basedpython.pycharm.console.ByConsoleExecuteHandler].
     *
     * **Why the server.** Whether Enter runs what has been typed or starts another line of it is a
     * question about basedpython's grammar: a compound statement goes on until a blank line, an open
     * bracket until it closes, a triple-quoted string until its quotes. `by repl` answers it the same
     * way for the lines it reads itself, so the console and the session agree.
     *
     * The text is all there is to it: no document. A `by` from before the request answers
     * `MethodNotFound`.
     */
    @JsonRequest("by/inputStatus")
    fun inputStatus(args: ByInputStatusParams): CompletableFuture<ByInputStatus?>

    /**
     * The collected tests that call a function, a method, a class or anything a module declares,
     * and where a new test of it goes — the other direction of [testSubjects].
     *
     * A `null` answer means the document is not one of the project's. A `by` from before the request
     * answers `MethodNotFound`.
     */
    @JsonRequest("by/subjectTests")
    fun subjectTests(args: ByTestLinksParams): CompletableFuture<BySubjectTests?>

    /**
     * The statement at a position completed, and the line after it started — Complete Current
     * Statement; see [dev.basedpython.pycharm.editor.smart.BySmartEnterProcessor].
     *
     * **Why the server.** What is missing is the parser's to say: which brackets are open (not the
     * ones in a string or a comment), whether the line is a clause header (`match = 1` is not), where
     * a statement spread over several lines ends, and which statement an `else` continues.
     *
     * **Why not the standard requests.** The answer is edits *and* where the caret goes once they are
     * made, a place in the edited text; a code action's workspace edit has no caret, and
     * `textDocument/onTypeFormatting` answers for a character typed, not a statement to finish.
     *
     * A `null` answer means the server declined — language services are off, or the document is a
     * notebook or a template. A `by` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/completeStatement")
    fun completeStatement(args: ByCompleteStatementParams): CompletableFuture<ByCompletedStatement?>

    /**
     * What Code | Unwrap/Remove offers around a range: each statement around it that unwraps into
     * one of its suites, and each clause that can be removed, innermost first — see
     * [dev.basedpython.pycharm.editor.unwrap.ByUnwrapDescriptor].
     *
     * **Why the server.** Which suite a caret is in, which `else` is whose, and which lines of a
     * suite are its indentation rather than the inside of a string literal are the parser's to say;
     * whether a `break` would leave a different loop once its loop is gone, and whether a `try`
     * can do without its last `except`, are the language's.
     *
     * **Why not `textDocument/codeAction`.** The platform lists the options in a popup and, while
     * one is selected, marks what it deletes apart from what it keeps. A code action carries no
     * ranges to draw that with.
     *
     * A `null` answer means the server declined — language services are off, or the document is a
     * notebook or a template. A `by` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/unwrap")
    fun unwrap(params: ByUnwrapParams): CompletableFuture<ByUnwrapResponse?>

    /**
     * The docstring to fill an empty one at the top of a function's body with: a summary line for
     * the caret, the parameters but the receiver, and what the function returns or yields — see
     * [dev.basedpython.pycharm.editor.smart.ByDocstringStubs], which asks it once Enter has opened
     * an empty `"""` docstring.
     *
     * **Why the server.** Which parameters a function has, which of them is the receiver, whether
     * it is a generator and what its annotation says it returns are the parser's and the checker's;
     * the format, unless the IDE's settings name one, is the file's own other docstrings', which is
     * `by`'s to read.
     *
     * A `null` answer means there is no empty function docstring at the position, or the server
     * declined. A `by` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("by/docstringStub")
    fun docstringStub(params: ByDocstringStubParams): CompletableFuture<ByDocstringStub?>

    /**
     * The imports some code copied out of a document depends on: each name the copied text uses that
     * the document's global scope binds where the text was copied from, with the import that binds it
     * again in another module — see [dev.basedpython.pycharm.lsp.imports.ByPasteImports], which asks
     * it once the text has been pasted.
     *
     * **Why the text, not a range.** A cut takes the text out of the document, and what its names
     * meant is what the scope at the place it was cut from binds, which the cut leaves where it was.
     * So the request carries the copied text and that place, and is answered about the document as
     * it is when asked (`textHash`); the answer describes each import — a module and a member —
     * rather than pointing into the document.
     *
     * A `null` answer means the server declined — language services are off, or the document is a
     * notebook or a template. An **empty** list is code that needs no import. A `by` from before the
     * request answers `MethodNotFound`.
     */
    @JsonRequest("by/copiedImports")
    fun copiedImports(params: ByCopiedImportsParams): CompletableFuture<List<ByCopiedImport>?>

    /**
     * Which of the imports `by/copiedImports` answered the code pasted at a range is missing, and the
     * edits that add all of them.
     *
     * An import is missing when its name is not bound in the scope the paste landed in. The edits of
     * a subset of the imports are not a subset of the edits — two imports from one module can go into
     * one statement — so a choice among them is asked again with only the ones chosen.
     *
     * A `null` answer means the server declined: language services are off, the document is a
     * notebook or a template, or the range is not in it. A `by` from before the request answers
     * `MethodNotFound`.
     */
    @JsonRequest("by/pastedImports")
    fun pastedImports(params: ByPastedImportsParams): CompletableFuture<ByPastedImports?>

    /**
     * The top-level function, class or variable that F6 at a position would move: in its name or in
     * a reference to it — see [dev.basedpython.pycharm.lsp.refactor.ByMoveSymbolHandler].
     *
     * **Why not a code action.** The user picks where it goes, and a code action's edit is worked
     * out before anything is picked.
     *
     * A `null` answer is a position with nothing to move. A `by` from before the request answers
     * `MethodNotFound`.
     */
    @JsonRequest("by/prepareMoveSymbol")
    fun prepareMoveSymbol(params: ByPositionParams): CompletableFuture<ByMovableSymbol?>

    /**
     * The edits that move what [prepareMoveSymbol] named into the module [ByMoveSymbolParams.target],
     * an existing file, with every reference in the project following it — or why it is not moved.
     */
    @JsonRequest("by/moveSymbol")
    fun moveSymbol(params: ByMoveSymbolParams): CompletableFuture<ByProjectEditAnswer?>

    /**
     * The class at a position, the members it could move, and the project's classes above and below
     * it — Pull Members Up and Push Members Down; see
     * [dev.basedpython.pycharm.lsp.refactor.ByMoveMembers]. `null` outside a class.
     */
    @JsonRequest("by/prepareMoveMembers")
    fun prepareMoveMembers(params: ByPositionParams): CompletableFuture<ByMovableMembers?>

    /** The edits that move members of the class at a position into one of its superclasses, or why not. */
    @JsonRequest("by/pullMembersUp")
    fun pullMembersUp(params: ByPullMembersUpParams): CompletableFuture<ByProjectEditAnswer?>

    /** The edits that move members of the class at a position into its subclasses, or why not. */
    @JsonRequest("by/pushMembersDown")
    fun pushMembersDown(params: ByPushMembersDownParams): CompletableFuture<ByProjectEditAnswer?>

    /**
     * The edits that make a new class above the class at a position, with the members named, as its
     * one base — Extract Superclass — or why not.
     */
    @JsonRequest("by/extractSuperclass")
    fun extractSuperclass(params: ByExtractSuperclassParams): CompletableFuture<ByProjectEditAnswer?>

    /**
     * The function at a position — in its name or parameters, or in a name referring to it — and its
     * parameters as the source writes them, without a method's `self` or `cls`: Change Signature's
     * starting point, see [dev.basedpython.pycharm.lsp.refactor.ByChangeSignatureHandler]. `null` where
     * there is no function.
     */
    @JsonRequest("by/prepareChangeSignature")
    fun prepareChangeSignature(params: ByPositionParams): CompletableFuture<BySignature?>

    /**
     * The edits that give the function at a position the parameter list named, every call in the
     * project rebound to it as python binds it — or why not.
     */
    @JsonRequest("by/changeSignature")
    fun changeSignature(params: ByChangeSignatureParams): CompletableFuture<ByProjectEditAnswer?>
}

/** The file or directory to name. */
data class ByModuleNameParams(val uri: String)

/** The name to ask about: where it is declared or anywhere it is used. */
data class ByDeclarationParams(val textDocument: TextDocumentIdentifier, val position: Position)

/** A type by its module and qualified name, dot-separated: `pkgx.model.Box.Meta`, `builtins.int`. */
data class ByTypeDeclarationParams(val typeName: String)

/** What a name declares or refers to, and where, from `by/declaration`. */
data class ByDeclaration(
    /** One of the kinds a hover names: `class`, `method`, `function`, `property`, `variable`, … */
    val kind: String? = null,
    val name: String? = null,
    /** `shapes.base.Circle.area`; `null` for a name local to a function or a file nothing imports. */
    val qualifiedName: String? = null,
    /** The name at the position asked about. */
    val originSelectionRange: Range? = null,
    val uri: String? = null,
    /** The whole declaration. */
    val range: Range? = null,
    /** The declaration's name. */
    val selectionRange: Range? = null,
)

/** A selection, or an empty range at the caret. */
data class ByExpressionTypesParams(val textDocument: TextDocumentIdentifier, val range: Range)

/**
 * One expression around a range and its type: [type] on one line, and [pretty] as `by` lays it out
 * to be read, a signature one parameter to a line, in the language it names.
 */
data class ByExpressionType(val range: Range? = null, val type: String? = null, val pretty: ByMarkedString? = null)

/** LSP's `MarkedString`: [value], as code in [language]. */
data class ByMarkedString(val language: String? = null, val value: String? = null)

/**
 * Where to start from: a test, a class of tests or anywhere in a test module for `by/testSubjects`;
 * a function, a method, a class or anywhere else in a module for `by/subjectTests`.
 *
 * No `textHash`: both are asked from Go to Test, which the platform runs under a modal progress,
 * and a request naming its text would wait there for a `didOpen` the platform only sends outside
 * one. Without it `by` answers about its buffer, which the platform's `didChange`s keep current, and
 * refuses a document the platform has not opened on it yet — which is said as `by` not answering:
 * Go to Test is asked from an editor, which the platform opens the document for when it opens.
 */
data class ByTestLinksParams(val textDocument: TextDocumentIdentifier, val position: Position)

/** A test, or code a test exercises. */
data class ByTestLink(
    /** For a test, its pytest node id after the file, `TestTotal::test_total`; otherwise `Circle.area`. */
    val name: String? = null,
    val kind: SymbolKind? = null,
    /** The module it is declared in. */
    val module: String? = null,
    val uri: String? = null,
    val range: Range? = null,
    /** Its name, which is where to go. */
    val selectionRange: Range? = null,
)

/** The tests that exercise some code, and where a new one goes. */
data class BySubjectTests(
    val tests: List<ByTestLink> = emptyList(),
    /** Absent when the code's module has no importable name, or is a test module itself. */
    val newTest: ByNewTest? = null,
)

/** Where a new test goes, and what it imports — all `by`'s, so Create Test writes nothing it worked out. */
data class ByNewTest(
    /** The test module: `test_<module>.by`, beside the project's other test modules. */
    val uri: String? = null,
    /** The test module exists, so the test is added to it rather than created with it. */
    val exists: Boolean = false,
    /** The module the code is in. */
    val module: String? = null,
    /** The name to import from [module]; absent for a module, which a test imports whole. */
    val import: String? = null,
    /** A name for the test function. */
    val testName: String? = null,
    /** For a test module that exists, the edits that import [import] into it. */
    val importEdits: List<TextEdit> = emptyList(),
)

/**
 * Where the statement to complete is: [position] is the caret, in the text [textHash] names (see
 * [dev.basedpython.pycharm.lsp.ByTextHash]). [options] say how the file indents, as
 * `textDocument/onTypeFormatting` carries them: one level is `tabSize` spaces, or a tab.
 *
 * Field names are the wire format and must match `ty_server`'s `CompleteStatementParams`, which is
 * `deny_unknown_fields`; `textHash` is taken out by the server's dispatcher before that.
 */
data class ByCompleteStatementParams(
    val textDocument: TextDocumentIdentifier,
    val position: Position,
    val options: FormattingOptions,
    val textHash: String,
)

/** The statement completed. */
data class ByCompletedStatement(
    /** Against the text asked about, none overlapping another. */
    val edits: List<TextEdit> = emptyList(),
    /** Where the caret goes, in the text as [edits] leave it. */
    val caret: Position? = null,
)

/**
 * Where to unwrap: the caret or the selection, in the text [textHash] names (see
 * [dev.basedpython.pycharm.lsp.ByTextHash]).
 *
 * Field names are the wire format and must match `ty_server`'s `UnwrapParams`, which is
 * `deny_unknown_fields`; `textHash` is taken out by the server's dispatcher before that.
 */
data class ByUnwrapParams(val textDocument: TextDocumentIdentifier, val range: Range, val textHash: String)

/**
 * A position inside an empty docstring, in the text [textHash] names, and the [format] to write the
 * stub in: a [ByDocstringFormat.wire] name, or `null` for `by` to write the format the file's other
 * docstrings are in, and reStructuredText, as PyCharm does, when none says.
 *
 * Field names are the wire format and must match `ty_server`'s `DocstringStubParams`, which is
 * `deny_unknown_fields`; `textHash` is taken out by the server's dispatcher before that.
 */
data class ByDocstringStubParams(
    val textDocument: TextDocumentIdentifier,
    val position: Position,
    val textHash: String,
    val format: String? = null,
)

/**
 * A format `by/docstringStub` writes a stub in, by its name on the wire, `ty_server`'s `StubFormat`.
 * A string rather than this enum in [ByDocstringStubParams]: lsp4j writes an enum as a number.
 */
enum class ByDocstringFormat(val wire: String) {
    /** `:param width:` and `:return:` fields. */
    REST("rest"),

    /** An `Args:` and a `Returns:` section. */
    GOOGLE("google"),

    /** `Parameters` and `Returns` sections underlined with dashes. */
    NUMPY("numpy"),

    /** The summary line alone. */
    PLAIN("plain"),
}

/** The docstring to write: [newText] in place of the whole literal at [range], the caret at [caret] after it. */
data class ByDocstringStub(
    val range: Range? = null,
    val newText: String? = null,
    /** In the text as [newText] leaves it: the summary line. */
    val caret: Position? = null,
)

/** The options around a range. */
data class ByUnwrapResponse(
    /** Innermost first; empty when nothing around the range unwraps. */
    val options: List<ByUnwrapOption> = emptyList(),
    /** Why there are no options at all, when it is not for want of a statement: the file does not parse. */
    val refused: String? = null,
)

/** One way to unwrap or remove. */
data class ByUnwrapOption(
    /** `Unwrap 'if...'`, `Remove 'else...'`. */
    val title: String? = null,
    /** What it rewrites: the whole statement for an unwrap, the clause for a removal. */
    val range: Range? = null,
    /** The parts of [range] that stay; empty for a removal. */
    val kept: List<Range> = emptyList(),
    /** The edits, many small ones; absent when the option cannot be applied, and [refused] says why. */
    val edits: List<TextEdit>? = null,
    val refused: String? = null,
)

/**
 * What was copied out of a document: each piece of text with the position it was copied from, in the
 * document's text that `textHash` names ([ByTextHash][dev.basedpython.pycharm.lsp.ByTextHash]). Field
 * names are `ty_server`'s `CopiedImportsParams`, which is `deny_unknown_fields`; the dispatcher takes
 * `textHash` out first.
 */
data class ByCopiedImportsParams(val textDocument: TextDocumentIdentifier, val copies: List<ByCopiedText>, val textHash: String)

/** A piece of copied text, and where its first character was in the document it was copied from. */
data class ByCopiedText(val text: String, val position: Position)

/**
 * A name copied code uses, and the import that binds it: `from <module> import <member> [as <name>]`,
 * or `import <module> [as <name>]` when [member] is absent. Sent back to `by/pastedImports` exactly as
 * `by/copiedImports` answered it.
 */
data class ByCopiedImport(
    val name: String,
    val module: String,
    val member: String? = null,
)

/** The pasted text: where it landed, and the imports it was copied with. As [ByCopiedImportsParams]. */
data class ByPastedImportsParams(
    val textDocument: TextDocumentIdentifier,
    val range: Range,
    val imports: List<ByCopiedImport>,
    val textHash: String,
)

/** The imports the paste is missing, and edits to its document that add all of them. */
data class ByPastedImports(
    val imports: List<ByCopiedImport> = emptyList(),
    val edits: List<TextEdit> = emptyList(),
)

/**
 * The member to ask about: a position on the name it is declared with — a `def`'s, or a name a class
 * body assigns or annotates.
 *
 * Field names are the wire format and must match `ty_server`'s `SuperMembersParams`, which is
 * `deny_unknown_fields`; `textHash`, the text [position] is in (see
 * [dev.basedpython.pycharm.lsp.ByTextHash]), is taken out by the server's dispatcher before that.
 */
data class BySuperMembersParams(val textDocument: TextDocumentIdentifier, val position: Position, val textHash: String)

/** One superclass member the member overrides. In MRO order, the nearest along each branch. */
data class BySuperMember(
    val name: String? = null,
    /** The superclass that declares it. */
    val containerName: String? = null,
    val uri: String? = null,
    /** The whole declaration. */
    val range: Range? = null,
    /** The declared name, which is where to go. */
    val selectionRange: Range? = null,
    /** The superclass synthesizes the member rather than writing it; the ranges are the class's. */
    val synthesized: Boolean = false,
    /**
     * The member is abstract where the superclass declares it — an `@abstractmethod`, or a protocol
     * method with no implementation — so that overriding it implements it. Absent from a `by` from
     * before it was said, which reads as not abstract.
     */
    val abstract: Boolean = false,
)

/**
 * The document to answer for, and the text of it to answer for — see
 * [dev.basedpython.pycharm.lsp.ByTextHash].
 *
 * Field names are the wire format and must match `ty_server`'s `DocumentSuperMembersParams`, which
 * is `deny_unknown_fields`; `textHash` is taken out by the server's dispatcher before that.
 */
data class ByDocumentSuperMembersParams(val textDocument: TextDocumentIdentifier, val textHash: String)

/**
 * The position to ask about, in the text [textHash] names, and whether the expression may call
 * anything: an evaluation the user asked for may, a value tooltip may not — on `f` in `f(x)`, the
 * difference between `f(x)` and `f`.
 *
 * Field names are the wire format and must match `ty_server`'s `EvaluatableExpressionParams`, which
 * is `deny_unknown_fields`; `textHash` is taken out by the server's dispatcher before that.
 */
data class ByEvaluatableExpressionParams(
    val textDocument: TextDocumentIdentifier,
    val position: Position,
    val calls: Boolean,
    val textHash: String,
)

/** Where the expression is in the document. */
data class ByEvaluatableExpression(val range: Range? = null)

/**
 * The document to count the declarations of, the text of it to count them in, and which counts to
 * work out: `"references"`, `"implementations"`, or both.
 *
 * Field names are the wire format and must match `ty_server`'s `DocumentUsageCountsParams`, which is
 * `deny_unknown_fields`; `textHash` is taken out by the server's dispatcher before that.
 */
data class ByDocumentUsageCountsParams(
    val textDocument: TextDocumentIdentifier,
    val textHash: String,
    val counts: List<String>,
)

/**
 * The document whose counterparts to tell, and the text of it they are to be told for.
 *
 * `textDocument` is the request's own; `textHash` is the one every document request may carry,
 * taken out by the server's dispatcher before the handler reads its params (`asked_text.rs`).
 */
data class ByDocumentCounterpartsParams(
    val textDocument: TextDocumentIdentifier,
    val textHash: String,
)

/**
 * A stub and its runtime module, as `by/documentCounterparts` tells it from one side. Field names
 * are the wire format.
 */
data class ByDocumentCounterparts(
    /** What the document asked about is: [STUB], or [IMPLEMENTATION] — the runtime module. */
    val role: String? = null,
    /** The other side, module by module; never empty in an answer. */
    val counterparts: List<ByCounterpartModule>? = null,
    /** Each declaration of the document that has a counterpart on the other side. */
    val declarations: List<ByCounterpartDeclaration>? = null,
) {
    val isStub: Boolean get() = role == STUB

    companion object {
        const val STUB: String = "stub"
        const val IMPLEMENTATION: String = "implementation"
    }
}

/** A module on the other side, by its URI. */
data class ByCounterpartModule(val uri: String? = null)

/** A declaration of the document asked about, and its counterparts on the other side. */
data class ByCounterpartDeclaration(
    /** Its dotted lexical path in the module: `A.f` for the method `f` of the class `A`. */
    val name: String? = null,
    /** `"class"`, `"function"` or `"variable"`. */
    val kind: String? = null,
    /** Its name, in the document asked about. */
    val selectionRange: Range? = null,
    /**
     * The whole declaration, decorators and body included, in the document asked about: what Go to
     * Related Symbol offers a declaration's counterparts from anywhere inside.
     */
    val range: Range? = null,
    /**
     * Where it is declared on the other side: one place, or several — the overloads of a function,
     * the branches of a `sys.version_info` check. Never empty in an answer.
     */
    val targets: List<ByCounterpartTarget>? = null,
)

/** One counterpart of a declaration: the whole of it, and its name. */
data class ByCounterpartTarget(
    val uri: String? = null,
    val range: Range? = null,
    val selectionRange: Range? = null,
)

/** A declaration of the document, with the counts asked for. */
data class ByDeclarationUsages(
    val name: String? = null,
    /** `"class"`, `"function"`, or `"method"`, which takes in a class's properties. */
    val kind: String? = null,
    /** The whole declaration, its decorators included. */
    val range: Range? = null,
    /** Its name, where `textDocument/references` and `textDocument/implementation` answer for it. */
    val selectionRange: Range? = null,
    /** How many places use it, the declaration itself not among them. Absent when not asked for. */
    val references: Int? = null,
    /**
     * How many classes subclass a class, directly or not, or how many of their members override a
     * method. Absent when not asked for, and on a function.
     */
    val implementations: Int? = null,
    /**
     * The method is abstract — an `@abstractmethod`, or a protocol method with no implementation — so
     * that what overrides it implements it. Only said of a method with implementations.
     */
    val abstract: Boolean = false,
    /**
     * What [implementations] counts, in the order `textDocument/implementation` answers it: each
     * subclass of a class, or each member overriding a method. Absent from a `by` that predates it.
     */
    val implementors: List<ByImplementor>? = null,
)

/** A subclass of a class, or a member overriding a method, as [ByDeclarationUsages.implementors] gives it. */
data class ByImplementor(
    /** The subclass, or the class whose member overrides. */
    val className: String? = null,
    /** That class's dotted name, `shapes.base.Circle`; absent for a class local to a function. */
    val qualifiedName: String? = null,
    val uri: String? = null,
    val range: Range? = null,
    val selectionRange: Range? = null,
)

/** A class member of the document that overrides at least one superclass member. */
data class ByOverridingMember(
    val name: String? = null,
    /** The class whose body declares it. */
    val containerName: String? = null,
    /** The name it is declared with: where `by/superMembers` answers the same members. */
    val selectionRange: Range? = null,
    /** The member is itself abstract, in the sense of [BySuperMember.abstract]. */
    val abstract: Boolean = false,
    /** What it overrides directly, in MRO order, as `by/superMembers` answers it. */
    val superMembers: List<BySuperMember> = emptyList(),
)

/**
 * Field names are the wire format of `ty_server`'s `OverridableMembersParams`, which is
 * `deny_unknown_fields`; `textHash` is taken out by the server's dispatcher before that.
 */
data class ByOverridableMembersParams(val textDocument: TextDocumentIdentifier, val position: Position, val textHash: String)

/** The class at the position, and the methods it could override. */
data class ByOverridableMembers(
    val className: String? = null,
    /** In MRO order of the superclass each is inherited from. */
    val members: List<ByOverridableMember> = emptyList(),
)

/** A method the class inherits and does not define. */
data class ByOverridableMember(
    /** What `by/overrideMembers` is asked to write it by. */
    val name: String? = null,
    /** The superclass it is inherited from. */
    val containerName: String? = null,
    /** The module that declares the superclass. */
    val containerModule: String? = null,
    /** It is abstract where it is inherited from, so the class has to implement it. */
    val abstract: Boolean = false,
    /** `method`, `classMethod` or `staticMethod`. */
    val kind: String? = null,
    /** The declaration `by/overrideMembers` writes, from its name on: `greet(self, name: str) -> str`. */
    val signature: String? = null,
)

/** Field names are the wire format of `ty_server`'s `OverrideMembersParams`, as [ByOverridableMembersParams]. */
data class ByOverrideMembersParams(
    val textDocument: TextDocumentIdentifier,
    val position: Position,
    /** The [ByOverridableMember.name]s to write. */
    val members: List<String>,
    val textHash: String,
)

/** The declarations, as edits to the document. */
data class ByOverrideMembers(
    /** The declarations and the imports they need; none overlap. */
    val edits: List<TextEdit> = emptyList(),
    /** The first declaration's body, in the document as [edits] leave it. */
    val selection: Range? = null,
)

/** Field names are the wire format of `ty_server`'s `EntryPointParams`, which is `deny_unknown_fields`. */
data class ByEntryPointParams(val uri: String)

/** How a module runs. */
data class ByEntryPointResponse(
    /** The module's last top-level `main`, when it is a `.by` basedpython generates an entry point for. */
    val main: ByMainFunctionReply? = null,
    /** The hand-written `if __name__ == "__main__":` headers. */
    val guards: List<Range> = emptyList(),
)

data class ByMainFunctionReply(
    val nameRange: Range? = null,
    val isAsync: Boolean = false,
    /** The transpiler appends the guard that calls it. */
    val entryPoint: Boolean = false,
    val isPrivate: Boolean = false,
    /** The module calls `main` itself, so no argument parser is generated. */
    val moduleInvokesMain: Boolean = false,
    /** The required parameter the command line cannot supply, which stops `main` being an entry point. */
    val blockedBy: String? = null,
    /** Every parameter but the variadics, in declared order. */
    val parameters: List<ByMainParameterReply> = emptyList(),
    /** The converter unclaimed arguments pass through, when a leading `*rest` asks for them. */
    val extraArguments: String? = null,
    val docstring: String? = null,
)

data class ByMainParameterReply(
    val name: String? = null,
    /** `positional`, `any` or `keyword`. */
    val kind: String? = null,
    val required: Boolean = false,
    val annotation: String? = null,
    val default: String? = null,
    /** How the generated parser registers it; null when the command line cannot fill it. */
    val cli: ByCliParameterReply? = null,
)

data class ByCliParameterReply(
    /** `str`, `int`, `float`, `Path`, `pathlib.Path`; null for a flag pair. */
    val converter: String? = null,
    val choices: List<String>? = null,
    val flags: List<String> = emptyList(),
    val negativeFlags: List<String> = emptyList(),
)

/**
 * One file, or — with [uri] null — every file of every project. Field names are the wire format of
 * `ty_server`'s `TestItemsParams`, which is `deny_unknown_fields`.
 */
data class ByTestItemsParams(
    val uri: String? = null,
    /**
     * `pytest` or `static`: where the tree comes from, pytest's own collection or `by`'s reading of the
     * text. Null leaves it out of the request, which is what a `by` from before it needs: it refuses
     * the whole request over a field it does not know (measured with 0.0.3 and with main at
     * `4220896d8`: `unknown field testCollection, expected uri`). Sent only to a `by` that advertises
     * [dev.basedpython.pycharm.lsp.ByExperimental.TEST_ITEMS_CHANGED], which came with it.
     */
    val testCollection: String? = null,
)

data class ByTestItemsResponse(
    val files: List<ByTestFileReply> = emptyList(),
    /** Why pytest could not collect, when it could not; every file is then read statically. */
    val collectionUnavailable: String? = null,
    /** Whether a pytest collection is running, whose answer will replace this one. */
    val collecting: Boolean = false,
    /**
     * What pytest refused to collect that is no file's: each a string, or an object with a `message`
     * and perhaps a `uri` and a `summary`, as [ByTestItemReply.summary]. Raw, so that either shape is
     * read rather than failing the whole answer.
     */
    val errors: List<com.google.gson.JsonElement> = emptyList(),
)

/** `by/testItemsChanged`: [uri]'s tests changed, or with none, the project's. */
data class ByTestItemsChangedParams(val uri: String? = null)

/** `by/collectTests`: the project whose root is closest above [uri], or every project without one. */
data class ByCollectTestsParams(val uri: String? = null)

/**
 * The project whose collection to tell of: the one whose root is the closest above [uri], a file or a
 * directory. The server's params are `deny_unknown_fields`, so this holds nothing else.
 */
data class ByTestCollectionOutputParams(val uri: String)

/**
 * What one collection of a project wrote and how it ran, as `by/testCollectionOutput` answers it. Every
 * field but [output] and [cut] is absent, sent as `null`, for a collection that was never started, as in
 * a workspace the client does not trust, whose [output] says why.
 */
data class ByTestCollectionOutput(
    /**
     * The command line `by` ran, its program first: `by collect-tests --out <its own temporary file>
     * --until-stdin-closes`, and `--python` for an environment the editor chose. Absent when none ran.
     */
    val command: List<String>? = null,
    /** The directory it ran in, the project's root. */
    val cwd: String? = null,
    /**
     * `by collect-tests`' own exit status: 0 whenever it wrote what pytest collected, errors among it, or
     * why pytest cannot collect, so never the sign of a failed collection, which `by/testItems` gives.
     */
    val exitCode: Int? = null,
    val durationMs: Long? = null,
    /** When it started, in RFC 3339: `2026-12-06T12:49:52.013971Z` (measured). */
    val startedAt: String? = null,
    /** Everything it wrote, standard output and error through one pipe, or why it never started. */
    val output: String = "",
    /** Whether `by` cut the middle of [output], marking the place with a `… N bytes cut …` line. */
    val cut: Boolean = false,
)

data class ByTestFileReply(
    val uri: String? = null,
    val tests: List<ByTestItemReply> = emptyList(),
    /**
     * What runs the file's tests: `pytest`, or `django` — `manage.py test` — for a django project that
     * pytest-django does not set up for pytest. Which one is the server's to say, from the project's
     * environment and configuration; absent from a `by` that does not say, and then pytest. The
     * contract is `scratch.django.md`'s *pytest and django tests*.
     */
    val runner: String? = null,
    /** `pytest` when pytest's collection said this, `static` when `by` read it; absent, and then static, from an older `by`. */
    val source: String? = null,
    /**
     * Whether the file's text differs from the text pytest collected it from: an edit since, whether
     * saved or not, as `by` says it until a collection has caught up with a save.
     */
    val unsaved: Boolean = false,
)

data class ByTestItemReply(
    val name: String? = null,
    /** `class` or `function`, or `error` for something pytest refused to collect in the file. */
    val kind: String? = null,
    /** The node id after the file: `TestA::test_b`. */
    val id: String? = null,
    val range: Range? = null,
    val selectionRange: Range? = null,
    val unittest: Boolean = false,
    val children: List<ByTestItemReply> = emptyList(),
    /** What a `kind: "error"` item says pytest refused to collect; [name] when it says nothing more. */
    val message: String? = null,
    /**
     * Of a `kind: "error"` item, the one line of [message] that says what went wrong, as `by` picks it:
     * pytest's crash line for an error raised while collecting (`ImportError: No module named 'x'`), its
     * own error line for a usage error, the message itself for one read from the text. Absent when
     * pytest's report has no such line, and from a `by` from before the field.
     */
    val summary: String? = null,
)

/** Field names are the wire format of `ty_server`'s `RunModulesParams`, which is `deny_unknown_fields`. */
data class ByRunModulesParams(val module: String? = null)

data class ByRunModulesResponse(val projects: List<ByRunModulesProjectReply> = emptyList())

data class ByRunModulesProjectReply(
    val root: String? = null,
    /** The configured `run.main`. */
    val main: ByRunModuleReply? = null,
    /** [ByRunModulesParams.module], resolved. */
    val requested: ByRunModuleReply? = null,
    val modules: List<ByRunModuleReply> = emptyList(),
)

/** A module name and the file it runs; [uri] is null when the name resolves to nothing `by run` stages. */
data class ByRunModuleReply(
    val module: String? = null,
    val uri: String? = null,
)

/**
 * The path to place, as a URI.
 *
 * Field names are the wire format and must match `ty_server`'s `BuildOutputParams`, which is
 * `deny_unknown_fields`.
 */
data class ByBuildOutputParams(val uri: String)

/** A path's place in its project's build. Every path is absolute. */
data class ByBuildOutput(
    /** The project root: the project a `by build` run anywhere inside it builds. */
    val projectRoot: String? = null,
    /** Where `by build`, run anywhere in the project with no `--out`, writes the project. */
    val buildDirectory: String? = null,
    /** For a `.by` or `.byi` the build is made of, the file it is written to. */
    val generated: String? = null,
    /** For a file in [buildDirectory] a source is written to, that source. */
    val source: String? = null,
)

/**
 * The document to outline, and the text of it to outline — see [dev.basedpython.pycharm.lsp.ByTextHash].
 *
 * Field names are the wire format and must match `ty_server`'s `SyntaxOutlineParams`, which is
 * `deny_unknown_fields`; `textHash` is taken out by the server's dispatcher before that.
 */
data class BySyntaxOutlineParams(val textDocument: TextDocumentIdentifier, val textHash: String)

/** The whole outline of one document. */
data class BySyntaxOutlineResponse(
    /** The module's statements, in source order. */
    val statements: List<ByOutlineStatement> = emptyList(),
    /** Every string literal part, in source order. */
    val strings: List<ByOutlineString> = emptyList(),
    /** Every comma-separated list of two elements or more, in the order the lists start. */
    val lists: List<ByOutlineList> = emptyList(),
)

/** One statement. */
data class ByOutlineStatement(
    /** From its first token — a decorator, on a decorated definition — to the end of its body. */
    val range: Range? = null,
    /** A compound statement's clauses, in source order; empty on a simple statement. */
    val clauses: List<ByOutlineClause> = emptyList(),
    /** The basedpython modifier keywords a definition was declared with. */
    val modifiers: List<ByOutlineModifier> = emptyList(),
    /** On an expression statement that is a call: the call. */
    val call: ByOutlineCall? = null,
    /** On a `def` or `class`: the name it declares. */
    val name: Range? = null,
    /** On a `def`: the names of its parameters, in source order. */
    val parameters: List<Range> = emptyList(),
    /**
     * On a `def` a class body owns: how the class dispatches it — `instance`, `class` or `static` —
     * which says whether its first parameter is `self`, `cls` or neither, from its decorators,
     * its modifiers and the methods Python makes implicitly static or class methods. Absent on a
     * function, and from a `by` that does not report it.
     */
    val method: String? = null,
    /**
     * On a method: what its first parameter is, the `self` or `cls` an editor writes — `instance` or
     * `class`, `class` for `__new__` too. Absent on any other static method, on a function, and from
     * a `by` that does not report it.
     */
    val receiver: String? = null,
    /**
     * On a simple statement: the expression Enter may break by wrapping it in parentheses — an
     * assignment's value, a `return`'s. Absent where none can be, and from a `by` that does not
     * report it.
     */
    val wrap: Range? = null,
)

/** One clause of a compound statement. */
data class ByOutlineClause(
    /** `if`, `elif`, `case`, the `def` of a function; absent on a trailing lambda's. */
    val keyword: Range? = null,
    /** The `:` that opens the suite; absent when the header has none. */
    val colon: Range? = null,
    /** From the start of the header to the end of the body. */
    val range: Range? = null,
    val body: List<ByOutlineStatement> = emptyList(),
    /** The expression of the header Enter may break by wrapping it in parentheses — an `if`'s condition. */
    val wrap: Range? = null,
)

/** A basedpython modifier keyword, e.g. `frozen data`, and what the parser read it as. */
data class ByOutlineModifier(val range: Range? = null, val name: String? = null)

/** A comma-separated list: a call's arguments, a definition's parameters, a display's elements. */
data class ByOutlineList(
    /** Each element from its first token to its last, a `*` or `**` before it included. */
    val elements: List<Range> = emptyList(),
)

/** A call made as a statement of its own. */
data class ByOutlineCall(
    val callee: Range? = null,
    /** From the first argument to the last; absent when there are none. */
    val arguments: Range? = null,
    /** Whether every argument is positional and none is unpacked. */
    val positionalOnly: Boolean = false,
)

/** One string literal part. */
data class ByOutlineString(
    /** The part, prefix and quotes included. */
    val range: Range? = null,
    /** How many leading characters basedpython strips from every line; absent when none. */
    val strippedIndent: Int? = null,
    /** An f-string's or t-string's `{...}` interpolations, braces included. */
    val interpolations: List<Range> = emptyList(),
    /** The escape sequences in the literal text. */
    val escapes: List<Range> = emptyList(),
    /**
     * Where the literal's text is written: the runs whose text, joined, is what the literal holds —
     * what survives the stripped indentation, without the interpolations. Absent for an empty
     * literal, and from a `by` that predates it.
     */
    val text: List<Range> = emptyList(),
)

/**
 * The document to look through, and the text of it to look through — see
 * [dev.basedpython.pycharm.lsp.ByTextHash].
 *
 * Field names are the wire format and must match `ty_server`'s `InjectionsParams`, which is
 * `deny_unknown_fields`; `textHash` is taken out by the server's dispatcher before that. No range:
 * which fragments a file holds is not a per-screen question — a marker at the top of the file
 * decides a string at the bottom of it — and the answer is cached per document revision on this
 * side anyway.
 */
data class ByInjectionsParams(val textDocument: TextDocumentIdentifier, val textHash: String)

/**
 * `textDocument/semanticTokens/full` about one text of the document — see
 * [dev.basedpython.pycharm.lsp.ByTextHash]. `by` reads `textHash` off any document request; lsp4j
 * writes a subclass's own fields along with its parent's.
 */
class ByNamedSemanticTokensParams(textDocument: TextDocumentIdentifier, val textHash: String) :
    SemanticTokensParams(textDocument)

/** `textDocument/foldingRange` about one text of the document, as [ByNamedSemanticTokensParams]. */
class ByNamedFoldingRangeParams(textDocument: TextDocumentIdentifier, val textHash: String) :
    FoldingRangeRequestParams(textDocument)

/** `textDocument/documentSymbol` about one text of the document, as [ByNamedSemanticTokensParams]. */
class ByNamedDocumentSymbolParams(textDocument: TextDocumentIdentifier, val textHash: String) :
    DocumentSymbolParams(textDocument)

/** `textDocument/implementation` at a position in one text of the document, as [ByNamedSemanticTokensParams]. */
class ByNamedImplementationParams(textDocument: TextDocumentIdentifier, position: Position, val textHash: String) :
    ImplementationParams(textDocument, position)

/** The symbol at a position in one text of the document, and the name a rename would give it. */
data class ByCheckNameParams(
    val textDocument: TextDocumentIdentifier,
    val position: Position,
    val newName: String,
    val textHash: String,
)

/** `by/checkName`'s answer for a name the rename would refuse: why. */
data class ByCheckNameResult(val message: String? = null)

/** The symbol at a position in one text of the document, to suggest names for. */
data class ByNameSuggestionsParams(val textDocument: TextDocumentIdentifier, val position: Position, val textHash: String)

/** `by/nameSuggestions`' answer, best first. */
data class ByNameSuggestionsResult(val names: List<String> = emptyList())

/** A position in one text of the document, for `by/prepareInvertBoolean`. */
data class ByPrepareInvertBooleanParams(val textDocument: TextDocumentIdentifier, val position: Position, val textHash: String)

/**
 * What Invert Boolean would invert: the name, where it is, the name `by` proposes for it inverted,
 * and what it is — `variable`, `parameter`, `function`, … — as the dialog names it.
 */
data class ByPreparedInvertBoolean(val name: String = "", val range: Range? = null, val newName: String = "", val kind: String? = null)

/** A position in one text of the document, and the name the inverted boolean takes, for `by/invertBoolean`. */
data class ByInvertBooleanParams(
    val textDocument: TextDocumentIdentifier,
    val position: Position,
    val newName: String,
    val textHash: String,
)

/** A position on a class's name in one text of the document, for `by/mro`. */
data class ByMroParams(val textDocument: TextDocumentIdentifier, val position: Position, val textHash: String)

/** `textDocument/rename` at a position in one text of the document, as [ByNamedSemanticTokensParams]. */
class ByNamedRenameParams(textDocument: TextDocumentIdentifier, position: Position, newName: String, val textHash: String) :
    RenameParams(textDocument, position, newName)

/** `textDocument/diagnostic` about one text of the document, as [ByNamedSemanticTokensParams]. */
class ByNamedDocumentDiagnosticParams(textDocument: TextDocumentIdentifier, val textHash: String) :
    DocumentDiagnosticParams(textDocument)

/** `textDocument/codeAction` for a range of one text of the document, as [ByNamedSemanticTokensParams]. */
class ByNamedCodeActionParams(textDocument: TextDocumentIdentifier, range: Range, context: CodeActionContext, val textHash: String) :
    CodeActionParams(textDocument, range, context)

/** Every fragment in the document, in source order. */
data class ByInjectionsResponse(val injections: List<ByInjectionFragment> = emptyList())

/** One fragment of another language. */
data class ByInjectionFragment(
    /**
     * The language, as the marker spelled it.
     *
     * `by` does not interpret it and neither should anything before
     * [dev.basedpython.pycharm.lsp.inject.ByInjectedLanguages]: an id no IDE here has support for
     * is an ordinary answer, not an error.
     */
    val language: String? = null,
    /**
     * The runs of the file whose contents, joined in this order, are the fragment's text.
     *
     * One run for an ordinary literal. Several when the fragment was written as adjacent literals,
     * and several when it is a triple-quoted string, whose incidental indentation basedpython
     * strips — the runs are then what is left of each line, so the fragment is the text the program
     * will hold rather than the block as it is laid out in the source.
     */
    val ranges: List<Range> = emptyList(),
    /** What decided the language: `comment`, `declared` or `propagated`. */
    val origin: String? = null,
    /**
     * `by` reports the fragment's syntax errors itself — `invalid-regex` for a regular expression — so
     * an editor's own parser for the language need not. Absent where `by` does not, and from a `by`
     * that predates saying it.
     */
    val checked: Boolean = false,
)

/**
 * The document to look through, how much of it, and the tab size it is drawn with.
 *
 * Field names are the wire format and must match `ty_server`'s `AlignmentGroupsParams`, which is
 * `deny_unknown_fields`. [range] mirrors the one sent to `textDocument/inlayHint` so that both
 * questions are asked about the same span; a group that only partly overlaps it comes back whole,
 * since a column is a property of every member at once.
 */
data class ByAlignmentGroupsParams(
    val textDocument: TextDocumentIdentifier,
    val range: Range,
    /**
     * The columns between tab stops in the editor the hints are drawn in. `by` counts a tab before
     * the `=` to the next stop, so whether two lines share a column depends on it.
     */
    val tabSize: Int,
)

/** Assignments sharing one `=` column, which therefore have to be laid out together. */
data class ByAlignmentGroup(val members: List<ByAlignmentMember> = emptyList())

/** One assignment's contribution to the column. */
data class ByAlignmentMember(
    /**
     * The end of the target: where the padding starts, and where a variable's type hint for this
     * line is positioned. Hints are matched to members by this position.
     */
    val gapStart: Position,
    /** The `=`. */
    val gapEnd: Position,
    /**
     * The display column [gapStart] is drawn at: a wide character counts two, a combining mark
     * none, a tab reaches the next multiple of [ByAlignmentGroupsParams.tabSize]. Not
     * `gapStart.character`, which counts UTF-16 units.
     */
    val gapStartColumn: Int,
    /** The display column of the `=`, the same for every member of a group. */
    val gapEndColumn: Int,
)

/**
 * Which files were edited, and which tree is running.
 *
 * Field names are the wire format and must match `ty_server`'s `TranspileForBuildParams`, which is
 * `deny_unknown_fields`.
 */
data class ByTranspileForBuildParams(
    /**
     * Every file of the edit, in one request.
     *
     * One because the tree has one `_by_sourcemap.py` for all of them: an answer about a single
     * file can only carry the tree's map plus that file's entry, and writing several such answers
     * keeps the last one's map and loses every other edit's line table.
     */
    val textDocuments: List<TextDocumentIdentifier>,
    /**
     * The build tree the program is running out of.
     *
     * The IDE knows this and the server cannot: `by run` chooses a temp directory, and the only
     * thing that sees the name is the process that started the program.
     */
    val buildDirectory: String,
)

/**
 * What the edit's slots in the tree should now hold, or every reason they will not be recomputed.
 *
 * One type for both answers because the server sends one untagged shape: [refusals] is set on a
 * refusal and [files] on a success, and exactly one of them is. A refusal is of the whole set — `by`
 * hands back no bytes for part of an edit.
 */
data class ByRestage(
    /** One per distinct file asked about, in the order they were asked. */
    val files: List<ByRestaged>? = null,
    /**
     * The full new text of `_by_sourcemap.py` with the entry of every transpiled file of the set
     * moved, or null when nothing about the map changed.
     *
     * One text for the whole set and written once: it carries every file's entry, which is exactly
     * what a map per file could not.
     */
    val sourcemap: String? = null,
    /** Why the set will not be recomputed. Null when it was. */
    val refusals: List<ByRestageRefusal>? = null,
    /**
     * Whether the map's line tables moved, which a debugger holding them reads again; null from a `by`
     * that does not say. A map rewritten only to list the re-staged files leaves the tables as they
     * were, and a debugger told to read it again then holds a map whose list names files it has not
     * compiled ([sourcemap] alone is no longer the answer). A `by` from before the field rewrote the
     * map only when its tables moved, so for that `by` [sourcemap] being set is.
     */
    val remap: Boolean? = null,
)

/** One file's slot in the tree. */
data class ByRestaged(
    /** The file in the project this was produced from, as it was asked about. */
    val source: String? = null,
    /** Where the bytes go: absolute, inside the build directory. */
    val generated: String? = null,
    /** The full text to write there. */
    val content: String? = null,
    /** sha-256 of the source this was produced from. */
    val byDigest: String? = null,
    /** sha-256 of [content]. */
    val pyDigest: String? = null,
    /**
     * Whether these bytes differ from what the tree already holds.
     *
     * False is the file already being what the process is running, which is a different fact from
     * nothing being replaceable and must not be shown as one.
     */
    val changed: Boolean = false,
)

/**
 * Which saved modules to transpile again, and which run they are modules of.
 *
 * Field names are the wire format and must match `ty_server`'s `RetranspileParams`, which is
 * `deny_unknown_fields`.
 */
data class ByRetranspileParams(
    /** The saved `.by` modules, which the server reads from disk, as the program would load them. */
    val textDocuments: List<TextDocumentIdentifier>,
    /**
     * The run directory the program runs out of: the directory of the runner `by run` started it as,
     * which only whatever started the program knows. The server refuses one whose run another `by`
     * transpiled.
     */
    val runDirectory: String,
)

/** One reason `by` refused the set. */
data class ByRestageRefusal(
    /** The file this is about, or null when it is about the tree and so about every file. */
    val file: String? = null,
    /** Why, written for a user. */
    val refused: String? = null,
    /** What the checker said, when that is why. */
    val diagnostics: List<String> = emptyList(),
)

/** The document to look through. */
data class ByExplainTranspilationParams(val textDocument: TextDocumentIdentifier)

/** One construct found, and what the transpiler does with it. */
data class ByTranspilationNote(
    /** A short, stable name, e.g. `null-safe access`. */
    val construct: String? = null,
    /** The source it was written as. */
    val snippet: String? = null,
    /** What it lowers to, in a sentence. */
    val explanation: String? = null,
    /** The one-based line it is on. */
    val line: Int = 0,
)

/**
 * Which document, and which way.
 *
 * Field names are the wire format and must match `ty_server`'s `TranspileParams`, which is
 * `deny_unknown_fields` — a misspelling here is a refused request rather than a field quietly
 * ignored, which is the behaviour worth having.
 */
data class ByTranspileParams(
    val textDocument: TextDocumentIdentifier,
    /** When true, go the other way: python in, basedpython out. */
    val reverse: Boolean = false,
    /**
     * Text to transpile instead of the document's own, for a fragment that is not a file.
     *
     * A selection has no document of its own, and [textDocument] only says which one it came from
     * — the fragment is transpiled on its own, which is all a fragment can be.
     */
    val source: String? = null,
    /**
     * The text of the document the answer is about — see [dev.basedpython.pycharm.lsp.ByTextHash].
     * Taken out by the server's dispatcher before the params are read. With it, a `by` that
     * transpiles a document no editor holds answers from the file on disk.
     */
    val textHash: String? = null,
)

/** What came out, or why nothing did. Exactly one of the two is set. */
data class ByTranspileResponse(
    val source: String? = null,
    val error: String? = null,
)

/** The rule to look up, by the name a diagnostic reports it under. */
data class ByExplainRuleParams(val name: String)

// ---------------------------------------------------------------------------
// `buff`
// ---------------------------------------------------------------------------

/** The requests `buff` answers that LSP has no shape for. */
interface BuffServerExtensions {

    /** What one of the linter's rules means, or `null` if this server does not own it. */
    @JsonRequest("buff/explainRule")
    fun explainRule(args: BuffExplainRuleParams): CompletableFuture<ByRuleExplanation?>

    /**
     * The settings `buff` formats a document with, resolved from the configuration that governs it,
     * spelled as the configuration spells them. `null` for a document the editor has not opened; a
     * `buff` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("buff/formatSettings")
    fun formatSettings(args: BuffFormatSettingsParams): CompletableFuture<BuffFormatSettings?>

    /**
     * A text formatted as `buff` would format it in a document: with the settings it resolves for the
     * document, in the document's dialect. The code style page's preview, which only `buff` can
     * format. `null` for a document the editor has not opened, or a text that does not parse; not
     * advertised, so a `buff` from before the request answers `MethodNotFound`.
     */
    @JsonRequest("buff/formatSample")
    fun formatSample(args: BuffFormatSampleParams): CompletableFuture<String?>

    /**
     * Every rule `buff` can report, by code, with its linter, summary, status, whether the default
     * selection has it and what it means. What the rules' inspections are made from. A `buff` from
     * before the request answers `MethodNotFound`.
     */
    @JsonRequest("buff/rules")
    fun rules(): CompletableFuture<List<BuffRule>?>

    /** Every linter `buff` takes rules from, as `buff linter` lists them. */
    @JsonRequest("buff/linters")
    fun linters(): CompletableFuture<List<BuffLinter>?>

    /** Every option and section of `buff`'s configuration, as `buff config` describes them. */
    @JsonRequest("buff/configOptions")
    fun configOptions(): CompletableFuture<List<BuffConfigOption>?>
}

/** A rule `buff` reports diagnostics under: the `code` of each of them. */
data class BuffRule(
    /** `F401`. */
    val code: String = "",
    /** `unused-import`. */
    val name: String = "",
    /** The prefix of its linter in `buff/linters`: `F`. */
    val linter: String? = null,
    /** One line, in markdown. */
    val summary: String? = null,
    /** `always`, `sometimes` or `none`. */
    val fix: String? = null,
    /** `stable`, `preview` or `deprecated`. */
    val status: String? = null,
    /** Whether the rules a configuration that names none applies include it. */
    val defaultSelected: Boolean = false,
    /** What the rule means, in markdown: what `buff rule` prints for it. */
    val documentation: String? = null,
)

/** A linter `buff` takes rules from: `F`, Pyflakes. */
data class BuffLinter(
    val prefix: String = "",
    val name: String = "",
    val url: String? = null,
    /** The prefixes it divides its rules into, as pycodestyle's `E` and `W`; absent for one that has none. */
    val categories: List<BuffLinterCategory>? = null,
)

/** A part of a linter's rules under a prefix of its own. */
data class BuffLinterCategory(
    val prefix: String = "",
    val name: String = "",
)

/** An option of `buff`'s configuration, or a section of it. */
data class BuffConfigOption(
    /** Dotted, from the top of `[tool.ruff]`: `lint.select`, `lint.isort`. */
    val name: String = "",
    /** `field` or `section`. */
    val kind: String = "",
    /** In markdown. */
    val doc: String? = null,
    /** As TOML. */
    val default: String? = null,
    /** `list[RuleSelector]`, `"dependents" | "dependencies"`. */
    val valueType: String? = null,
    /** A TOML example. */
    val example: String? = null,
    val scope: String? = null,
    val deprecated: BuffDeprecation? = null,
)

/** Since when an option is deprecated, and what to use instead. */
data class BuffDeprecation(
    val since: String? = null,
    val message: String? = null,
)

/** The document to ask about. */
data class BuffFormatSettingsParams(val textDocument: TextDocumentIdentifier)

/** The text to format, and the document whose settings and dialect to format it with. */
data class BuffFormatSampleParams(val textDocument: TextDocumentIdentifier, val text: String)

/** What `buff/formatSettings` answers. */
data class BuffFormatSettings(
    val lineLength: Int? = null,
    val indentWidth: Int? = null,
    /** `space` or `tab`. */
    val indentStyle: String? = null,
    /** `double`, `single` or `preserve`. */
    val quoteStyle: String? = null,
    /** `auto`, `lf`, `cr-lf` or `native`. */
    val lineEnding: String? = null,
    /** The URI of the file the settings were read from; `null` when no file configures the document. */
    val configurationFile: String? = null,
)

/** The rule to look up, by either of the two names it has: a code (`F401`) or a name. */
data class BuffExplainRuleParams(val code: String)

/**
 * What a rule is, ready to show.
 *
 * One type for both servers, because the two answer the same question about disjoint sets of rules,
 * and a caller that had to care which one replied would be carrying that split for no reason. The
 * linter fills in [code]; the type checker's rules have no code and fill in [summary] instead.
 */
data class ByRuleExplanation(
    val name: String? = null,
    val code: String? = null,
    val summary: String? = null,
    /** The full explanation, in markdown. */
    val documentation: String? = null,
)

/**
 * The `buff` language server, extended with the request above.
 *
 * A named interface because `LspClientDescriptor.lsp4jServerClass` takes a class, and it has to be
 * one that is both a [org.eclipse.lsp4j.services.LanguageServer] and carries the extension.
 */
interface BuffLanguageServer : org.eclipse.lsp4j.services.LanguageServer, BuffServerExtensions

/**
 * A reference `by/references` answers: where it is, and what it does with the name — `import`,
 * `isinstance`, `typeHint`, `superclass`, `write`, `read`, or `declaration`, the first of them that
 * holds, from the top.
 */
data class ByReference(
    val uri: String? = null,
    val range: Range? = null,
    val kind: String? = null,
)

/** A class of the document, by [selectionRange], its name, and the [members] it inherits. */
data class ByInheritingClass(
    val selectionRange: Range? = null,
    val members: List<ByInheritedMember> = emptyList(),
)

/**
 * A member a class inherits: a document symbol of its superclass's file at [uri], with that
 * superclass as [containerName] and its module as [containerModule].
 */
data class ByInheritedMember(
    val name: String? = null,
    val kind: SymbolKind? = null,
    /** The signature, `(self) -> str`; absent where the symbol has none. */
    val detail: String? = null,
    val containerName: String? = null,
    /** Absent for a superclass in a file no module is imported from. */
    val containerModule: String? = null,
    val uri: String? = null,
    val range: Range? = null,
    val selectionRange: Range? = null,
)

/** A rule `by` reports diagnostics under: the `code` of each of them. */
data class ByRule(
    val name: String = "",
    /** One line. */
    val summary: String? = null,
    /** `ignore`, `warn` or `error`: its level where the configuration names none. */
    val defaultLevel: String? = null,
    /** `stable`, `preview` or `deprecated`. */
    val status: String? = null,
    /** What the rule means, in markdown: what `by explain rule` prints for it. Absent from a `by` from before it. */
    val documentation: String? = null,
)

/** An HTTP route `by/endpoints` names. */
data class ByEndpoint(
    /** `fastapi` or `django`. */
    val framework: String? = null,
    /** Upper case; empty for a route serving every method, as each of django's does. */
    val methods: List<String> = emptyList(),
    /** The whole path, every prefix it is mounted under included, its parameters as the route writes them. */
    val path: String? = null,
    /** The function, or for a django class-based view the class, that answers it. */
    val handler: ByEndpointSymbol? = null,
    /** Where the route is declared: the decorator, the `add_api_route(...)` or the `path(...)`. */
    val declaration: ByEndpointSymbol? = null,
    /** The FastAPI application serving it, or the urlconf django starts at; absent for a router no application includes. */
    val application: ByEndpointSymbol? = null,
    /** Each parameter written in [path], in order; empty from a `by` that sends none. */
    val parameters: List<ByEndpointParameter> = emptyList(),
)

/**
 * A path parameter: its [name], the python [type] its value arrives as (`int` for django's
 * `<int:pk>`, the annotation for FastAPI's), and the stretch of [ByEndpoint.path] it is written as,
 * [start] to [end] in UTF-16 units — `<int:pk>` or `{pk}` whole.
 */
data class ByEndpointParameter(
    val name: String? = null,
    val type: String? = null,
    val start: Int = 0,
    val end: Int = 0,
)

/** A declaration by its qualified [name], where it is, and its name's range as [selectionRange]. */
data class ByEndpointSymbol(
    val name: String? = null,
    val uri: String? = null,
    val range: Range? = null,
    val selectionRange: Range? = null,
)

/** What `by/djangoStructure` answers: every django project of the session. */
data class ByDjangoStructure(val projects: List<ByDjangoProject> = emptyList())

/** One django project: a settings module and the apps it installs. */
data class ByDjangoProject(
    /** The settings module; its name is the dotted path. */
    val settings: ByEndpointSymbol? = null,
    /** `ROOT_URLCONF`'s module. */
    val urlconf: ByEndpointSymbol? = null,
    /** `INSTALLED_APPS`, in their order. */
    val apps: List<ByDjangoApp> = emptyList(),
    /** The `manage.py` that sets this settings module, which commands, the server and the console run through. */
    val manage: ByEndpointSymbol? = null,
    /** Every command `manage.py` runs — django's own, each installed app's — by name. */
    val commands: List<ByDjangoCommand> = emptyList(),
    /** `DATABASES`, by alias. */
    val databases: List<ByDjangoDatabase> = emptyList(),
)

/** A management command: what `manage.py <name>` runs. */
data class ByDjangoCommand(
    val name: String? = null,
    /** The label of the app defining it, `django` for django's own. */
    val app: String? = null,
    /** Its `help`, when that is a literal. */
    val help: String? = null,
    /** The `Command` class. */
    val symbol: ByEndpointSymbol? = null,
)

/** Which command `by/djangoCommand` is asked of: [settings] is the [ByDjangoProject.settings] it is a command of. */
data class ByDjangoCommandParams(val command: String, val settings: String? = null)

/** A command's arguments in its parser's order, or why django could not be set up to read them. */
data class ByDjangoCommandArguments(
    val help: String? = null,
    val arguments: List<ByDjangoArgument> = emptyList(),
    val error: String? = null,
)

/** One argument of a management command: an option, or a positional when it has no [flags]. */
data class ByDjangoArgument(
    val name: String? = null,
    /** As declared, `-v` and `--verbosity`. */
    val flags: List<String> = emptyList(),
    /** One of the constants; a kind this does not know is one value. */
    val kind: String? = null,
    val required: Boolean = false,
    val help: String? = null,
    val metavar: String? = null,
    val default: String? = null,
    val choices: List<String> = emptyList(),
    /** Whether every command has it. */
    val general: Boolean = false,
) {
    companion object {
        /** Takes no value. */
        const val FLAG = "flag"

        /** Takes one. */
        const val VALUE = "value"

        /** Takes several at once. */
        const val LIST = "list"

        /** Takes one each time it is given. */
        const val APPEND = "append"

        /** Takes none, and counts. */
        const val COUNT = "count"
    }
}

/**
 * One of `DATABASES`, as the settings write it: never its password. [name] is `NAME`, which for
 * sqlite is a file, given absolute as django resolves it when the settings build it from `BASE_DIR`.
 */
data class ByDjangoDatabase(
    val alias: String? = null,
    /** `ENGINE`'s dotted path: `django.db.backends.sqlite3`, `django.db.backends.postgresql`. */
    val engine: String? = null,
    val name: String? = null,
    val host: String? = null,
    val port: String? = null,
    val user: String? = null,
    /** Where the entry is written. */
    val symbol: ByEndpointSymbol? = null,
)

/** An installed app and what django finds in it. */
data class ByDjangoApp(
    /** `AppConfig.label`: `polls`, `auth`. */
    val label: String? = null,
    /** The app's module: `polls`, `django.contrib.auth`. */
    val name: String? = null,
    /** Its `AppConfig` class, when it has one. */
    val config: ByEndpointSymbol? = null,
    /** Its package, when found. */
    val module: ByEndpointSymbol? = null,
    /** Not in the workspace: `django.contrib.*`, site-packages. Listed with its models only. */
    val external: Boolean = false,
    val models: List<ByDjangoModel> = emptyList(),
    val admins: List<ByDjangoAdmin> = emptyList(),
    val views: List<ByDjangoView> = emptyList(),
    val forms: List<ByEndpointSymbol> = emptyList(),
    val serializers: List<ByEndpointSymbol> = emptyList(),
    val receivers: List<ByDjangoReceiver> = emptyList(),
    /** `management/commands/<name>.py`; each one's name is the command's. */
    val commands: List<ByEndpointSymbol> = emptyList(),
)

data class ByDjangoModel(
    /** The class; its name is the class name. */
    val symbol: ByEndpointSymbol? = null,
    val abstract: Boolean = false,
    val proxy: Boolean = false,
    /** Declared on it, in source order; an inherited one says where from. */
    val fields: List<ByDjangoField> = emptyList(),
    /** The admin classes registering it. */
    val admins: List<ByEndpointSymbol> = emptyList(),
    /** Registered in the admin at all — `admin.site.register(Tag)` names no class. */
    val inAdmin: Boolean = false,
)

data class ByDjangoField(
    /** The assignment's target. */
    val symbol: ByEndpointSymbol? = null,
    /** The field class: `CharField`, `ForeignKey`. */
    val kind: String? = null,
    /** What instance access gives, as `by` renders a type: `str`, `int | None`, `Author`. */
    val type: String? = null,
    /** `app_label.Model` of the abstract base it comes from. */
    val inheritedFrom: String? = null,
    val relation: ByDjangoRelation? = null,
)

data class ByDjangoRelation(
    /** `foreignKey`, `oneToOne` or `manyToMany`. */
    val kind: String? = null,
    /** `app_label.Model`, resolved. */
    val target: String? = null,
    val targetSymbol: ByEndpointSymbol? = null,
    /** The reverse accessor as django names it: `choices`, `book_set`. */
    val relatedName: String? = null,
)

data class ByDjangoAdmin(
    val symbol: ByEndpointSymbol? = null,
    /** `app_label.Model` each registers it for; empty for an inline. */
    val models: List<String> = emptyList(),
    /** False when nothing registers it. */
    val registered: Boolean = true,
    /** A `TabularInline` or `StackedInline`. */
    val inline: Boolean = false,
)

data class ByDjangoView(
    /** The function, or the class of a class-based view. */
    val symbol: ByEndpointSymbol? = null,
    /** `function` or `class`. */
    val kind: String? = null,
    /** The full paths reaching it, as `by/endpoints` writes them. */
    val routes: List<String> = emptyList(),
    /** The templates it renders — `template_name`, `render(request, "…")` — each named as written and at its file. */
    val templates: List<ByEndpointSymbol> = emptyList(),
)

data class ByDjangoReceiver(
    val symbol: ByEndpointSymbol? = null,
    /** `post_save`, or the dotted path of a custom `Signal`. */
    val signal: String? = null,
    /** `app_label.Model` when `sender=` names one. */
    val sender: String? = null,
)

/**
 * A merge's three versions, each a whole file, and its conflicts. [uri] names the file they are
 * versions of: its extension says how they are parsed, and the isort configuration buff reads for it
 * sorts imports.
 */
data class ByMergeConflictsParams(
    val base: String,
    val ours: String,
    val theirs: String,
    val conflicts: List<ByMergeConflict>,
    val uri: String? = null,
)

/** The lines a conflict spans in each version, 0-based with `end` excluded. */
data class ByMergeConflict(val base: ByLineSpan, val ours: ByLineSpan, val theirs: ByLineSpan)

data class ByLineSpan(val start: Int, val end: Int)

/** A text to find what a diff may ignore in, and the file it is a version of, as for [ByMergeConflictsParams]. */
data class ByDiffIgnoredRangesParams(val text: String, val uri: String? = null)

/** Each import statement, and the text the tokenizer discards without its being significant. */
data class ByDiffIgnoredRanges(val imports: List<Range> = emptyList(), val formatting: List<Range> = emptyList())

/** A file or folder in the project whose `api.lock` is asked for; without one, `by`'s first project. */
data class ByApiLockParams(val uri: String? = null)

/**
 * A project's `api.lock`: where the project writes it ([uri]), its [text] as generated now, the
 * python target it is generated for (`default` or a version, read from the lockfile's `#python:`
 * header), whether the lockfile [exists], and the 0-based line of the lockfile — on disk, or as an
 * editor holds it — where it first differs from [text]; `null` when it is up to date or missing. A
 * difference in the `#tool:by=` line alone is not stale.
 */
data class ByApiLock(
    val uri: String,
    val text: String,
    val python: String,
    val exists: Boolean,
    val staleLine: Int? = null,
)

/** A merge's three versions of a file, each whole, and [merged], the file it wrote with every conflict resolved. */
data class ByReconcileMergeImportsParams(
    val base: String,
    val ours: String,
    val theirs: String,
    val merged: String,
    val uri: String? = null,
)

/** Edits to the merged text, in order, or the choice nothing in the versions settles. */
data class ByReconciledImports(val edits: List<TextEdit> = emptyList(), val choice: ByImportChoice? = null)

/**
 * A name the merged code reads that the versions import from different places, or that the merged
 * imports bind twice: each version's statements binding it, where in the merged text its import
 * belongs, and the lines of the merged imports binding it and nothing else, which what is chosen replaces.
 */
data class ByImportChoice(
    val name: String,
    val imports: List<ByVersionImports> = emptyList(),
    val position: Position,
    val bindings: List<Range> = emptyList(),
)

/** One version's — `ours`, `base` or `theirs` — import statements binding a name. */
data class ByVersionImports(val version: String, val statements: List<String> = emptyList())

/** A file or folder of the project asked about (the first project without one), and whether to set the integration up. */
data class ByGitMergeIntegrationParams(val uri: String? = null, val enable: Boolean? = null)

/**
 * Whether git merges a project with `by merge-driver`: [enabled] when every pattern is merged by a
 * driver that is there and is the command `by` writes for itself; whether the project is in a git
 * work tree ([repository]); the uri of its `.gitattributes`; the patterns git does not merge with the
 * driver; the command `merge.by.driver` runs (`null` where unset), whether the `by` it names exists
 * ([driverFound]) and whether it is exactly what `by` writes now ([driverCurrent]).
 */
data class ByGitMergeIntegration(
    val enabled: Boolean,
    val repository: Boolean,
    val attributes: String? = null,
    val missingAttributes: List<String> = emptyList(),
    val driver: String? = null,
    val driverFound: Boolean = false,
    val driverCurrent: Boolean = false,
)

/** The text typed into a console so far, each line ending in a newline, the one Enter adds included. */
data class ByInputStatusParams(val text: String)

/**
 * Whether a console's input can run: `complete`, `incomplete` — it needs more lines — or `invalid` —
 * no more lines can make it valid, and running it reports why.
 */
data class ByInputStatus(val status: String? = null)
