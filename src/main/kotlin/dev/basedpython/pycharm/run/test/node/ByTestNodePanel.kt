package dev.basedpython.pycharm.run.test.node

import com.intellij.ide.setToolTipText
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.ide.CopyProvider
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.ClientProperty
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.PopupHandler
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeSpeedSearch
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.tree.TreeUtil
import dev.basedpython.pycharm.BasedPythonIcons
import dev.basedpython.pycharm.lsp.ByServerStatus
import dev.basedpython.pycharm.lsp.reload.BasedPythonLspReloader
import dev.basedpython.pycharm.lsp.startByServer
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.settings.ui.BasedPythonSettingsPage
import dev.basedpython.pycharm.util.BasedPythonBundle
import java.awt.BorderLayout
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseEvent
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.TestOnly
import javax.swing.Icon
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.ToolTipManager
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

/**
 * The "basedpython Tests" tool window: the project's tests — as `by`'s pytest collection found them,
 * or as `by` reads them from the text — with the actions that make it useful: run, debug, and jump to
 * the source.
 *
 * What tests exist first, available before anything has run and without running anything. It then
 * carries the outcome of whatever has run since — from any run, since
 * [ByTestRunStateListener] listens to the SM runner rather than to this view's own buttons — so the
 * question "did that pass" is answered where the tests are listed, not only in the run window.
 */
