package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.execution.ParametersListUtil
import dev.basedpython.pycharm.run.test.report.ByTestCardModel.Kind
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.util.BasedPythonBundle

/**
 * What the root of a run, or a suite in it, shows in place of pytest's terminal report: how many of its
 * tests came out each way, the slowest of them, its failures grouped by what they raised, its skips by
 * why, its warnings grouped by where, and, at the root, the session: as `by`'s `bySession` told of it, or
 * pytest's header where it told of none.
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
    /** pytest's header, at the root only, of a run `by` sent no [session] of. */
    val header: List<String>,
    /** The file of the project each path the summary names is, where it holds one, and the session's rootdir its directory. */
    val files: Map<String, VirtualFile>,
    /** The tests that were skipped, by the reason `by` sent of each. */
    val skips: List<Skip> = emptyList(),
    /** The session, at the root only. */
    val session: ByTestSession? = null,
    /** The workers pytest-xdist started, at the root only, where `by` told of them. */
    val workers: ByTestWorkers? = null,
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
        for (skip in skips) {
            append('\n').append(BasedPythonBundle.message("card.summary.skipGroup", skip.tests.size, skip.title)).append('\n')
            skip.tests.forEach { append("  ").append(it.name).append('\n') }
        }
        if (slowest.isNotEmpty()) append('\n')
        for ((test, duration) in slowest) append(test.name).append("  ").append(duration).append(" ms\n")
        for (group in warnings) {
            append('\n').append(group.tests.size).append(" × ").append(ByTestCardModel.warning(group.warning)).append('\n')
        }
        session?.let { session ->
            append('\n').append(BasedPythonBundle.message("card.session")).append('\n')
            for ((title, value) in sessionRows(session, workers)) append(title).append(": ").append(value).append('\n')
        }
        if (header.isNotEmpty()) append('\n').append(header.joinToString("\n")).append('\n')
    }

    /** The tests that failed with the same exception and message: [title], `KeyError: 'k'`. */
    data class Failure(val title: String, val tests: List<SMTestProxy>)

    /** The tests skipped for the same [reason], null for those `by` sent none of. */
    data class Skip(val reason: String?, val tests: List<SMTestProxy>) {
        val title: String get() = reason ?: BasedPythonBundle.message("card.summary.noReason")
    }

    /** The warnings of one category and message raised at one place, and the tests that raised them. */
    data class WarningGroup(val warning: ByTestReport.Warning, val tests: List<SMTestProxy>)

    companion object {
        /** How many tests the summary names as the slowest. */
        const val SLOWEST = 5

        /** How many plugins the summary names on one line: more are folded, a line each. */
        const val PLUGINS_SHOWN = 3

        /** [session]'s python: `CPython 3.15.2`. */
        fun python(session: ByTestSession): String = "${session.python.implementation} ${session.python.version}"

        fun plugin(plugin: ByTestSession.Plugin): String = "${plugin.name} ${plugin.version}"

        /** [session]'s arguments as a command line writes them, each quoted where it has to be. */
        fun args(session: ByTestSession): String = ParametersListUtil.join(session.args)

        /**
         * What the Workers row says, where pytest-xdist runs the tests: how many it started, [workers], and how
         * many `-n` asked for where that differs, as `--maxprocesses` cuts it; that it runs them in workers
         * alone where `by` told of none. Null where it runs them in none.
         */
        fun workers(session: ByTestSession, workers: ByTestWorkers?): String? = when {
            workers == null -> if (session.xdist) BasedPythonBundle.message("card.session.xdist.workers") else null
            workers.asked != null && workers.asked != workers.workers -> BasedPythonBundle.message("card.session.xdist.asked", workers.workers, workers.asked)
            else -> workers.workers.toString()
        }

        /** What the summary says of [session] and its [workers], each line a title and its value, as Copy as Text writes them. */
        fun sessionRows(session: ByTestSession, workers: ByTestWorkers? = null): List<Pair<String, String>> = buildList {
            add(BasedPythonBundle.message("card.session.python") to "${python(session)} (${session.python.executable})")
            add(BasedPythonBundle.message("card.session.pytest") to session.pytest)
            add(BasedPythonBundle.message("card.session.rootdir") to session.rootdir)
            add(BasedPythonBundle.message("card.session.configfile") to (session.configfile ?: BasedPythonBundle.message("card.session.none")))
            if (session.shownPlugins.isNotEmpty()) add(BasedPythonBundle.message("card.session.plugins") to session.shownPlugins.joinToString(", ", transform = ::plugin))
            workers(session, workers)?.let { add(BasedPythonBundle.message("card.session.xdist") to it) }
            if (session.args.isNotEmpty()) add(BasedPythonBundle.message("card.session.args") to args(session))
        }

        /**
         * The summary of [node]'s tests, the paths it names found by [place], and the session's rootdir by
         * [directory]: read off the EDT, as they read the file system.
         */
        fun of(
            node: SMTestProxy,
            reports: ByTestRunReports,
            place: (String) -> VirtualFile? = { null },
            directory: (String) -> VirtualFile? = { null },
        ): ByTestSummaryModel {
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
            val skips = tests.filter { kind(it) == Kind.SKIPPED }.groupBy { reports.of(it)?.report?.reason }
                .map { (reason, of) -> Skip(reason, of) }.sortedByDescending { it.tests.size }
            val root = node.parent == null
            val session = reports.session?.takeIf { root }
            val files = (warnings.keys.mapNotNull { it.file } + listOfNotNull(session?.configfile)).distinct().mapNotNull { path -> place(path)?.let { path to it } } +
                listOfNotNull(session?.rootdir?.let { path -> directory(path)?.let { path to it } })
            return ByTestSummaryModel(
                name = if (node.parent == null) BasedPythonBundle.message("card.summary.root") else node.name,
                counts = tests.groupingBy(::kind).eachCount().toSortedMap(compareBy { it.ordinal }),
                subtests = subtests.groupingBy(::kind).eachCount().toSortedMap(compareBy { it.ordinal }),
                slowest = tests.mapNotNull { test -> (reports.of(test)?.report?.durationMs ?: test.duration)?.let { test to it } }
                    .filter { it.second > 0 }.sortedByDescending { it.second }.take(SLOWEST),
                failures = failures,
                warnings = warnings.map { (warning, of) -> WarningGroup(warning, of) },
                // pytest's header, where `by` sent nothing of the session in its place
                header = if (root && session == null) reports.header.lines().filter { it.isNotBlank() } else emptyList(),
                files = files.toMap(),
                skips = skips,
                session = session,
                workers = reports.workers?.takeIf { root },
            )
        }
    }
}
