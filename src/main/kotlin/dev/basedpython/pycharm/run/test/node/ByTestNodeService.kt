package dev.basedpython.pycharm.run.test.node

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.ide.trustedProjects.TrustedProjectsLocator
import dev.basedpython.pycharm.lsp.ByCommandFlags
import dev.basedpython.pycharm.lsp.ByLspLifecycleListener
import dev.basedpython.pycharm.lsp.ByServerRoots
import dev.basedpython.pycharm.lsp.ByServerStatus
import dev.basedpython.pycharm.lsp.LspServerStateService
import dev.basedpython.pycharm.run.model.ByCollectionOutputAnswer
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByProjectTests
import dev.basedpython.pycharm.run.model.ByTestItem
import dev.basedpython.pycharm.run.test.ByTestCollection
import dev.basedpython.pycharm.run.test.tree.ByTestSources
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.util.BasedPythonBundle
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import com.intellij.platform.ide.progress.withBackgroundProgress
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly


/**
 * Holds the test tree for one project.
 *
 * ## Where the tree comes from
 *
 * From `by/testItems` ([ByProgramModel.projectTests]): pytest's collection, which `by` runs in the
 * background, or `by`'s reading of the text, as Settings' *Collect tests with* says and as `by` can
 * ([ByTestCollection]). It is shown whenever the program model has it again ([ByProgramModel.CHANGED]):
 * a moment after the project's files change, while typing in a file a `by` reads, when `by` says it
 * changed, and whenever the server starts. What pytest refused is shown as error nodes, a file whose
 * text is not the one pytest collected is marked as edited since, and whether a collection is running,
 * whether it failed and why pytest cannot collect go in the state.
 *
 * Nothing here starts a process. The plugin ran `by run pytest --collect-only` itself on *Refresh*, and
 * a plain `pytest --collect-only` beside it, which collected the project by another route than the
 * tree's, and refused a project with a `by check` error that `by` collects; *Refresh* now has `by`
 * collect again ([ByProgramModel.collectAgain]), and *View Collection Output* shows what `by`'s own
 * collection wrote ([showCollectionOutput]).
 */
