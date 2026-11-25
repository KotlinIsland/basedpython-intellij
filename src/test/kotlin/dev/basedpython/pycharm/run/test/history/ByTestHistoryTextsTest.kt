package dev.basedpython.pycharm.run.test.history

import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * What the lines above a test say of its history: how long its last run took and how long ago, as the
 * agreed `12 ms, 2 min ago`, and that it failed some of its last runs only when it also passed some.
 */
@TestApplication
class ByTestHistoryTextsTest {

    private val now = 1_800_000_000_000L

    private fun run(outcome: ByTestOutcome, duration: Long? = 12, ago: Long = 2 * MINUTE) = ByTestRun(outcome, duration, now - ago, now - ago)

    @Test
    fun `durations read as a test's are read`() {
        assertEquals("0 ms", ByTestHistoryTexts.duration(0))
        assertEquals("12 ms", ByTestHistoryTexts.duration(12))
        assertEquals("999 ms", ByTestHistoryTexts.duration(999))
        assertEquals("1.0 s", ByTestHistoryTexts.duration(1000))
        assertEquals("1.2 s", ByTestHistoryTexts.duration(1299))
        assertEquals("9.9 s", ByTestHistoryTexts.duration(9999))
        assertEquals("10 s", ByTestHistoryTexts.duration(10_000))
        assertEquals("59 s", ByTestHistoryTexts.duration(59_999))
        assertEquals("2 min 5 s", ByTestHistoryTexts.duration(125_000))
        assertEquals("1 h 20 min", ByTestHistoryTexts.duration(80 * MINUTE + 59_000))
    }

    @Test
    fun `ages are rounded down, and a time to come is just now`() {
        assertEquals("just now", ByTestHistoryTexts.age(now - 59_999, now))
        assertEquals("just now", ByTestHistoryTexts.age(now + 5000, now))
        assertEquals("1 min ago", ByTestHistoryTexts.age(now - MINUTE, now))
        assertEquals("59 min ago", ByTestHistoryTexts.age(now - HOUR + 1, now))
        assertEquals("1 h ago", ByTestHistoryTexts.age(now - HOUR, now))
        assertEquals("23 h ago", ByTestHistoryTexts.age(now - DAY + 1, now))
        assertEquals("1 day ago", ByTestHistoryTexts.age(now - DAY, now))
        assertEquals("3 days ago", ByTestHistoryTexts.age(now - 3 * DAY, now))
    }

    /** Pass or fail stays the gutter's; a skip, which the gutter draws as though not run, says so. */
    @Test
    fun `the last run says how long and how long ago`() {
        assertEquals("12 ms, 2 min ago", ByTestHistoryTexts.lastRun(run(ByTestOutcome.PASSED), now))
        assertEquals("12 ms, 2 min ago", ByTestHistoryTexts.lastRun(run(ByTestOutcome.FAILED), now))
        assertEquals("skipped, 2 min ago", ByTestHistoryTexts.lastRun(run(ByTestOutcome.SKIPPED), now))
        assertEquals("2 min ago", ByTestHistoryTexts.lastRun(run(ByTestOutcome.PASSED, duration = null), now))
    }

    @Test
    fun `a test is flaky only when its runs both passed and failed`() {
        val passed = run(ByTestOutcome.PASSED)
        val failed = run(ByTestOutcome.FAILED)
        val skipped = run(ByTestOutcome.SKIPPED)
        assertNull(ByTestHistoryTexts.flaky(emptyList()))
        assertNull(ByTestHistoryTexts.flaky(List(10) { passed }))
        assertNull(ByTestHistoryTexts.flaky(List(10) { failed }))
        assertNull(ByTestHistoryTexts.flaky(listOf(failed, skipped, failed)))
        assertEquals(
            "failed 3 of last 10 · run until it fails",
            ByTestHistoryTexts.flaky(List(7) { passed } + List(3) { failed }),
        )
        // a skip is neither, and is not counted
        assertEquals("failed 1 of last 2 · run until it fails", ByTestHistoryTexts.flaky(listOf(skipped, passed, skipped, failed)))
    }

    @Test
    fun `a listed run says how it came out`() {
        assertEquals("failed, 12 ms, 2 min ago", ByTestHistoryTexts.listed(run(ByTestOutcome.FAILED), now))
        assertEquals("passed, 3 h ago", ByTestHistoryTexts.listed(run(ByTestOutcome.PASSED, duration = null, ago = 3 * HOUR), now))
        assertEquals("skipped, 0 ms, just now", ByTestHistoryTexts.listed(run(ByTestOutcome.SKIPPED, duration = 0, ago = 0), now))
        assertEquals("run 4 of 100 until it fails · stop", ByTestHistoryTexts.repeating(4, 100))
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR
    }
}
