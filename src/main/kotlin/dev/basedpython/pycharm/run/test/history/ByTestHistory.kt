package dev.basedpython.pycharm.run.test.history

import com.intellij.codeInsight.codeVision.CodeVisionHost
import com.intellij.concurrency.ConcurrentCollectionFactory
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import dev.basedpython.pycharm.lsp.vision.ByTestHistoryCodeVision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** How a test came out of one run. A skipped test neither passed nor failed. */
internal enum class ByTestOutcome(val code: Char) {
    PASSED('p'),
    FAILED('f'),
    SKIPPED('s'),
    ;

    companion object {
        fun of(code: Char): ByTestOutcome? = entries.firstOrNull { it.code == code }
    }
}

/**
 * One run of a test, or of a parametrized test's cases summed: how it came out, how long it took
 * ([durationMs], null when the runner said nothing of it), when it finished ([finishedAt], epoch ms),
 * and which run of the IDE's it was part of ([runId]), which is what the cases of one run are summed
 * by and what finds that run's tab again.
 */
internal data class ByTestRun(val outcome: ByTestOutcome, val durationMs: Long?, val finishedAt: Long, val runId: Long)

/**
 * The IDE's own history of each test of the project: the last [PER_TEST] runs of it, each with its
 * outcome, its duration and when it finished, kept by the test's key ([dev.basedpython.pycharm.run.test.tree.ByTestKeys]).
 *
 * The platform's `TestStateStorage` keeps one record a test, its last, and no duration, so it cannot say
 * how long a test took nor whether it fails now and then; this does, for the code vision above each test
 * ([ByTestHistoryCodeVision]). Fed by [ByTestHistoryListener] from the runs of basedpython's own test
 * configuration only.
 *
 * Kept in the project's cache file, outside the project's directory and never shared: it is what this
 * machine has seen, and losing it loses nothing but what the lines above the tests say. Bounded: [PER_TEST]
 * runs a test, and the [TESTS] tests run most recently, so a project run for years keeps the same size.
 * Each test is one string in the file, its runs packed, which keeps a full file near 700 KB.
 *
 * Read from any thread without a lock: a test's runs are an immutable list, replaced whole.
 */
