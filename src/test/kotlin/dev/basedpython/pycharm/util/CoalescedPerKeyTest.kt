package dev.basedpython.pycharm.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class CoalescedPerKeyTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterEach
    fun stop() = scope.cancel()

    @Test
    fun `a request runs at once`() = runBlocking {
        val ran = CompletableDeferred<TimeSource.Monotonic.ValueTimeMark>()
        val coalesced = CoalescedPerKey<String>(scope) { ran.complete(TimeSource.Monotonic.markNow()) }

        val asked = TimeSource.Monotonic.markNow()
        coalesced.request("a")

        val waited = withTimeout(5.seconds) { ran.await() } - asked
        assertTrue(waited < 100.milliseconds, "ran $waited after the request")
    }

    @Test
    fun `requests during a run are one more run after it, never one alongside it`() = runBlocking {
        val runs = AtomicInteger()
        val inFlight = AtomicInteger()
        val maxInFlight = AtomicInteger()
        val firstStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val coalesced = CoalescedPerKey<String>(scope) {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            if (runs.incrementAndGet() == 1) {
                firstStarted.complete(Unit)
                release.await()
            }
            inFlight.decrementAndGet()
        }

        coalesced.request("a")
        withTimeout(5.seconds) { firstStarted.await() }
        (1..8).map { Thread { repeat(50) { coalesced.request("a") } }.apply { start() } }.forEach { it.join() }
        delay(200)
        assertEquals(1, runs.get(), "a request must not start a run while one is in progress")

        release.complete(Unit)
        delay(300)

        assertEquals(2, runs.get())
        assertEquals(1, maxInFlight.get())
    }

    @Test
    fun `a request after the runs are done starts afresh`() = runBlocking {
        val runs = AtomicInteger()
        val coalesced = CoalescedPerKey<String>(scope) { runs.incrementAndGet() }

        repeat(3) {
            coalesced.request("a")
            delay(100)
        }

        assertEquals(3, runs.get())
    }

    @Test
    fun `keys are served on their own`() = runBlocking {
        val started = ConcurrentHashMap.newKeySet<String>()
        val coalesced = CoalescedPerKey<String>(scope) { key ->
            started += key
            if (key == "stuck") awaitCancellation()
        }

        coalesced.request("stuck")
        coalesced.request("free")
        delay(200)

        assertEquals(setOf("stuck", "free"), started)
    }

    @Test
    fun `a cancelled run lets go of its key, and a failed one does not stop the next`() = runBlocking {
        val runs = AtomicInteger()
        val coalesced = CoalescedPerKey<String>(scope) {
            when (runs.incrementAndGet()) {
                1 -> awaitCancellation()
                2 -> error("boom")
            }
        }

        coalesced.request("a")
        delay(100)
        coalesced.cancelAll()
        delay(100)
        coalesced.request("a")
        delay(100)
        coalesced.request("a")
        delay(100)

        assertEquals(3, runs.get())
    }
}
