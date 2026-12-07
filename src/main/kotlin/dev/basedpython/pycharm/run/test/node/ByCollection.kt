package dev.basedpython.pycharm.run.test.node

/**
 * Something that stopped a test from being collected, as the tree shows it.
 *
 * @param target the node id path of the file it happened in — the project's `.by` or `.py` in place,
 *   the *transpiled* `.py` from a `by` whose `by run` stages the project — or null when it is no
 *   file's (a hook that raised, an option pytest refuses)
 * @param source how [target] is read, as a [ByCollectedNode]'s is
 * @param line the 0-based line of [target]'s file the error was raised at, where it is known
 * @param summary the one line of [message] that says what went wrong, where `by` picked one: the row
 *   shows it, and the first line of [message] without it
 */
internal data class ByCollectionError(
    val target: String?,
    val message: String,
    val source: ByTestSource = ByTestSource.TRANSPILED,
    val line: Int? = null,
    val summary: String? = null,
)

/**
 * How a node id names its file, which is the difference between a path that stands for a `.by`
 * source and one that *is* the file on disk, and how the node is run.
 *
 * A `by` whose `by run` takes `--in-place` runs every test of the project where the project holds it,
 * `.by` and `.py` test modules alike ([IN_PLACE]). One whose `by run` stages the project runs a `.by`'s
 * tests as the python it stages it to ([TRANSPILED]) and a `.py`'s with plain pytest in the project
 * ([PYTHON]).
 */
internal enum class ByTestSource {
    /** Run by `by run pytest` of a staged tree: the path names a transpiled `.py` standing for a `.by` source. */
    TRANSPILED,

    /** Run by plain `pytest` in the project: the path names a real `.py` file. */
    PYTHON,

    /** Run by `by run --in-place pytest`: the path names the project's own file, `.by` or `.py`. */
    IN_PLACE,
}

/** One collected test, and how it is run. */
internal data class ByCollectedNode(val nodeId: String, val source: ByTestSource)

/** The tests the tree is built from, as node ids, and what was refused. */
internal data class ByCollection(
    val nodes: List<ByCollectedNode> = emptyList(),
    val errors: List<ByCollectionError> = emptyList(),
    /** The paths of files whose text differs from the text collected, edited since, as their nodes' targets. */
    val unsavedFiles: Set<String> = emptySet(),
)
