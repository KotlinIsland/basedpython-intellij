package dev.basedpython.pycharm.util

import com.intellij.openapi.diagnostic.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/**
 * Runs [action] for a key once requests for that key have stopped arriving for [quiet], each key on
 * its own: a request for one key never delays or cancels another's.
 *
 * A request for a key cancels whatever that key had going, the wait or the [action] itself, so a run
 * that a newer request overtakes stops where it is rather than finishing an answer nobody will take.
 * Unlike [Debounced], then, a run is not waited out: [action] must be safe to cancel at any
 * suspension point.
 *
 * Lives as long as [scope]. A key is held only while its run is pending.
 */
internal class DebouncedPerKey<K : Any>(
    private val scope: CoroutineScope,
    private val quiet: Duration,
    private val action: suspend (K) -> Unit,
) {
    private val runs = ConcurrentHashMap<K, Job>()

    /** Asks for a run for [key], cancelling the one it had. Safe from any thread; never blocks. */
    fun request(key: K) {
        val run = scope.launch(start = CoroutineStart.LAZY) {
            delay(quiet)
            try {
                action(key)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One failed run must not stop later requests for the key from being served.
                LOG.warn("debounced action failed", e)
            }
        }
        // Whichever of two racing requests puts second cancels the first, so one run survives.
        runs.put(key, run)?.cancel()
        run.invokeOnCompletion { runs.remove(key, run) }
        run.start()
    }

    /** Cancels every pending run. */
    fun cancelAll() {
        runs.values.forEach(Job::cancel)
    }

    private companion object {
        val LOG = Logger.getInstance(DebouncedPerKey::class.java)
    }
}
