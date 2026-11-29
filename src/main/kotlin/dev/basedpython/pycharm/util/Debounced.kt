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
 * A request can name a quiet of its own: the window a request opens or restarts is the latest
 * request's, so one that names none opens no window at all and runs as soon as no run is in progress
 * ([request] with [Duration.ZERO]), still one at a time.
 *
 * Lives as long as [scope]; a service's injected scope makes that the service's lifetime, which
 * ends with its project and with the plugin.
 */
internal class Debounced(
    scope: CoroutineScope,
    private val quiet: Duration,
    private val action: suspend () -> Unit,
) {
    /** A request: the [cancel] generation it was made in, and the quiet it asks for. */
    private class Request(val generation: Long, val quiet: Duration)

    private val requests = Channel<Request>(Channel.CONFLATED)

    /** Bumped by [cancel]: a request made before it is not run. */
    private val generation = AtomicLong()

    /** The run in progress, which [cancel] stops. */
    @Volatile
    private var running: Job? = null

    /**
     * How many requests have been made, and how many of them the last finished run answered: a run
     * answers every request made before it started. While the two differ a request is pending or
     * running. A request counted just before a run starts and sent just after is answered by the run
     * after, and reads as idle meanwhile, which costs at most a [requestIfIdle] the channel merges with
     * it; it never reads as busy for good. A [cancel] answers every request made before it, as none of
     * them will run.
     */
    private val requested = AtomicLong()
    private val answered = AtomicLong()

    init {
        scope.launch {
            for (first in requests) {
                // Every request that arrives inside the window restarts it, with its own quiet.
                var last = first
                while (true) last = withTimeoutOrNull(last.quiet) { requests.receive() } ?: break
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
                val answering = requested.get()
                if (last.generation != generation.get()) run.cancel() else run.start()
                run.join()
                running = null
                answered.accumulateAndGet(answering, ::maxOf)
            }
        }
    }

    /** Asks for a run, once requests have stopped for [quiet]. Safe from any thread; never blocks. */
    fun request(quiet: Duration = this.quiet) {
        requested.incrementAndGet()
        requests.trySend(Request(generation.get(), quiet))
    }

    /**
     * [request], unless one is already pending or running: for a caller asking for an answer that has
     * not come yet, which the request already made will give it. Asking again while it runs would only
     * run it again after it, for nothing that changed.
     */
    fun requestIfIdle(quiet: Duration = this.quiet) {
        if (!isBusy) request(quiet)
    }

    /** Whether a request is pending or a run is in progress. */
    val isBusy: Boolean get() = requested.get() != answered.get()

    /** Drops the pending request, if any, and stops the run in progress. Safe from any thread. */
    fun cancel() {
        val dropped = requested.get()
        generation.incrementAndGet()
        running?.cancel()
        answered.accumulateAndGet(dropped, ::maxOf)
    }

    private companion object {
        val LOG = Logger.getInstance(Debounced::class.java)
    }
}
