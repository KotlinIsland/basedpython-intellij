package dev.basedpython.pycharm.util

import com.intellij.openapi.diagnostic.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration

/**
 * Runs [action] once requests have stopped arriving for [quiet], never two at a time.
 *
 * Requests are a conflated channel read by one coroutine, so there is no job handle for two
 * threads to race over: however many arrive, and from wherever, at most one run is pending while
 * one is in progress, and a request made during a run produces exactly one more run after it.
 *
 * Lives as long as [scope]; a service's injected scope makes that the service's lifetime, which
 * ends with its project and with the plugin.
 */
internal class Debounced(
    scope: CoroutineScope,
    private val quiet: Duration,
    private val action: suspend () -> Unit,
) {
    /** Each request carries the [cancel] generation it was made in. */
    private val requests = Channel<Long>(Channel.CONFLATED)

    /** Bumped by [cancel]: a request made before it is not run. */
    private val generation = AtomicLong()

    /** The run in progress, which [cancel] stops. */
    @Volatile
    private var running: Job? = null

    init {
        scope.launch {
            for (first in requests) {
                // Every request that arrives inside the window restarts it.
                var last = first
                while (true) last = withTimeoutOrNull(quiet) { requests.receive() } ?: break
                val run = launch(start = CoroutineStart.LAZY) {
                    try {
                        action()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // One failed run must not stop every later request from being served.
                        LOG.warn("debounced action failed", e)
                    }
                }
                // Published before the generation is looked at, so a cancel either sees this run or
                // bumped the generation first and so stops it here.
                running = run
                if (last != generation.get()) run.cancel() else run.start()
                run.join()
                running = null
            }
        }
    }

    /** Asks for a run. Safe from any thread; never blocks. */
    fun request() {
        requests.trySend(generation.get())
    }

    /** Drops the pending request, if any, and stops the run in progress. Safe from any thread. */
    fun cancel() {
        generation.incrementAndGet()
        running?.cancel()
    }

    private companion object {
        val LOG = Logger.getInstance(Debounced::class.java)
    }
}
