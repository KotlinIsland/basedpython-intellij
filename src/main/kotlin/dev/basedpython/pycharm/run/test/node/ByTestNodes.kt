package dev.basedpython.pycharm.run.test.node

import dev.basedpython.pycharm.run.model.nodeNames

/** What a [ByTestNode] stands for, which decides its icon and what running it means. */
internal enum class ByTestNodeKind {
    /** The invisible top of the tree; running it runs every test in the project. */
    ROOT,

    /** A directory holding tests, possibly several path segments deep — see [ByTestNodes.build]. */
    DIRECTORY,

    /** One test file, named as its source. */
    FILE,

    /** A `class Test…` grouping tests inside a file. */
    CLASS,

    /** A `def test_…`. Parametrized ones have a [ByTestNodeKind.CASE] child per generated case. */
    TEST,

    /** One generated case of a parametrized test, e.g. `[1-2]`. */
    CASE,

    /** Something pytest or `by` refused to collect; carries the reason in [ByTestNode.detail]. */
    ERROR,
}

/**
 * A node of the collected test tree.
 *
 * @param name what the user reads — a file is named as its source, a case as just its bracketed
 *   parameters
 * @param target the pytest target that runs exactly this node, as pytest reported it; null for the
 *   root (which is "everything") and for an error with no file
 * @param source which pytest run found it, which decides how [target] is read and how it is run:
 *   a [ByTestSource.TRANSPILED] path names a file in the tree `by run` stages, a
 *   [ByTestSource.PYTHON] or [ByTestSource.IN_PLACE] one is the file itself
 * @param detail a grey (or red, for [ByTestNodeKind.ERROR]) suffix
 * @param unsaved a [ByTestNodeKind.FILE] whose text differs from the text pytest collected it from, as
 *   after an edit, saved or not, until a collection catches up, so the tests under it are what pytest
 *   found then, at the declarations the text has now
 * @param line for a [ByTestNodeKind.ERROR], the 0-based line of [target]'s file the error was raised
 *   at, where it is known: what the node goes to
 * @param report for a [ByTestNodeKind.ERROR], the whole of what pytest or `by` said, of which the row
 *   shows one line: its tooltip, and what *Copy Error Report* copies
 */
internal data class ByTestNode(
    val name: String,
    val kind: ByTestNodeKind,
    val target: String?,
    val children: List<ByTestNode> = emptyList(),
    val detail: String? = null,
    val source: ByTestSource = ByTestSource.TRANSPILED,
    val unsaved: Boolean = false,
    val line: Int? = null,
    val report: String? = null,
) {
    /**
     * How many runnable tests are at or under this node.
     *
     * A parametrized test counts once per case, matching pytest's own footer: its four
     * `test_add[…]` cases are four tests, and the `test_add` node grouping them is not a fifth.
     */
    val testCount: Int
        get() = when {
            children.isNotEmpty() -> children.sumOf { it.testCount }
            kind == ByTestNodeKind.TEST || kind == ByTestNodeKind.CASE -> 1
            else -> 0
        }
}

/**
 * Turns the flat node ids of a [ByCollection] into the tree the view shows.
 *
 * A node id — `tests/unit/test_math.py::TestGroup::test_add[1-2]` —
 * carries the whole hierarchy in it: directories, the file, any enclosing classes, the function,
 * and the parameters it was generated with. Collection order is preserved at every level, so tests
 * appear in the order they are written rather than alphabetically.
 */
internal object ByTestNodes {

    /**
     * The tree for one collection, errors included as [ByTestNodeKind.ERROR] nodes at the end.
     *
     * @param sourceName the name of the source `by run` staged at a path, when that is known; a
     *   transpiled file whose source is not known is shown under the name pytest gave it
     */
    fun build(
        collection: ByCollection,
        rootName: String = "Tests",
        sourceName: (stagedPath: String) -> String? = { null },
    ): ByTestNode {
        val root = Node(rootName, ByTestNodeKind.ROOT, target = null, source = ByTestSource.TRANSPILED)
        for (node in collection.nodes) insert(root, node, sourceName)
        val tests = root.freeze().children.map(::compress).map { markUnsaved(it, collection.unsavedFiles) }
        val errors = collection.errors.map {
            // One line on the row: `by`'s summary of the report, else its first line, as pytest's
            // reports start with what failed and end with why, which `by` is the one to pick out.
            val line = it.summary ?: it.message.lineSequence().firstOrNull { line -> line.isNotBlank() }?.trim() ?: it.message
            ByTestNode(
                name = it.target ?: line,
                kind = ByTestNodeKind.ERROR,
                target = it.target,
                detail = if (it.target == null) null else line,
                source = it.source,
                line = it.line,
                report = it.message,
            )
        }
        return ByTestNode(rootName, ByTestNodeKind.ROOT, target = null, children = tests + errors)
    }

