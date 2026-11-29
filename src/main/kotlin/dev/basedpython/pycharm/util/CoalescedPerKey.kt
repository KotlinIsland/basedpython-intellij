package dev.basedpython.pycharm.util

import com.intellij.openapi.diagnostic.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs [action] for a key as soon as it is asked for, with no wait, but never two runs for one key at
 * a time: a request while the key's run is in progress makes exactly one more run after it, however
 * many such requests come. Each key on its own.
 *
 * For what the server already debounced: answering a notification at once, and coalescing only what
 * arrives while the answer is being fetched. Unlike [DebouncedPerKey], a run is never cancelled by a
 * later request, as the later one asks for the same thing again and the run in progress may already
 * be nearly done.
 *
 * Lives as long as [scope]. A key is held only while its run is in progress.
 */
internal class CoalescedPerKey<K : Any>(
    private val scope: CoroutineScope,
    private val action: suspend (K) -> Unit,
) {
    /** A key's runs: whether another was asked for while one is in progress. */
    private class Runs {
        /** Read and written only inside [ConcurrentHashMap.compute] for the key, which is atomic per key. */
        var again = false

        /** Set once the run is launched, just after the key is published. */
        @Volatile
        var job: Job? = null
    }

    private val runs = ConcurrentHashMap<K, Runs>()

    /** Asks for a run for [key]. Safe from any thread; never blocks. */
    fun request(key: K) {
        val fresh = Runs()
        val held = runs.compute(key) { _, held -> held?.also { it.again = true } ?: fresh }
        if (held !== fresh) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            do {
                try {
                    action(key)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // One failed run must not stop later requests for the key from being served.
                    LOG.warn("coalesced action failed", e)
                }
            } while (another(key, fresh))
        }
        // However it ends, cancelled before it started among them, the key is let go of.
        job.invokeOnCompletion { runs.remove(key, fresh) }
        fresh.job = job
        job.start()
    }

    /**
     * Whether another run of [key] was asked for while [runs] was in progress, and if not, lets go of
     * the key: at once, so a request lands either before this, and is run here, or after, and starts
     * afresh.
     */
    private fun another(key: K, runs: Runs): Boolean {
        var again = false
        this.runs.compute(key) { _, held ->
            when {
                held !== runs -> held
                runs.again -> runs.also { it.again = false; again = true }
                else -> null
            }
        }
        return again
    }

    /** Stops every run in progress and drops those asked for after them. */
    fun cancelAll() {
        // A run published but not yet given its job is one this misses; it is the request after this.
        runs.values.forEach { it.job?.cancel() }
    }

    private companion object {
        val LOG = Logger.getInstance(CoalescedPerKey::class.java)
    }
}
