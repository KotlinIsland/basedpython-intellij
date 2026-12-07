package dev.basedpython.pycharm.run.model

import dev.basedpython.pycharm.run.test.ByTestRunner
import com.intellij.openapi.vfs.VirtualFile
import dev.basedpython.pycharm.lsp.ext.ByBuildOutput
import dev.basedpython.pycharm.lsp.ext.ByEntryPointResponse
import dev.basedpython.pycharm.lsp.ext.ByRunModulesProjectReply
import dev.basedpython.pycharm.lsp.ext.ByTestCollectionOutput
import dev.basedpython.pycharm.lsp.ext.ByTestItemReply
import dev.basedpython.pycharm.run.main.ByMainFunction
import org.eclipse.lsp4j.Range
import java.nio.file.Paths

/**
 * How a module runs, as `by/entryPoint` said: the lines that start it, and the command line its
 * `main` makes of the program's arguments.
 */
internal data class ByEntryPoint(
    /**
     * The 0-based line of the module's `def main`, when a run starting there means something — a
     * `.by` whose top-level `main` is not `private`. Set even when that `main` is no entry point, so
     * the gutter can say why.
     */
    val mainLine: Int?,
    /** 0-based lines of the module's hand-written `if __name__ == "__main__":` guards. */
    val guardLines: List<Int>,
    /**
     * `main` as the program's command line; null when there is none to fill in — no `main`, a
     * `private` one, or a module that calls `main` itself and so gets no argument parser.
     */
    val commandLine: ByMainFunction?,
) {
    companion object {
        fun of(reply: ByEntryPointResponse): ByEntryPoint {
            val main = reply.main?.takeIf { !it.isPrivate }
            return ByEntryPoint(
                mainLine = main?.nameRange?.start?.line,
                guardLines = reply.guards.map { it.start.line },
                commandLine = main?.takeIf { !it.moduleInvokesMain }?.let(ByMainFunction::of),
            )
        }
    }
}

/**
 * A test pytest would collect, a class tests are collected under, or one case of a parametrized test —
 * from `by/testItems`.
 *
 * A function item has a child of [isCase] per case `by` can name statically, in the format agreed with
 * `by`: `{"kind": "case", "id": "TestA::test_x[two]", "name": "test_x[two]", "children": []}`, with a
 * `range` and `selectionRange` on the row that makes the case when there is one row to point at. A
 * case of a stacked `parametrize`, a class-level one or a fixture's `params=` has none, and is only in
 * the tree. Where the cases cannot be known the function has no children, as a `by` that names no
 * cases gives every function.
 *
 * An item of a kind this plugin does not know — `error`, which pytest's collection gives, or one newer
 * than it — is kept but not [runnable]: [walk] passes over it, so nothing runs it or draws an icon for
 * it.
 */
internal data class ByTestItem(
    val name: String,
    val isClass: Boolean,
    /**
     * The node id's `::`-separated names after the file: `["TestA", "test_b"]`, a case's last name with
     * its parameters, `["TestA", "test_x[two]"]`.
     */
    val symbols: List<String>,
    /** The whole declaration, or a case's row; null when `by` gave none, which a case may not have. */
    val range: Range?,
    /** The name, or a case's row; null with [range]. */
    val selectionRange: Range?,
    val children: List<ByTestItem>,
    /** A `unittest.TestCase` test or class, which a runner other than pytest — django's — can run. */
    val unittest: Boolean = false,
    /** The node id after the file, as `by/testItems` gives it: `TestA::test_x[two]`. */
    val id: String = symbols.joinToString(NAMES),
    /** One case of a parametrized test, a child of its function. */
    val isCase: Boolean = false,
    /** A class, function or case, which can be run; false for a kind this plugin does not know. */
    val runnable: Boolean = true,
) {
    /**
     * Whether running this item runs a `unittest` test: it is one, or holds one. `by` marks the tests,
     * not the `TestCase` class they are in.
     */
    val holdsUnittest: Boolean get() = unittest || runnableChildren.any { it.holdsUnittest }

    /**
     * How many tests running this item runs: a function's cases where `by` named them, and one for a
     * function whose cases it could not.
     */
    val testCount: Int
        get() = when {
            isClass -> runnableChildren.sumOf { it.testCount }
            else -> runnableChildren.size.coerceAtLeast(1)
        }

    /** The children that can be run, which a class's tests and a function's cases are. */
    val runnableChildren: List<ByTestItem> get() = children.filter { it.runnable }

    companion object {
        fun of(reply: ByTestItemReply): ByTestItem {
            val id = reply.id.orEmpty()
            return ByTestItem(
                name = reply.name.orEmpty(),
                isClass = reply.kind == CLASS,
                symbols = nodeNames(id),
                range = reply.range,
                selectionRange = reply.selectionRange,
                children = reply.children.map(::of),
                unittest = reply.unittest,
                id = id,
                isCase = reply.kind == CASE,
                // a `by` from before the field gave none; every item was a class or a function then
                runnable = reply.kind == null || reply.kind in RUNNABLE,
            )
        }

        private const val CLASS = "class"
        private const val CASE = "case"
        private val RUNNABLE = setOf(CLASS, "function", CASE)
    }
}