internal class ByTestNodePanel(private val project: Project) :
    SimpleToolWindowPanel(true, true), Disposable {

    private val service = ByTestNodeService.getInstance(project)
    private val root = DefaultMutableTreeNode()
    private val model = DefaultTreeModel(root)
    private val tree = Tree(model)

    /**
     * Above the tree while the last collection failed because of an error, with a link to what it wrote:
     * pytest refused a file or something that is no file's, which the tree shows as error rows and which
     * stops a run of the project too, or it stopped before it collected anything, when the tree is
     * `by`'s reading of the text, which a user who chose pytest's collection has to be told, and why.
     */
    private val unavailableBanner = EditorNotificationPanel(EditorNotificationPanel.Status.Warning).apply {
        isVisible = false
        createActionLabel(BasedPythonBundle.message("testNodes.collectionFailed.showOutput")) {
            service.showCollectionOutput((service.state as? ByTestNodeService.State.Collected)?.failedAt)
        }
    }

    /** Per-node outcome, recomputed whenever the tree or the results change. */
    private var states: Map<ByTestNode, ByTestState> = emptyMap()

    /** The tree as collected, before filtering; what [states] are computed against. */
    private var collectedTree: ByTestNode? = null

    /**
     * Which outcomes to show; all of them until the user says otherwise.
     *
     * Declared above `init` on purpose: `init` renders, rendering filters, and a Kotlin property
     * declared below an init block is still null while that block runs.
     */
    private val visibleStates: MutableSet<ByTestState> = ByTestFilter.ALL.toMutableSet()

    init {
        // Visibility is decided per render: a root row is always a row, and a tree that has one can
        // never show its empty text. See [render].
        tree.isRootVisible = false
        tree.showsRootHandles = true
        // Shift-click, Cmd/Ctrl-click and Shift-arrows pick several rows, as in the platform's own
        // trees; every action reads the whole selection ([selectedNodes]).
        tree.selectionModel.selectionMode = TreeSelectionModel.DISCONTIGUOUS_TREE_SELECTION
        tree.cellRenderer = NodeRenderer({ states }, ::rootNote)
        // An error row's tooltip is its whole report; the tree asks the renderer for it.
        ToolTipManager.sharedInstance().registerComponent(tree)
        // Lets the running spinner actually spin: a cell renderer paints once per repaint, so the
        // icon has to be allowed to drive repaints of its own row.
        ClientProperty.put(tree, AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true)
        TreeSpeedSearch.installOn(tree)

        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                // The row clicked, whatever else is selected: a double-click is about one row.
                val path = TreeUtil.getPathForLocation(tree, event.x, event.y) ?: return false
                val node = nodeOf(path) ?: return false
                return ByTestNodeActions.navigate(project, node.target, node.source, node.line)
            }
        }.installOn(tree)

        PopupHandler.installPopupMenu(tree, popupActions(), POPUP_PLACE)

        val toolbar = ActionManager.getInstance().createActionToolbar(TOOLBAR_PLACE, toolbarActions(), true)
        toolbar.targetComponent = tree
        setToolbar(toolbar.component)
        setContent(JPanel(BorderLayout()).apply {
            add(unavailableBanner, BorderLayout.NORTH)
            add(JBScrollPane(tree), BorderLayout.CENTER)
        })

        // The toolbar too: *Collect Again* turns into *Stop Collecting* and back with the service's
        // state, and a toolbar in a window without focus would otherwise show the old one until the
        // mouse next moved over it (measured: still *Stop Collecting* 11 s after `by` had answered).
        // Only when it turns: a new update cancels the one running.
        var collectingShown = false
        service.addListener(this) {
            render()
            if (service.isCollectingAgain != collectingShown) {
                collectingShown = service.isCollectingAgain
                toolbar.updateActionsAsync()
            }
        }
        // An outcome changes what a row looks like, never which rows there are, so it repaints
        // rather than rebuilding — a run reports one of these per test, and rebuilding the tree
        // that often would collapse it under the user mid-run.
        service.addOutcomeListener(this) { outcomesChanged() }
        render()
    }

    override fun dispose() = Unit

    /**
     * Takes in a change of results.
     *
     * A repaint is enough while everything is shown — the rows are the same rows, only their icons
     * moved. With a filter on, an outcome can move a row *out* of the tree, so that needs the
     * rebuild [render] does.
     */
    private fun outcomesChanged() {
        if (visibleStates.containsAll(ByTestFilter.ALL)) recomputeStates() else render()
    }

    private fun recomputeStates() {
        states = collectedTree?.let { ByTestStates.of(it, service.outcomes) } ?: emptyMap()
        tree.repaint()
    }


    // ---- rendering ---------------------------------------------------------

    /** Rebuilds the tree from the service's current state, keeping what the user had expanded. */
    private fun render() {
        val state = service.state
        val collected = state as? ByTestNodeService.State.Collected
        val waiting = (state as? ByTestNodeService.State.Idle)?.let { waiting() }
        tree.setPaintBusy(collected?.collecting == true || waiting?.busy == true)
        renderBanner(collected)
        val source = collected?.tree
        renderEmptyText(state, waiting)

        val expanded = expandedPaths()
        val selected = selectedNodes().map(::keyOf)

        // States belong to the collected tree: computing them after filtering would ask a pruned
        // parent what its remaining children did, which is not what its icon should say.
        collectedTree = source
        states = source?.let { ByTestStates.of(it, service.outcomes) } ?: emptyMap()
        val shown = source?.let { ByTestFilter.apply(it, states, visibleStates) }

        root.userObject = shown
        root.removeAllChildren()
        shown?.children?.forEach { root.add(build(it)) }
        model.reload()
        // The root carries the total, which is worth a row — but only once there is something under
        // it, since a visible root is a row and a tree with a row shows no empty text.
        tree.isRootVisible = root.childCount > 0

        // A tree nobody has opened yet is more useful open: a collection of a handful of files is
        // read at a glance, while expanding hundreds of them is neither wanted nor cheap.
        if (expanded.isEmpty()) {
            if ((source?.testCount ?: 0) <= AUTO_EXPAND_LIMIT) TreeUtil.expandAll(tree) else expandRoot()
        } else {
            restoreExpanded(expanded)
        }
        selectKeys(selected)
    }

    /**
     * What the root row says after its count: that a collection is running, while the tree shows the one
     * before it, or that these are the tests *Collect Again* had pytest collect where the window shows
     * the text's. Painting calls it: it reads a field and takes no lock.
     */
    private fun rootNote(): String? {
        val collected = service.state as? ByTestNodeService.State.Collected ?: return null
        return when {
            collected.collecting -> BasedPythonBundle.message("testNodes.root.collecting")
            collected.onRequest && collected.unavailable == null -> BasedPythonBundle.message("testNodes.root.onRequest")
            else -> null
        }
    }

    /**
     * The banner above the tree: shown while the last collection failed because of an error, saying so,
     * and when pytest could not collect at all, that the tests are read from the text and pytest's first
     * line of why, the whole of it as the tooltip. Its link opens what the collection wrote.
     */
    private fun renderBanner(collected: ByTestNodeService.State.Collected?) {
        val unavailable = collected?.unavailable
        unavailableBanner.text = when {
            unavailable != null -> BasedPythonBundle.message("testNodes.collectionUnavailable", unavailable.lineSequence().first().trim())
            collected?.failed == true -> BasedPythonBundle.message("testNodes.collectionFailed")
            else -> ""
        }
        unavailableBanner.setToolTipText(unavailable?.let(ByErrorReports::tooltipHtml))
        unavailableBanner.isVisible = unavailable != null || collected?.failed == true
    }

    /**
     * The text shown when the tree has no rows.
     *
     * "No tests" is a conclusion the user has every right to disbelieve, since they can run `pytest
     * --collect-only` themselves and see some. So every empty state offers what `by`'s collection wrote,
     * which carries the command, its working directory and pytest's own report, and to collect again.
     */
    private fun renderEmptyText(state: ByTestNodeService.State, waiting: Waiting?) {
        val text = tree.emptyText
        text.clear()
        if (waiting != null) {
            text.setText(waiting.text)
            waiting.action?.let { (label, act) -> text.appendLine(label, SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { act() } }
            return
        }
        if ((state as? ByTestNodeService.State.Collected)?.collecting == true) {
            text.setText(BasedPythonBundle.message("testNodes.collecting"))
            return
        }
        // "No tests" and "no tests you asked to see" are different answers, and offering Refresh
        // for the second would send the user chasing a collection that is working fine.
        val filteredOut = state is ByTestNodeService.State.Collected && (collectedTree?.testCount ?: 0) > 0
        if (filteredOut) {
            text.setText(BasedPythonBundle.message("testNodes.empty.filtered"))
            text.appendLine(
                BasedPythonBundle.message("testNodes.action.filter.showAll"),
                SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES,
            ) {
                visibleStates.addAll(ByTestFilter.ALL)
                render()
            }
            return
        }
        text.setText(BasedPythonBundle.message("testNodes.empty"))
        text.appendLine(
            BasedPythonBundle.message("testNodes.action.viewOutput"),
            SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES,
        ) { service.showCollectionOutput() }
        text.appendLine(
            BasedPythonBundle.message("testNodes.empty.collect"),
            SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES,
        ) { service.refresh() }
    }

    /** What the tree says while it has nothing from `by`: why, whether that is worth a spinner, and what to do. */
    private class Waiting(@Nls val text: String, val busy: Boolean = false, val action: Pair<@Nls String, () -> Unit>? = null)

    /**
     * Why there is no tree yet, and the obvious thing to do about it where there is one.
     *
     * Before `by`'s first answer the tree said *No tests found.*, which is a conclusion: 4-10 s with a
     * debug `by` (13 s measured, `by` from main at `4b6d1214b` with its first answer held 8 s), and for
     * good in a project that is not trusted, where the IDE starts no `by` at all. Not trusting a project
     * is the user's choice, so that one is offered, as the platform asks it, and never made here.
     */
    private fun waiting(): Waiting {
        return when (service.serverStatus()) {
            ByServerStatus.STARTING -> Waiting(BasedPythonBundle.message("testNodes.waiting.starting"), busy = true)
            ByServerStatus.RUNNING -> if (ByProgramModel.getInstance(project).askingForTests) {
                Waiting(BasedPythonBundle.message("testNodes.waiting.collecting"), busy = true)
            } else {
                Waiting(BasedPythonBundle.message("testNodes.waiting.unanswered"), action = BasedPythonBundle.message("testNodes.waiting.askAgain") to {
                    ByProgramModel.getInstance(project).requestProjectRefresh()
                })
            }
            ByServerStatus.UNTRUSTED -> Waiting(
                BasedPythonBundle.message("testNodes.waiting.untrusted"),
                action = platformAction(TRUST_PROJECT_ACTION)?.let { trust -> BasedPythonBundle.message("testNodes.waiting.trust") to trust },
            )
            ByServerStatus.SWITCHED_OFF -> Waiting(BasedPythonBundle.message("testNodes.waiting.switchedOff"), action = BasedPythonBundle.message("testNodes.waiting.settings") to {
                BasedPythonSettingsPage.show(project)
            })
            ByServerStatus.NO_BINARY -> Waiting(BasedPythonBundle.message("testNodes.waiting.noBinary"), action = BasedPythonBundle.message("testNodes.waiting.settings") to {
                BasedPythonSettingsPage.show(project)
            })
            ByServerStatus.CRASHED -> Waiting(BasedPythonBundle.message("testNodes.waiting.crashed"), action = BasedPythonBundle.message("testNodes.waiting.restart") to {
                BasedPythonLspReloader.getInstance(project).restartNow()
            })
            ByServerStatus.STOPPED -> Waiting(BasedPythonBundle.message("testNodes.waiting.stopped"), action = BasedPythonBundle.message("testNodes.waiting.start") to {
                // resolving the binary can mean asking uv
                ApplicationManager.getApplication().executeOnPooledThread { if (!project.isDisposed) startByServer(project) }
            })
        }
    }

    /** Performs the action registered as [id], as though it were picked from this tree; null when there is none. */
    private fun platformAction(id: String): (() -> Unit)? {
        val action = ActionManager.getInstance().getAction(id) ?: return null
        return {
            val event = AnActionEvent.createEvent(action, DataManager.getInstance().getDataContext(tree), null, TOOLBAR_PLACE, ActionUiKind.NONE, null)
            ActionUtil.performAction(action, event)
        }
    }

    /**
     * Runs the selected nodes, or — with nothing selected, or the root among them — everything, which
     * is one launch per kind of test in the tree (see [ByTestNodeActions.runAll]). Several are run in
     * as few launches as their commands allow ([ByTestNodeActions.launches]).
     */
    private fun launch(executor: com.intellij.execution.Executor) {
        val picked = pickedToRun() ?: return ByTestNodeActions.runAll(project, executor, sourcesInTree())
        ByTestNodeActions.run(project, picked, executor)
    }

    /**
     * What running the selection runs: each selected node's target, top to bottom, but for a node under
     * another selected node, which running that one runs already, and an error row, which names nothing
     * pytest can run; null for everything, as with nothing selected or the root selected.
     */
    fun pickedToRun(): List<ByTestNodeActions.Picked>? {
        val paths = selectedPaths()
        if (paths.isEmpty() || paths.any { nodeOf(it)?.kind == ByTestNodeKind.ROOT }) return null
        return paths
            .filter { path -> paths.none { it !== path && it.isDescendant(path) } }
            .mapNotNull(::nodeOf)
            .filter { it.kind != ByTestNodeKind.ERROR }
            .mapNotNull { node -> node.target?.let { ByTestNodeActions.Picked(it, node.source) } }
    }

    /** Whether Run and Debug have anything to run: everything with nothing selected, else a selected row that is not an error. */
    private fun canRun(): Boolean {
        val nodes = selectedNodes()
        return nodes.isEmpty() || nodes.any { it.kind != ByTestNodeKind.ERROR }
    }

    /** Which kinds of test the current tree holds; empty before anything is collected. */
    private fun sourcesInTree(): Set<ByTestSource> {
        val root = root.userObject as? ByTestNode ?: return emptySet()
        val sources = LinkedHashSet<ByTestSource>()
        fun walk(node: ByTestNode) {
            if (node.kind == ByTestNodeKind.FILE) sources += node.source
            node.children.forEach(::walk)
        }
        walk(root)
        return sources
    }

    private fun build(node: ByTestNode): DefaultMutableTreeNode {
        val swing = DefaultMutableTreeNode(node)
        node.children.forEach { swing.add(build(it)) }
        return swing
    }

    private class NodeRenderer(
        private val states: () -> Map<ByTestNode, ByTestState>,
        /** What the root row says after its count: a collection running, or whose tests these are. */
        private val rootNote: () -> String?,
    ) : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree,
            value: Any?,
            selected: Boolean,
            expanded: Boolean,
            leaf: Boolean,
            row: Int,
            hasFocus: Boolean,
        ) {
            val node = (value as? DefaultMutableTreeNode)?.userObject as? ByTestNode ?: return
            val state = states()[node] ?: ByTestState.NOT_RUN
            icon = iconFor(node.kind, state)
            // Set or cleared on every row: the renderer is one component, painted for each.
            toolTipText = node.report?.let(ByErrorReports::tooltip)
            append(node.name)
            node.detail?.let {
                append("  $it", SimpleTextAttributes.ERROR_ATTRIBUTES)
            }
            // pytest collected the file from an earlier text: it was edited since, saved or not, and no
            // collection has caught up, so its tests here are what pytest found then.
            if (node.unsaved) append("  " + BasedPythonBundle.message("testNodes.unsaved"), SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES)
            // A count on a leaf test would only ever read "1"; on everything else it is the answer
            // to "how much does running this node cost".
            if (node.kind != ByTestNodeKind.TEST && node.kind != ByTestNodeKind.CASE) {
                node.testCount.takeIf { it > 0 }?.let {
                    append(
                        "  " + BasedPythonBundle.message("testNodes.count", it),
                        SimpleTextAttributes.GRAYED_ATTRIBUTES,
                    )
                }
            }
            if (node.kind == ByTestNodeKind.ROOT) rootNote()?.let { append("  $it", SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES) }
        }

        /**
         * The icon for a node: what it *is*, until a run has said something about it.
         *
         * A test carries its own outcome; a file, class or directory carries the worst of what is
         * under it, so a collapsed tree still points at the failure. Containers keep their own icon
         * while nothing has run, since a folder of never-run tests is a folder, not a result.
         */
        private fun iconFor(kind: ByTestNodeKind, state: ByTestState): Icon {
            if (state != ByTestState.NOT_RUN) {
                outcomeIcon(state)?.let { return it }
            }
            return structureIcon(kind)
        }

        private fun outcomeIcon(state: ByTestState): Icon? = when (state) {
            ByTestState.PASSED -> AllIcons.RunConfigurations.TestPassed
            ByTestState.FAILED -> AllIcons.RunConfigurations.TestFailed
            ByTestState.SKIPPED -> AllIcons.RunConfigurations.TestSkipped
            // The platform's spinner, which paints its own frames — but only in a renderer whose
            // tree opted in with ANIMATION_IN_RENDERER_ALLOWED; without that flag a renderer is
            // assumed to be a stamp and the icon never advances.
            ByTestState.RUNNING -> AnimatedIcon.Default.INSTANCE
            ByTestState.NOT_RUN -> null
        }

        private fun structureIcon(kind: ByTestNodeKind): Icon = when (kind) {
            ByTestNodeKind.ROOT -> AllIcons.Nodes.TestSourceFolder
            ByTestNodeKind.DIRECTORY -> AllIcons.Nodes.Folder
            ByTestNodeKind.FILE -> BasedPythonIcons.Logo
            ByTestNodeKind.CLASS -> AllIcons.Nodes.Class
            // "Not ran" rather than "unknown": these are tests whose outcome nothing has asked for
            // yet, which is exactly what the icon means in the platform's own test trees.
            ByTestNodeKind.TEST, ByTestNodeKind.CASE -> AllIcons.RunConfigurations.TestNotRan
            ByTestNodeKind.ERROR -> AllIcons.General.Error
        }
    }

    // ---- selection ---------------------------------------------------------

    private fun nodeOf(path: TreePath): ByTestNode? =
        (path.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? ByTestNode

    /** The selected rows, top to bottom. */
    private fun selectedPaths(): List<TreePath> =
        tree.selectionPaths.orEmpty().sortedBy { tree.getRowForPath(it) }

    /** The selected nodes, top to bottom. */
    fun selectedNodes(): List<ByTestNode> = selectedPaths().mapNotNull(::nodeOf)

    /**
     * The node *Jump to Source* goes to with several selected: the first selected, the one the
     * platform's test tree of a run goes to as well, since it gives *Jump to Source* the node at
     * `getSelectionPath()` alone (`TestTreeView.uiDataSnapshot`).
     */
    private fun navigationNode(): ByTestNode? = tree.selectionPath?.let(::nodeOf)

    /**
     * What finds a node again in a rebuilt tree, whose nodes are all new: its target, and its name only
     * where it has none, as an error row of no file, since a file's name changes once `by` says which
     * `.by` it stands for while its target does not.
     */
    private data class NodeKey(val kind: ByTestNodeKind, val target: String?, val source: ByTestSource, val name: String?)

    private fun keyOf(node: ByTestNode) = NodeKey(node.kind, node.target, node.source, node.name.takeIf { node.target == null })

    /** Re-selects every node of [keys] still there after a rebuild. */
    private fun selectKeys(keys: List<NodeKey>) {
        if (keys.isEmpty()) return
        val wanted = keys.toSet()
        val paths = TreeUtil.treePathTraverser(tree).filter { path -> nodeOf(path)?.let(::keyOf) in wanted }.toList()
        if (paths.isEmpty()) return
        tree.selectionPaths = paths.toTypedArray()
        tree.scrollPathToVisible(paths.first())
    }

    /** Selects the nodes [targets] name, as a user's shift- and cmd-clicks would; for tests. */
    @TestOnly
    fun selectForTests(targets: List<String?>) {
        val paths = targets.map { target ->
            checkNotNull(TreeUtil.treePathTraverser(tree).find { nodeOf(it)?.target == target }) { "no node $target" }
        }
        tree.selectionPaths = paths.toTypedArray()
    }

    // ---- expansion ---------------------------------------------------------

    /**
     * The expanded rows, as the node names along each path.
     *
     * Names rather than the nodes themselves: a refresh rebuilds every node, so identity is gone,
     * and a path of names still says "the user had `tests/unit` → `test_math.by` open" for as long
     * as those exist.
     */
    private fun expandedPaths(): Set<List<String>> {
        val paths = LinkedHashSet<List<String>>()
        val enumeration = tree.getExpandedDescendants(TreePath(root)) ?: return paths
        for (path in enumeration) paths += names(path)
        return paths
    }

    private fun restoreExpanded(paths: Set<List<String>>) {
        expandRoot()
        var row = 0
        // Row-by-row rather than by path: expanding a row reveals its children, which then get
        // their own turn as the row count grows.
        while (row < tree.rowCount) {
            val path = tree.getPathForRow(row)
            if (path != null && names(path) in paths) tree.expandRow(row)
            row++
        }
    }

    private fun expandRoot() {
        tree.expandPath(TreePath(root))
    }

    private fun names(path: TreePath): List<String> = path.path.mapNotNull {
        ((it as? DefaultMutableTreeNode)?.userObject as? ByTestNode)?.name
    }

    // ---- actions -----------------------------------------------------------

    private fun toolbarActions(): DefaultActionGroup = DefaultActionGroup().apply {
        add(RefreshAction())
        add(ByShowCollectionOutputAction(project))
        add(filterActions())
        addSeparator()
        add(RunAction())
        add(DebugAction())
        addSeparator()
        add(ExpandAllAction())
        add(CollapseAllAction())
    }

    private fun popupActions(): DefaultActionGroup = DefaultActionGroup().apply {
        add(RunAction())
        add(DebugAction())
        addSeparator()
        add(NavigateAction())
        add(CopyReportAction())
        addSeparator()
        add(RefreshAction())
        add(ByShowCollectionOutputAction(project))
    }

    /**
     * The funnel: one toggle per outcome, plus a way back to all of them.
     *
     * A popup rather than five toolbar buttons, because the answer is "all" almost always and a row
     * of five permanently-lit toggles would spend the toolbar on a question nobody is asking. The
     * icon says whether anything is filtered, which is the part that must never be missed — a view
     * that quietly hides tests is worse than no view.
     */
    private fun filterActions(): DefaultActionGroup {
        val group = object : DefaultActionGroup(
            BasedPythonBundle.messagePointer("testNodes.action.filter"),
            true,
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun update(e: AnActionEvent) {
                val hidden = ByTestFilter.ALL - visibleStates
                e.presentation.icon = AllIcons.General.Filter
                // A filtered view must say so on the toolbar, not only inside a popup nobody has
                // open: a tree quietly missing tests is worse than no tree. There is no
                // "filter is on" icon in the platform set, so the button grows a label instead.
                e.presentation.putClientProperty(ActionUtil.SHOW_TEXT_IN_TOOLBAR, hidden.isNotEmpty())
                e.presentation.text = if (hidden.isEmpty()) {
                    BasedPythonBundle.message("testNodes.action.filter")
                } else {
                    BasedPythonBundle.message("testNodes.action.filter.on", hidden.size)
                }
                e.presentation.description = hidden
                    .takeIf { it.isNotEmpty() }
                    ?.joinToString(", ") { BasedPythonBundle.message("testNodes.state.${it.name.lowercase()}") }
                    ?.let { BasedPythonBundle.message("testNodes.action.filter.hiding", it) }
                    ?: BasedPythonBundle.message("testNodes.action.filter.description")
            }
        }
        group.templatePresentation.icon = AllIcons.General.Filter
        for (state in ByTestState.entries) group.add(StateFilterAction(state))
        group.addSeparator()
        group.add(ShowAllAction())
        return group
    }

    /** One outcome's visibility. */
    private inner class StateFilterAction(private val state: ByTestState) : ToggleAction(
        BasedPythonBundle.messagePointer("testNodes.state.${state.name.lowercase()}"),
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = state in visibleStates

        override fun setSelected(e: AnActionEvent, selected: Boolean) {
            if (selected) visibleStates += state else visibleStates -= state
            render()
        }
    }

    private inner class ShowAllAction : DumbAwareAction(
        BasedPythonBundle.messagePointer("testNodes.action.filter.showAll"),
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = !visibleStates.containsAll(ByTestFilter.ALL)
        }

        override fun actionPerformed(e: AnActionEvent) {
            visibleStates.addAll(ByTestFilter.ALL)
            render()
        }
    }

    /**
     * *Collect Again*, which while its collection runs is *Stop Collecting*: `by` sets no time limit on
     * it, so the window is where it is stopped, as is the progress it runs under.
     */
    private inner class RefreshAction : DumbAwareAction(
        BasedPythonBundle.messagePointer("testNodes.action.refresh"),
        BasedPythonBundle.messagePointer("testNodes.action.refresh.description"),
        AllIcons.Actions.Refresh,
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            val stop = service.isCollectingAgain
            e.presentation.text = BasedPythonBundle.message(if (stop) "testNodes.action.stopCollecting" else "testNodes.action.refresh")
            e.presentation.description =
                BasedPythonBundle.message(if (stop) "testNodes.action.stopCollecting.description" else "testNodes.action.refresh.description")
            e.presentation.icon = if (stop) AllIcons.Actions.Suspend else AllIcons.Actions.Refresh
        }

        override fun actionPerformed(e: AnActionEvent) {
            if (service.isCollectingAgain) service.stopCollecting() else service.refresh()
        }
    }

    /** Runs the selected node, or — with nothing selected — every test in the project. */
    private inner class RunAction : DumbAwareAction(
        BasedPythonBundle.messagePointer("testNodes.action.run"),
        BasedPythonBundle.messagePointer("testNodes.action.run.description"),
        AllIcons.Actions.Execute,
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = canRun()
        }

        override fun actionPerformed(e: AnActionEvent) = launch(DefaultRunExecutor.getRunExecutorInstance())
    }

    private inner class DebugAction : DumbAwareAction(
        BasedPythonBundle.messagePointer("testNodes.action.debug"),
        BasedPythonBundle.messagePointer("testNodes.action.debug.description"),
        AllIcons.Actions.StartDebugger,
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = canRun()
        }

        override fun actionPerformed(e: AnActionEvent) = launch(DefaultDebugExecutor.getDebugExecutorInstance())
    }

    private inner class NavigateAction : DumbAwareAction(
        BasedPythonBundle.messagePointer("testNodes.action.jumpToSource"),
        BasedPythonBundle.messagePointer("testNodes.action.jumpToSource.description"),
        AllIcons.Actions.EditSource,
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = navigationNode()?.target != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            val node = navigationNode() ?: return
            ByTestNodeActions.navigate(project, node.target, node.source, node.line)
        }
    }

    /** Copies the selected error rows' whole reports, of which each row shows one line. */
    private inner class CopyReportAction : DumbAwareAction(
        BasedPythonBundle.messagePointer("testNodes.action.copyReport"),
        BasedPythonBundle.messagePointer("testNodes.action.copyReport.description"),
        AllIcons.Actions.Copy,
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabledAndVisible = selectedReports() != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            selectedReports()?.let { CopyPasteManager.getInstance().setContents(StringSelection(it)) }
        }
    }

    /** Edit | Copy and its shortcut on error rows copy their reports, as [CopyReportAction] does. */
    override fun uiDataSnapshot(sink: DataSink) {
        super.uiDataSnapshot(sink)
        copyProvider()?.let { sink[PlatformDataKeys.COPY_PROVIDER] = it }
    }

    /**
     * The reports of the selected error rows, top to bottom, a blank line between them; null when no
     * error row is selected. The other rows have no report, and are left out.
     */
    fun selectedReports(): String? =
        selectedNodes().mapNotNull { it.report }.takeIf { it.isNotEmpty() }?.joinToString("\n\n")

    /** What copies the selected error rows' reports; null when no error row is selected. */
    fun copyProvider(): CopyProvider? {
        val report = selectedReports() ?: return null
        return object : CopyProvider {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun isCopyEnabled(dataContext: DataContext): Boolean = true
            override fun isCopyVisible(dataContext: DataContext): Boolean = true
            override fun performCopy(dataContext: DataContext) = CopyPasteManager.getInstance().setContents(StringSelection(report))
        }
    }

    private inner class ExpandAllAction : DumbAwareAction(
        BasedPythonBundle.messagePointer("testNodes.action.expandAll"),
        BasedPythonBundle.messagePointer("testNodes.action.expandAll"),
        AllIcons.Actions.Expandall,
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
        override fun actionPerformed(e: AnActionEvent) = TreeUtil.expandAll(tree)
    }

    private inner class CollapseAllAction : DumbAwareAction(
        BasedPythonBundle.messagePointer("testNodes.action.collapseAll"),
        BasedPythonBundle.messagePointer("testNodes.action.collapseAll"),
        AllIcons.Actions.Collapseall,
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) {
            TreeUtil.collapseAll(tree, 0)
            expandRoot()
        }
    }

    private companion object {
        const val TOOLBAR_PLACE = "BasedPythonTestNodes"
        const val POPUP_PLACE = "BasedPythonTestNodesPopup"

        /** Tests below which a fresh collection is shown fully expanded. */
        const val AUTO_EXPAND_LIMIT = 200

        /**
         * The platform's *Trust Project…*, the dialog its own untrusted-project banner opens: registered
         * by the platform in every IDE, and performed by its id, as its class and the dialog are internal.
         */
        const val TRUST_PROJECT_ACTION = "ShowTrustProjectDialog"
    }
}
