package dev.basedpython.pycharm.run.test.history

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Running a test until it fails: run after run until one fails, one is stopped, or the cap's worth have
 * all passed, and never a run after the loop is cancelled; and how one finished run reads.
 */
class ByRunUntilFailureTest {

    @Test
    fun `it stops at the first failure`() = runBlocking {
        val started = mutableListOf<Int>()
        val result = repeatUntilFailure(100, onRun = { started += it }) { run ->
            if (run == 4) ByRunOutcome.FAILED else ByRunOutcome.PASSED
        }
        assertEquals(ByRepeatResult.Failed(4), result)
        assertEquals(listOf(1, 2, 3, 4), started)
    }

    @Test
    fun `it stops when a run is stopped`() = runBlocking {
        val started = mutableListOf<Int>()
        val result = repeatUntilFailure(100, onRun = { started += it }) { run ->
            if (run == 3) ByRunOutcome.STOPPED else ByRunOutcome.PASSED
        }
        assertEquals(ByRepeatResult.Stopped(passed = 2), result)
        assertEquals(listOf(1, 2, 3), started)
    }

    @Test
    fun `it stops at the cap when every run passes`() = runBlocking {
        var runs = 0
        val result = repeatUntilFailure(ByRunUntilFailure.CAP, onRun = {}) { runs++; ByRunOutcome.PASSED }
        assertEquals(ByRepeatResult.Passed(ByRunUntilFailure.CAP), result)
        assertEquals(ByRunUntilFailure.CAP, runs)
    }

    /** Cancelled mid-run, as the progress's cancel does: that run ends, and no other starts. */
    @Test
    fun `cancelled, it starts no more runs`() = runBlocking {
        val started = mutableListOf<Int>()
        val third = CompletableDeferred<Unit>()
        var interrupted = false
        val loop = async {
            repeatUntilFailure(100, onRun = { started += it }) { run ->
                if (run < 3) return@repeatUntilFailure ByRunOutcome.PASSED
                third.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    interrupted = true
                }
            }
        }
        third.await()
        loop.cancelAndJoin()
        assertTrue(loop.isCancelled)
        assertTrue(interrupted)
        assertEquals(listOf(1, 2, 3), started)
    }

    @Test
    fun `a finished run reads as passed, failed or stopped`() {
        fun outcome(stop: Boolean = false, cut: Boolean = false, failed: Boolean = false, exit: Int? = 0, ran: Boolean = true) =
            outcomeOf(stopRequested = stop, treeCutShort = cut, failed = failed, exitCode = exit, testsRan = ran)
        assertEquals(ByRunOutcome.PASSED, outcome())
        assertEquals(ByRunOutcome.PASSED, outcome(exit = null))
        assertEquals(ByRunOutcome.FAILED, outcome(failed = true, exit = 1))
        // a fixture's teardown failing, pytest's 1 with every test passed; nothing collected, its 5
        assertEquals(ByRunOutcome.FAILED, outcome(exit = 1))
        assertEquals(ByRunOutcome.FAILED, outcome(exit = 5, ran = false))
        assertEquals(ByRunOutcome.FAILED, outcome(ran = false))
        // the run tab's Stop between two tests leaves a whole tree and a killed process
        assertEquals(ByRunOutcome.STOPPED, outcome(stop = true, exit = 143))
        assertEquals(ByRunOutcome.STOPPED, outcome(stop = true, failed = true, exit = 1))
        assertEquals(ByRunOutcome.STOPPED, outcome(cut = true, failed = true, exit = 137))
    }
}