/** What separates the names of a node id. */
private const val NAMES = "::"

/**
 * The names of a node id's part after the file, split at each `::` outside a case's parameters, which
 * can hold one of their own: `TestA::test_x[a::b]` is `["TestA", "test_x[a::b]"]`.
 */
internal fun nodeNames(id: String): List<String> {
    val names = ArrayList<String>()
    var depth = 0
    var start = 0
    var at = 0
    while (at < id.length) {
        when {
            id[at] == '[' -> depth++
            id[at] == ']' && depth > 0 -> depth--
            depth == 0 && id.startsWith(NAMES, at) -> {
                names += id.substring(start, at)
                at += NAMES.length
                start = at
                continue
            }
        }
        at++
    }
    names += id.substring(start)
    return names.filter { it.isNotEmpty() }
}

/** Every runnable item in these and below, depth first in source order; see [ByTestItem.runnable]. */
internal fun Iterable<ByTestItem>.walk(): Sequence<ByTestItem> =
    asSequence().filter { it.runnable }.flatMap { sequenceOf(it) + it.children.walk() }

/**
 * The innermost item whose declaration contains ([line], [column]), 0-based; null outside all of
 * them. A case's declaration is its row.
 */
internal fun List<ByTestItem>.innermostAt(line: Int, column: Int): ByTestItem? =
    walk().filter { it.range?.contains(line, column) == true }.lastOrNull()

/**
 * The item a node id's part after the file names, to go to: the item `by` gave that [id], or for a case
 * with no row its function; for a case `by` does not name, the function it is a case of, by its names
 * without parameters; null when none is.
 */
internal fun List<ByTestItem>.declarationOf(id: String): ByTestItem? {
    fun find(items: List<ByTestItem>, parent: ByTestItem?): ByTestItem? {
        for (item in items) {
            if (!item.runnable) continue
            if (item.id == id) return if (item.selectionRange == null) parent?.takeIf { it.selectionRange != null } else item
            find(item.children, item)?.let { return it }
        }
        return null
    }
    find(this, null)?.let { return it }
    val declared = nodeNames(id).map { it.substringBefore('[').trim() }
    return walk().firstOrNull { !it.isCase && it.symbols == declared && it.selectionRange != null }
}

private fun Range.contains(line: Int, column: Int): Boolean {
    val afterStart = line > start.line || (line == start.line && column >= start.character)
    val beforeEnd = line < end.line || (line == end.line && column <= end.character)
    return afterStart && beforeEnd
}

/**
 * The path, `/`-separated, a source is staged at inside the tree a staged `by run` builds — which is
 * the path pytest, collecting that tree, names the file by in a node id; null when the answer places
 * no source. Asked only of a `by` that stages programs: one that runs them in place names a test by
 * its file in the project ([dev.basedpython.pycharm.run.test.ByTestTargets]).
 *
 * `by/buildOutput` says where `by build` writes the file, and such a `by` laid its `by run` tree out
 * the same way: both placed a source with `by_stage::transpiled_destination`, relative to the module
 * root that holds it, so a src-layout project's `src/tests/test_x.by` is `tests/test_x.py`. A `by`
 * whose build mirrors the project (`build/src/tests/test_x.py`) runs programs in place, and this is
 * the mirror's path there, which no run of it reads.
 */
