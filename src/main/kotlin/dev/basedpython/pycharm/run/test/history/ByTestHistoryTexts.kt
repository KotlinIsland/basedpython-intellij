package dev.basedpython.pycharm.run.test.history

import dev.basedpython.pycharm.util.BasedPythonBundle
import org.jetbrains.annotations.Nls

/**
 * What the lines above a test say of its history ([ByTestHistory]): only what its gutter icon cannot,
 * which draws whether it last passed.
 */
internal object ByTestHistoryTexts {

    /**
     * The last run: `12 ms, 2 min ago`, how long it took and how long ago it finished; a skipped run says
     * so, `skipped, 2 min ago`, as the gutter draws a skipped test as though it had not run, and a run
     * whose duration nobody gave says only when it was.
     */
    fun lastRun(run: ByTestRun, now: Long): @Nls String {
        val age = age(run.finishedAt, now)
        return when {
            run.outcome == ByTestOutcome.SKIPPED -> BasedPythonBundle.message("testHistory.lastRun.skipped", age)
            run.durationMs == null -> age
            else -> BasedPythonBundle.message("testHistory.lastRun", duration(run.durationMs), age)
        }
    }

    /**
     * `failed 3 of last 10 · run until it fails`, when [runs] hold both a pass and a failure; null when
     * they do not, as a test that always passes or always fails is not flaky, and the gutter already
     * says which. Skipped runs are neither, and are not counted in either number.
     */
    fun flaky(runs: List<ByTestRun>): @Nls String? {
        val failed = runs.count { it.outcome == ByTestOutcome.FAILED }
        val passed = runs.count { it.outcome == ByTestOutcome.PASSED }
        if (failed == 0 || passed == 0) return null
        return BasedPythonBundle.message("testHistory.flaky", failed, failed + passed)
    }

    /** What the flaky line says while the test is being run until it fails: which [run] of [cap] it is on. */
    fun repeating(run: Int, cap: Int): @Nls String = BasedPythonBundle.message("testHistory.repeating", run, cap)

    /** One run, in the list a click shows when its tab is gone: `failed, 15 ms, 3 min ago`. */
    fun listed(run: ByTestRun, now: Long): @Nls String {
        val age = age(run.finishedAt, now)
        val said = if (run.durationMs == null) age else BasedPythonBundle.message("testHistory.lastRun", duration(run.durationMs), age)
        return when (run.outcome) {
            ByTestOutcome.PASSED -> BasedPythonBundle.message("testHistory.runs.passed", said)
            ByTestOutcome.FAILED -> BasedPythonBundle.message("testHistory.runs.failed", said)
            ByTestOutcome.SKIPPED -> BasedPythonBundle.message("testHistory.runs.skipped", said)
        }
    }

    /**
     * [ms] as a test's duration is read: `12 ms` under a second, `1.2 s` under ten, `42 s` under a minute,
     * `2 min 5 s` under an hour, and `1 h 20 min` beyond.
     */
    fun duration(ms: Long): @Nls String = when {
        ms < SECOND -> BasedPythonBundle.message("testHistory.duration.ms", ms.coerceAtLeast(0))
        ms < 10 * SECOND -> BasedPythonBundle.message("testHistory.duration.tenths", ms / 100 / 10.0)
        ms < MINUTE -> BasedPythonBundle.message("testHistory.duration.seconds", ms / SECOND)
        ms < HOUR -> BasedPythonBundle.message("testHistory.duration.minutes", ms / MINUTE, ms % MINUTE / SECOND)
        else -> BasedPythonBundle.message("testHistory.duration.hours", ms / HOUR, ms % HOUR / MINUTE)
    }

    /**
     * How long before [now] [at] was: `just now` within a minute, then `2 min ago`, `3 h ago` and
     * `4 days ago`, each rounded down. A time after [now], a clock set back, is just now.
     */
    fun age(at: Long, now: Long): @Nls String {
        val ago = now - at
        return when {
            ago < MINUTE -> BasedPythonBundle.message("testHistory.age.now")
            ago < HOUR -> BasedPythonBundle.message("testHistory.age.minutes", ago / MINUTE)
            ago < DAY -> BasedPythonBundle.message("testHistory.age.hours", ago / HOUR)
            else -> BasedPythonBundle.message("testHistory.age.days", ago / DAY)
        }
    }

    private const val SECOND = 1000L
    private const val MINUTE = 60 * SECOND
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR
}
