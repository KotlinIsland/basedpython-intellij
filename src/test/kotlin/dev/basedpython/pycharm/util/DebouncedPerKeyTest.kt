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
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The per-file wait before a file's tests are asked again, and what a newer edit does to it. */
class DebouncedPerKeyTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterEach
    fun tearDown() = scope.cancel()

    @Test
    fun `a burst of requests for a key is one run, after the burst`() = runBlocking {
        val runs = Collections.synchronizedList(mutableListOf<String>())
        val done = CompletableDeferred<Unit>()
        val debounced = DebouncedPerKey<String>(scope, 100.milliseconds) { runs += it; done.complete(Unit) }
        repeat(20) { debounced.request("a") }
        withTimeout(5.seconds) { done.await() }
        delay(300.milliseconds)
        assertEquals(listOf("a"), runs)
    }

    @Test
    fun `a request overtaking a run cancels it where it is`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val debounced = DebouncedPerKey<String>(scope, 10.milliseconds) {
            if (calls.incrementAndGet() == 1) {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            } else {
                second.complete(Unit)
            }
        }
        debounced.request("a")
        withTimeout(5.seconds) { started.await() }
        debounced.request("a")
        withTimeout(5.seconds) {
            cancelled.await()
            second.await()
        }
        assertEquals(2, calls.get())
    }

    @Test
    fun `a request for one key neither delays nor cancels another's`() = runBlocking {
        val runs = Collections.synchronizedSet(mutableSetOf<String>())
        val both = CompletableDeferred<Unit>()
        val debounced = DebouncedPerKey<String>(scope, 50.milliseconds) {
            runs += it
            if (runs.size == 2) both.complete(Unit)
        }
        debounced.request("a")
        debounced.request("b")
        withTimeout(5.seconds) { both.await() }
        assertEquals(setOf("a", "b"), runs)
    }

    @Test
    fun `a failed run does not stop the next`() = runBlocking {
        val done = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val debounced = DebouncedPerKey<String>(scope, 10.milliseconds) {
            if (calls.incrementAndGet() == 1) throw IllegalStateException("first run fails") else done.complete(Unit)
        }
        debounced.request("a")
        delay(200.milliseconds)
        debounced.request("a")
        withTimeout(5.seconds) { done.await() }
    }
}