    /** Adds one collected node to the tree, creating whatever levels it needs. */
    private fun insert(root: Node, collected: ByCollectedNode, sourceName: (String) -> String?) {
        val nodeId = collected.nodeId
        val source = collected.source
        val separator = nodeId.indexOf("::")
        val path = if (separator < 0) nodeId else nodeId.substring(0, separator)
        val names = if (separator < 0) emptyList() else nodeNames(nodeId.substring(separator + 2))

        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return

        var current = root
        for ((index, segment) in segments.withIndex()) {
            val target = current.target?.let { "$it/$segment" } ?: segment
            val isFile = index == segments.lastIndex
            current = current.child(
                key = segment,
                // A transpiled file is named as the `.by` the user edits; a file collected in the
                // project already is the file they edit.
                name = if (isFile && source == ByTestSource.TRANSPILED) sourceName(path) ?: segment else segment,
                kind = if (isFile) ByTestNodeKind.FILE else ByTestNodeKind.DIRECTORY,
                target = target,
                source = source,
            )
        }

        for ((index, name) in names.withIndex()) {
            if (index < names.lastIndex) {
                current = current.child(name, name, ByTestNodeKind.CLASS, "${current.target}::$name", source)
                continue
            }
            // The last name is the function, and carries the parameters of a generated case:
            // `test_add[1-2]` is one case of `def test_add`, and the cases hang off it so that a
            // parametrized test is one line in the tree until it is expanded.
            val function = name.substringBefore('[')
            val case = name.removePrefix(function)
            val test = current.child(function, function, ByTestNodeKind.TEST, "${current.target}::$function", source)
            if (case.isNotEmpty()) test.child(case, case, ByTestNodeKind.CASE, "${test.target}$case", source)
        }
    }

    /**
     * Collapses a directory that only contains another directory into one node: `tests` holding
     * only `unit` becomes `tests/unit`.
     *
     * The same thing the Project view calls compacting middle packages, and worth the few lines
     * here: a project whose tests live at `src/test/python/unit` would otherwise cost four clicks
     * to open, none of which is a choice.
     */
    private fun compress(node: ByTestNode): ByTestNode {
        val children = node.children.map(::compress)
        val only = children.singleOrNull()
        if (node.kind == ByTestNodeKind.DIRECTORY && only != null && only.kind == ByTestNodeKind.DIRECTORY) {
            return only.copy(name = "${node.name}/${only.name}")
        }
        return node.copy(children = children)
    }

    /** [node] with each file under it whose target is one of [unsaved] marked as such. */
    private fun markUnsaved(node: ByTestNode, unsaved: Set<String>): ByTestNode = when {
        unsaved.isEmpty() -> node
        node.kind == ByTestNodeKind.FILE -> node.copy(unsaved = node.target in unsaved)
        else -> node.copy(children = node.children.map { markUnsaved(it, unsaved) })
    }

    /** Mutable node used while building; [freeze] turns it into the immutable [ByTestNode]. */
    private class Node(
        val name: String,
        val kind: ByTestNodeKind,
        val target: String?,
        val source: ByTestSource,
    ) {
        private val children = LinkedHashMap<String, Node>()

        fun child(key: String, name: String, kind: ByTestNodeKind, target: String, source: ByTestSource): Node =
            children.getOrPut(key) { Node(name, kind, target, source) }

        fun freeze(): ByTestNode =
            ByTestNode(name, kind, target, children.values.map { it.freeze() }, source = source)
    }
}