internal val ByBuildOutput.stagedPath: String?
    get() {
        val directory = buildDirectory ?: return null
        val file = generated ?: return null
        val relative = runCatching { Paths.get(directory).relativize(Paths.get(file)) }.getOrNull() ?: return null
        if (relative.startsWith("..")) return null
        return relative.joinToString("/")
    }

/** The tests of every project file that holds some, and what runs each file's where `by` said. */
internal data class ByProjectTests(
    val byFile: Map<VirtualFile, List<ByTestItem>>,
    val runners: Map<VirtualFile, ByTestRunner> = emptyMap(),
    /** The pytest collection's state and what it refused; see [ByTestCollectionFacts]. */
    val collection: ByTestCollectionFacts = ByTestCollectionFacts(),
)

/** What a `by` that runs pytest's collection says about it beside the tests; nothing, from one that does not. */
internal data class ByTestCollectionFacts(
    /** Files whose text differs from the text pytest collected them from: edited since, saved or not. */
    val unsaved: Set<VirtualFile> = emptySet(),
    /** What pytest refused to collect in each file. */
    val fileErrors: Map<VirtualFile, List<ByTestFileError>> = emptyMap(),
    /** What it refused that is no file's tests. */
    val errors: List<ByTestTopError<VirtualFile>> = emptyList(),
    /** Whether a collection is running, whose answer will replace this one. */
    val collecting: Boolean = false,
    /** Why pytest cannot collect, when it cannot; the tests are then `by`'s reading. */
    val unavailable: String? = null,
    /**
     * These tests are what *Collect Again* had pytest collect while the tests are read from the text,
     * standing until the text's answer changes ([ByProgramModel.collectAgain]).
     */
    val onRequest: Boolean = false,
) {
    /**
     * Whether the last collection failed because of an error, which the tree's banner says, with a link
     * to what it wrote: pytest stopped before it collected anything ([unavailable]), it refused what is
     * no file's ([errors]), or it refused a file it collected. Never `by collect-tests`' exit status,
     * which is 0 for all of these. An error item `by` read from the text is no collection's, and pytest
     * refusing a file is one: it stops a run of the project as it stops the collection
     * (`Interrupted: 1 error during collection`).
     */
    val failed: Boolean
        get() = unavailable != null || errors.isNotEmpty() || fileErrors.values.any { file -> file.any { it.collected } }

    /**
     * The file the failure is of, for the project whose collection to show: the first refused file, or
     * the file or directory an error that is no file's names; null when none is named.
     */
    val failedAt: VirtualFile?
        get() = fileErrors.entries.firstOrNull { (_, file) -> file.any { it.collected } }?.key
            ?: errors.firstNotNullOfOrNull { it.file }
}

/** What `by/testCollectionOutput` came back with, keeping its `null` apart from not being answered at all. */
internal sealed interface ByCollectionOutputAnswer {
    /** The last collection of the project, as `by` told of it. */
    data class Wrote(val output: ByTestCollectionOutput) : ByCollectionOutputAnswer

    /** `null`: no collection of the project has finished yet, or no project of `by`'s holds the uri. */
    data object NoneYet : ByCollectionOutputAnswer

    /** No `by` is running to ask. */
    data object NotRunning : ByCollectionOutputAnswer

    /** The request failed or timed out. */
    data object NotAnswered : ByCollectionOutputAnswer

    /** The running `by` has no such request: one from before it. */
    data object Unsupported : ByCollectionOutputAnswer
}

/** What `by/runModules` said about the project. */
internal data class ByRunModules(
    /** Module name by VFS path, for every file `by run` runs under a name of its own. */
    val byPath: Map<String, String>,
    /** The configured `run.main`, if any. */
    val main: String?,
) {
    /** The configured `run.main`, or the absence of an answer about it. */
    data class Main(val known: Boolean, val module: String?)

    companion object {
        fun of(reply: ByRunModulesProjectReply, pathOf: (String) -> String?): ByRunModules = ByRunModules(
            byPath = reply.modules.mapNotNull { module ->
                val name = module.module ?: return@mapNotNull null
                val path = module.uri?.let(pathOf) ?: return@mapNotNull null
                path to name
            }.toMap(),
            main = reply.main?.module,
        )
    }
}