@Service(Service.Level.PROJECT)
@State(name = "BasedPythonTestHistory", storages = [Storage(StoragePathMacros.CACHE_FILE)])
internal class ByTestHistory(private val project: Project, private val scope: CoroutineScope) :
    PersistentStateComponent<ByTestHistory.State> {

    class State {
        /** Each test's key, and its runs packed by [pack], oldest first. */
        var tests: MutableMap<String, String> = LinkedHashMap()
    }

    private val tests = ConcurrentHashMap<String, List<ByTestRun>>()

    /**
     * Each run of this session's id: the identity of its tree's root, weakly, so a run whose tab is gone
     * takes its entry with it. A run's tab is found again from here.
     */
    private val runIds = ConcurrentCollectionFactory.createConcurrentWeakIdentityMap<SMTestProxy.SMRootTestProxy, Long>()

    @Volatile
    private var lastRunId = 0L

    init {
        scope.launch { tick() }
    }

    /** Whether no test has a run: what spares the editor asking `by` for the tests of a file at all. */
    val isEmpty: Boolean get() = tests.isEmpty()

    /** Starts a run, the one [root] is the tree of, and gives its id: when it started, and never one given before. */
    fun runStarted(root: SMTestProxy.SMRootTestProxy): Long = runIds.computeIfAbsent(root) { nextRunId() }

    @Synchronized
    private fun nextRunId(): Long = maxOf(System.currentTimeMillis(), lastRunId + 1).also { lastRunId = it }

    /** The id [runStarted] gave [root]; null for a run it was not told of. */
    fun runIdOf(root: SMTestProxy.SMRootTestProxy): Long? = runIds[root]

    /** The tree of the run [runId] names, while its tab, or anything else, still holds it. */
    fun rootOf(runId: Long): SMTestProxy.SMRootTestProxy? = runIds.entries.firstOrNull { it.value == runId }?.key

    /** Records that the test [key] names finished, as [outcome], in [durationMs], in the run [root] is the tree of. */
    fun record(key: String, outcome: ByTestOutcome, durationMs: Long?, root: SMTestProxy.SMRootTestProxy) {
        record(key, ByTestRun(outcome, durationMs, System.currentTimeMillis(), runStarted(root)))
    }

    @VisibleForTesting
    fun record(key: String, run: ByTestRun) {
        tests.compute(key) { _, runs -> ((runs ?: emptyList()) + run).takeLast(PER_TEST) }
    }

    /**
     * Gives the test [key] names the duration [durationMs] in run [runId], which it was recorded in
     * without: the SM runner tells of a failed or skipped test as finished when it fails or is skipped,
     * before the message that ends it brings its duration.
     */
    fun settle(key: String, runId: Long, durationMs: Long) {
        tests.computeIfPresent(key) { _, runs ->
            runs.map { if (it.runId == runId && it.durationMs != durationMs) it.copy(durationMs = durationMs) else it }
        }
    }

    /** A run has finished: what is above its tests is worked out again, and the oldest tests past [TESTS] forgotten. */
    fun runFinished() {
        trim()
        redrawLater()
    }

    /** The keys of the tests with runs whose key starts with [prefix]: a file's, from its key and `::`. */
    fun keysUnder(prefix: String): List<String> = tests.keys.filter { it.startsWith(prefix) }

    /**
     * The runs of the tests [keys] name, oldest first, as one test's: a parametrized test and its cases
     * summed run by run, so a run failed when any of them failed, passed when none failed and one passed,
     * took what they took together, and finished when the last of them did. The last [PER_TEST] of those.
     */
    fun runsOf(keys: Collection<String>): List<ByTestRun> {
        val all = keys.flatMap { tests[it].orEmpty() }
        if (all.isEmpty()) return emptyList()
        return all.groupBy { it.runId }.map { (runId, runs) -> sum(runId, runs) }.sortedBy { it.runId }.takeLast(PER_TEST)
    }

    private fun sum(runId: Long, runs: List<ByTestRun>): ByTestRun {
        val outcome = when {
            runs.any { it.outcome == ByTestOutcome.FAILED } -> ByTestOutcome.FAILED
            runs.any { it.outcome == ByTestOutcome.PASSED } -> ByTestOutcome.PASSED
            else -> ByTestOutcome.SKIPPED
        }
        val durations = runs.mapNotNull { it.durationMs }
        return ByTestRun(outcome, durations.takeIf { it.isNotEmpty() }?.sum(), runs.maxOf { it.finishedAt }, runId)
    }

    /** Forgets the tests past [TESTS], those whose last run is oldest. */
    private fun trim() {
        val over = tests.size - TESTS
        if (over <= 0) return
        tests.entries.sortedBy { (_, runs) -> runs.maxOfOrNull { it.finishedAt } ?: 0 }.take(over).forEach { tests.remove(it.key, it.value) }
    }

    override fun getState(): State {
        trim()
        return State().also { state ->
            tests.entries.sortedBy { it.key }.forEach { (key, runs) -> state.tests[key] = pack(runs) }
        }
    }

    override fun loadState(state: State) {
        tests.clear()
        for ((key, packed) in state.tests) {
            val runs = unpack(packed).takeLast(PER_TEST)
            if (runs.isNotEmpty()) tests[key] = runs
        }
        trim()
        lastRunId = maxOf(lastRunId, tests.values.flatten().maxOfOrNull { it.runId } ?: 0)
    }

    /**
     * Has the lines above the tests worked out again as the ages they say go stale: each minute while a
     * test ran within the hour, when they count minutes, and each quarter hour after, when they count
     * hours and days. Worked out by the provider alone, from what this holds; nothing asks `by`.
     */
    private suspend fun tick() {
        while (true) {
            delay(tickAfter(System.currentTimeMillis()))
            if (!isEmpty) redraw()
        }
    }

    private fun tickAfter(now: Long): Duration {
        val newest = tests.values.maxOfOrNull { runs -> runs.maxOf { it.finishedAt } } ?: return 15.minutes
        return if ((now - newest).milliseconds < 1.hours) 1.minutes else 15.minutes
    }

    /** Has every editor's history lines worked out again: the code vision host's, on the EDT. */
    suspend fun redraw() = withContext(Dispatchers.EDT) {
        if (project.isDisposed) return@withContext
        project.service<CodeVisionHost>().invalidateProvider(CodeVisionHost.LensInvalidateSignal(null, ByTestHistoryCodeVision.IDS))
    }

    /** Has every editor's history lines worked out again, from a caller that cannot wait for it. */
    fun redrawLater() {
        scope.launch { redraw() }
    }

    @TestOnly
    fun clear() {
        tests.clear()
        runIds.clear()
    }

    companion object {
        /** The runs kept of each test: the "last 10" the flaky line counts in. */
        const val PER_TEST: Int = 10

        /** The tests kept, those run most recently. */
        const val TESTS: Int = 2000

        fun getInstance(project: Project): ByTestHistory = project.service()

        /** [runs] as one string: `p,12,1732550000000,1732549990000;f,,…`, each outcome, duration, finish and run. */
        @VisibleForTesting
        fun pack(runs: List<ByTestRun>): String =
            runs.joinToString(";") { "${it.outcome.code},${it.durationMs ?: ""},${it.finishedAt},${it.runId}" }

        /** What [pack] wrote, less what does not read as a run: a file is the user's to edit. */
        @VisibleForTesting
        fun unpack(packed: String): List<ByTestRun> = packed.split(';').mapNotNull { run ->
            val parts = run.split(',')
            if (parts.size != 4) return@mapNotNull null
            val outcome = parts[0].singleOrNull()?.let(ByTestOutcome::of) ?: return@mapNotNull null
            val duration = if (parts[1].isEmpty()) null else parts[1].toLongOrNull() ?: return@mapNotNull null
            val finishedAt = parts[2].toLongOrNull() ?: return@mapNotNull null
            val runId = parts[3].toLongOrNull() ?: return@mapNotNull null
            ByTestRun(outcome, duration, finishedAt, runId)
        }
    }
}