@Service(Service.Level.PROJECT)
internal class ByTestNodeService(
    private val project: Project,
    private val scope: CoroutineScope,
) : Disposable {

    /** Nothing to release: this exists so listeners can be tied to the service's own lifetime. */
    override fun dispose() = Unit

    /** What the view has to show right now. */
    sealed interface State {
        /**
         * Nothing known yet: the server has not answered, or is not running. Which of those is
         * [ByServerStatus.of] and [ByProgramModel.askingForTests], which a view asks when it draws this,
         * and is told of again whenever it changes ([addListener]).
         */
        data object Idle : State

        /**
         * The server's tests, errors included as nodes: [collecting] while `by` runs pytest's collection,
         * whose answer will replace this one, [unavailable] saying why pytest cannot collect, when the
         * tests are `by`'s reading for that reason, and [failed] when the last collection failed because
         * of an error ([dev.basedpython.pycharm.run.model.ByTestCollectionFacts.failed]), [failedAt] the
         * file it names, if any.
         */
        data class Collected(
            val tree: ByTestNode,
            val collecting: Boolean = false,
            val unavailable: String? = null,
            val failed: Boolean = false,
            val failedAt: VirtualFile? = null,
            /** What *Collect Again* had pytest collect where the tests are the text's: see [ByProgramModel.collectAgain]. */
            val onRequest: Boolean = false,
        ) : State
    }

    @Volatile
    var state: State = State.Idle
        private set

    /**
     * The project's one *View Collection Output* tab, so asking twice rewrites it instead of stacking
     * tabs. Held here rather than on the project, whose user data outlives the plugin. EDT only.
     */
    private var outputFile: LightVirtualFile? = null

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /**
     * What the last run said about each test, keyed by the pytest node id the tree stores as a
     * node's target.
     *
     * Outcomes outlive the run that produced them and are only replaced per test, so running one
     * test leaves every other result standing. A new tree does not clear them either: rediscovering
     * the same tests is no reason to forget how they did, and anything that has genuinely gone stops
     * being looked up the moment it leaves the tree.
     */
    @Volatile
    var outcomes: Map<String, ByTestState> = emptyMap()
        private set

    private val outcomeListeners = CopyOnWriteArrayList<() -> Unit>()

    init {
        val connection = project.messageBus.connect(this)
        connection.subscribe(ByProgramModel.CHANGED, Runnable { showStatic() })
        // Why there is no tree yet changes with these; nothing else says so.
        connection.subscribe(
            ByLspLifecycleListener.TOPIC,
            object : ByLspLifecycleListener {
                override fun serverInitialized(serverName: String) = serverChanged()
                override fun serverStopped(serverName: String, shutdownNormally: Boolean) = serverChanged()
            },
        )
        // Heard as the located project, which every trust is told as: one given by path names none.
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(
            TrustedProjectsListener.TOPIC,
            object : TrustedProjectsListener {
                override fun onProjectTrusted(locatedProject: TrustedProjectsLocator.LocatedProject) = serverChanged()
                override fun onProjectUntrusted(locatedProject: TrustedProjectsLocator.LocatedProject) = serverChanged()
            },
        )
    }

    /**
     * Something that decides why there is no tree yet changed: `by` started or stopped, the project's
     * trust, or Settings. Looks for the binary again and has the view drawn again. Any thread.
     */
    fun serverChanged() {
        LspServerStateService.getInstance(project).refresh { listeners.forEach { it() } }
    }

    /** Where the project's `by` is, which says why the state is [State.Idle]. Reads nothing slow; any thread. */
    fun serverStatus(): ByServerStatus = statusForTests ?: ByServerStatus.of(project)

    /** What [serverStatus] says, when a test says: a headless IDE trusts every project and runs no `by`. */
    @Volatile
    private var statusForTests: ByServerStatus? = null

    /** Has [serverStatus] say [status], telling nobody; null puts the real one back. */
    @TestOnly
    fun statusForTests(status: ByServerStatus?) {
        statusForTests = status
    }

    /** Shows nothing from `by` yet, with `by` [status]; null puts the real one back. */
    @TestOnly
    fun showIdleForTests(status: ByServerStatus?) {
        statusForTests = status
        setState(State.Idle)
    }

    /** Registers [listener], called on the EDT after every [state] change, until [parent] is disposed. */
    fun addListener(parent: Disposable, listener: () -> Unit) {
        listeners += listener
        Disposer.register(parent) { listeners -= listener }
    }

    /**
     * Registers [listener], called on the EDT after every [outcomes] change.
     *
     * Separate from [addListener] because the two mean different things to a view: a new tree
     * changes which nodes exist and costs a rebuild, while an outcome changes only what a row looks
     * like — and a run reports one of those per test, far too often to rebuild a tree for.
     */
    fun addOutcomeListener(parent: Disposable, listener: () -> Unit) {
        outcomeListeners += listener
        Disposer.register(parent) { outcomeListeners -= listener }
    }

    /**
     * Marks every test under any of [targets] (an empty list meaning all of [source]) as running, in
     * one change: a launch of several selected tests reports them once rather than once per target.
     *
     * Called when a run is launched rather than when a test reports, because pytest's `-v` output
     * gives no earlier moment: it prints the node id and the outcome on one line, so a parsed run
     * only learns a test existed once it is over. What *is* known at launch is the scope that was
     * asked for, and showing that is the difference between a view that reacts and one that sits
     * still until the whole suite is done.
     *
     * Outcomes overwrite these as they arrive, and [clearRunning] sweeps up whatever never reported.
     */
    fun markRunning(targets: List<String>, source: ByTestSource) {
        val tree = (state as? State.Collected)?.tree ?: return
        val running = HashMap(outcomes)
        forEachTest(tree) { node ->
            if (node.source == source && node.target != null && (targets.isEmpty() || targets.any { covers(it, node.target) })) {
                running[node.target] = ByTestState.RUNNING
            }
        }
        if (running == outcomes) return
        outcomes = running
        fireOutcomes()
    }

    /** True when a run of [target] includes [nodeId]. */
    private fun covers(target: String, nodeId: String): Boolean = when {
        nodeId == target -> true
        // The boundaries matter: `tests/test_a.py` must not swallow `tests/test_ab.py`, while
        // `…::test_param` has to take its `[1-2]` cases with it.
        else -> nodeId.startsWith("$target::") || nodeId.startsWith("$target/") ||
            nodeId.startsWith("$target[")
    }

    private fun forEachTest(node: ByTestNode, action: (ByTestNode) -> Unit) {
        if (node.children.isEmpty()) action(node) else node.children.forEach { forEachTest(it, action) }
    }

    /** Records [state] for the test [nodeId], as reported by a run. */
    fun setOutcome(nodeId: String, state: ByTestState) {
        outcomes = outcomes + (nodeId to state)
        fireOutcomes()
    }

    /**
     * Clears anything still [ByTestState.RUNNING], for when a run ends without reporting them.
     *
     * A stopped run, a crashed interpreter, a test that killed the process: the tests it had
     * started would otherwise spin in the view until the next collection.
     */
    fun clearRunning() {
        val stuck = outcomes.filterValues { it == ByTestState.RUNNING }
        if (stuck.isEmpty()) return
        outcomes = outcomes - stuck.keys
        fireOutcomes()
    }

    private fun fireOutcomes() {
        ApplicationManager.getApplication().invokeLater(
            { outcomeListeners.forEach { it() } },
            ModalityState.any(),
            project.disposed,
        )
    }

    /** Shows the server's answer, when there is one; asks for one when there is not. */
    fun showStatic() {
        val tests = model.projectTests() ?: run {
            // Still nothing, but asked for now, or no longer being asked for, either of which the view says.
            if (state == State.Idle) setState(State.Idle)
            return
        }
        val collection = tests.collection
        setState(
            State.Collected(
                buildTree(staticCollection(tests)),
                collecting = collection.collecting,
                unavailable = collection.unavailable,
                failed = collection.failed,
                failedAt = collection.failedAt,
                onRequest = collection.onRequest,
            ),
        )
    }

    /** The *Collect Again* running, until `by` answers it or it is stopped. */
    @Volatile
    private var collectingAgain: Job? = null

    /** Whether a *Collect Again* is waiting for `by`'s collection, which [stopCollecting] stops. */
    val isCollectingAgain: Boolean get() = collectingAgain?.isActive == true

    /**
     * *Collect Again*: has `by` collect every project's tests again ([ByProgramModel.collectAgain]),
     * under a background progress the user can cancel, as the toolbar's button can while it runs
     * ([stopCollecting]); the answer comes as any other does ([showStatic]). Nothing while one runs: the
     * button stops that one instead. Any thread.
     */
    fun refresh() {
        synchronized(this) {
            if (isCollectingAgain) return
            collectingAgain = scope.launch {
                withBackgroundProgress(project, BasedPythonBundle.message("testNodes.progress.collectAgain"), cancellable = true) {
                    model.collectAgain()
                }
            }.also { it.invokeOnCompletion { fire() } }
        }
        fire()
    }

    /** Stops the *Collect Again* running, cancelling its request; `by` goes on collecting where the tests are pytest's. */
    fun stopCollecting() {
        collectingAgain?.cancel()
    }

    /**
     * Opens what the last collection of the project holding [at] wrote, as `by` tells of it, in a
     * read-only tab, rewriting the tab when it is open already. With no [at], the project of the file a
     * failure names, else of the first test file, else of the first workspace folder: `by` is always
     * sent a uri, as with none it answers for its first project, and a folder above a project's root is
     * in none. Any thread; asks off the EDT.
     */
    fun showCollectionOutput(at: VirtualFile? = null) {
        scope.launch {
            val text = collectionOutputText(at)
            withContext(Dispatchers.EDT) { open(text) }
        }
    }

    /** The text [showCollectionOutput] opens. Waits for `by`: off the EDT. */
    suspend fun collectionOutputText(at: VirtualFile? = null): String {
        val answer = (at ?: outputLocation())?.let { model.testCollectionOutput(it) } ?: ByCollectionOutputAnswer.NoneYet
        val static = BasedPythonSettings.getInstance(project).testCollection == ByTestCollection.STATIC
        return ByCollectionOutput.render(answer, static)
    }

    /** Where [showCollectionOutput] asks about when it is not told: see there. */
    private fun outputLocation(): VirtualFile? {
        (state as? State.Collected)?.failedAt?.takeIf { it.isValid }?.let { return it }
        model.projectTests()?.byFile?.keys?.firstOrNull { it.isValid }?.let { return it }
        return ByServerRoots.of(project).firstOrNull()
    }

    /**
     * Opens [text] in the project's one output tab. Read-only except for the moment it is rewritten: a
     * log of something that already happened, where an accidental keystroke can only lose what it said.
     */
    private suspend fun open(text: String) {
        if (project.isDisposed) return
        val file = outputFile ?: LightVirtualFile(ByCollectionOutput.FILE_NAME, PlainTextFileType.INSTANCE, "").also { outputFile = it }
        val document = FileDocumentManager.getInstance().getDocument(file)
        if (document == null) {
            file.setContent(null, text, false)
        } else {
            edtWriteAction {
                document.setReadOnly(false)
                document.setText(text)
                document.setReadOnly(true)
            }
        }
        OpenFileDescriptor(project, file).navigate(true)
    }

    /**
     * The server's answer, as the node ids pytest would report for it: in place when the server that
     * gave it says its `by run` takes `--in-place` ([ByCommandFlags.runsInPlace]), as a run of the test
     * then names it, so a node's target and the outcomes a run reports for it are spelled alike.
     */
    private fun staticCollection(tests: ByProjectTests): ByCollection {
        val inPlace = ByCommandFlags.ofRunning(project).runsInPlace

        /** The path a node id names [file] by, and how it is read; null for a file not to show. */
        fun place(file: VirtualFile): Pair<String, ByTestSource>? {
            if (!file.isValid) return null
            val transpiled = file.extension == BY_EXTENSION
            // In place every test module is collected where the project holds it. Otherwise a
            // `.by` is collected where `by run` stages it, which is how every node id the tree and
            // a run speak in names it, and a `.py` by plain pytest in the project, as itself.
            val nodePath = (if (transpiled && !inPlace) model.stagedPath(file) else ByTestSources.relativePath(project, file))
                ?: return null
            val source = when {
                inPlace -> ByTestSource.IN_PLACE
                transpiled -> ByTestSource.TRANSPILED
                else -> ByTestSource.PYTHON
            }
            return nodePath to source
        }

        val collection = tests.collection
        return ByCollection(
            nodes = tests.byFile.flatMap { (file, items) ->
                val (nodePath, source) = place(file) ?: return@flatMap emptyList()
                items.flatMap(::leaves).map { ByCollectedNode("$nodePath::${it.id}", source) }
            },
            errors = collection.fileErrors.flatMap { (file, errors) ->
                val (nodePath, source) = place(file) ?: return@flatMap emptyList()
                errors.map { ByCollectionError(nodePath, it.message, source, it.line, it.summary) }
            } + collection.errors.map { error ->
                val placed = error.file?.let(::place)
                ByCollectionError(placed?.first, error.message, placed?.second ?: ByTestSource.TRANSPILED, summary = error.summary)
            },
            unsavedFiles = collection.unsaved.mapNotNullTo(LinkedHashSet()) { place(it)?.first },
        )
    }

    /**
     * The tests [item] is: a class's, a parametrized test's cases where `by` named them, and a test
     * itself where it named none; a test's cases hang off it in the tree ([ByTestNodes]).
     */
    private fun leaves(item: ByTestItem): List<ByTestItem> = when {
        !item.runnable -> emptyList()
        item.runnableChildren.isEmpty() -> if (item.isClass) emptyList() else listOf(item)
        else -> item.runnableChildren.flatMap(::leaves)
    }

    /** The tree for [collection], its transpiled files named as the sources `by` staged them from. */
    private fun buildTree(collection: ByCollection): ByTestNode =
        ByTestNodes.build(collection, rootName()) { staged -> model.stagedFile(staged)?.name }

    private val model: ByProgramModel get() = ByProgramModel.getInstance(project)

    private fun rootName(): String = BasedPythonBundle.message("testNodes.root")

    private fun setState(next: State) {
        state = next
        fire()
    }

    /** Tells the views to draw again, on the EDT. */
    private fun fire() {
        ApplicationManager.getApplication().invokeLater(
            { listeners.forEach { it() } },
            ModalityState.any(),
            project.disposed,
        )
    }

    companion object {
        fun getInstance(project: Project): ByTestNodeService = project.service()

        private const val BY_EXTENSION = "by"
    }
}
