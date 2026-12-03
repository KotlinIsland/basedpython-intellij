package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.vfs.VirtualFile
import dev.basedpython.pycharm.run.test.report.ByTestCardModel.Kind
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.util.BasedPythonBundle

/**
 * What the root of a run, or a suite in it, shows in place of pytest's terminal report: how many of its
 * tests came out each way, the slowest of them, its failures grouped by what they raised, its warnings
 * grouped by where, and, at the root, pytest's header.
 *
 * Read from each test's report ([ByTestRunReports]); a test `by` sent none of, as a module that failed to
 * collect, counts as its row shows it. A subtest is counted apart from tests.
 */
internal class ByTestSummaryModel(
    val name: String,
    val counts: Map<Kind, Int>,
    val subtests: Map<Kind, Int>,
    val slowest: List<Pair<SMTestProxy, Long>>,
    val failures: List<Failure>,
    val warnings: List<WarningGroup>,
    /** pytest's header, at the root only. */
    val header: List<String>,
    /** The file of the project each path the summary names is, where it holds one. */
    val files: Map<String, VirtualFile>,
) {

    /** The summary as text: what Copy as Text copies. */
    fun text(): String = buildString {
        append(name).append('\n')
        append(counts.entries.joinToString(", ") { (kind, count) -> "$count ${kind.text.lowercase()}" }).append('\n')
        if (subtests.isNotEmpty()) append(subtests.entries.joinToString(", ") { (kind, count) -> "$count ${kind.text.lowercase()}" }).append('\n')
        for (failure in failures) {
            append('\n').append(failure.tests.size).append(" × ").append(failure.title).append('\n')
            failure.tests.forEach { append("  ").append(it.name).append('\n') }
        }
        if (slowest.isNotEmpty()) append('\n')
        for ((test, duration) in slowest) append(test.name).append("  ").append(duration).append(" ms\n")
        for (group in warnings) {
            append('\n').append(group.tests.size).append(" × ").append(ByTestCardModel.warning(group.warning)).append('\n')
        }
        if (header.isNotEmpty()) append('\n').append(header.joinToString("\n")).append('\n')
    }

    /** The tests that failed with the same exception and message: [title], `KeyError: 'k'`. */
    data class Failure(val title: String, val tests: List<SMTestProxy>)

    /** The warnings of one category and message raised at one place, and the tests that raised them. */
    data class WarningGroup(val warning: ByTestReport.Warning, val tests: List<SMTestProxy>)

    companion object {
        /** How many tests the summary names as the slowest. */
        const val SLOWEST = 5

        /** The summary of [node]'s tests, the paths it names found by [place]: read off the EDT, as [place] reads the file system. */
        fun of(node: SMTestProxy, reports: ByTestRunReports, place: (String) -> VirtualFile? = { null }): ByTestSummaryModel {
            val tests = ArrayList<SMTestProxy>()
            val subtests = ArrayList<SMTestProxy>()
            fun walk(proxy: SMTestProxy) {
                for (child in proxy.children) {
                    when {
                        ByTestKeys.isSubtest(child.locationUrl) -> subtests += child
                        reports.of(child) != null || !child.isSuite && child.children.isEmpty() -> tests += child
                    }
                    walk(child)
                }
            }
            walk(node)
            fun kind(proxy: SMTestProxy): Kind {
                val capture = reports.of(proxy)
                return capture?.report?.let { ByTestCardModel.kindOf(it, proxy) } ?: when {
                    proxy.isIgnored -> Kind.SKIPPED
                    proxy.isDefect -> Kind.ERROR
                    else -> Kind.PASSED
                }
            }
            val failed = tests.filter { kind(it).failed }
            val failures = failed.groupBy { proxy ->
                reports.of(proxy)?.report?.exception?.let { ByTestCardModel.title(it.type, it.message) } ?: proxy.errorMessage.orEmpty().lineSequence().firstOrNull().orEmpty()
            }.map { (title, of) -> Failure(title, of) }.sortedByDescending { it.tests.size }
            val warnings = LinkedHashMap<ByTestReport.Warning, MutableList<SMTestProxy>>()
            for (test in tests) for (warning in reports.of(test)?.report?.warnings.orEmpty()) warnings.getOrPut(warning) { ArrayList() } += test
            val root = node.parent == null
            return ByTestSummaryModel(
                name = if (node.parent == null) BasedPythonBundle.message("card.summary.root") else node.name,
                counts = tests.groupingBy(::kind).eachCount().toSortedMap(compareBy { it.ordinal }),
                subtests = subtests.groupingBy(::kind).eachCount().toSortedMap(compareBy { it.ordinal }),
                slowest = tests.mapNotNull { test -> (reports.of(test)?.report?.durationMs ?: test.duration)?.let { test to it } }
                    .filter { it.second > 0 }.sortedByDescending { it.second }.take(SLOWEST),
                failures = failures,
                warnings = warnings.map { (warning, of) -> WarningGroup(warning, of) },
                header = if (root) reports.header.lines().filter { it.isNotBlank() } else emptyList(),
                files = warnings.keys.mapNotNull { it.file }.distinct().mapNotNull { path -> place(path)?.let { path to it } }.toMap(),
            )
        }
    }
}
