package dev.basedpython.pycharm.console

import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.RangeMarker
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The inputs a console has sent `by repl`, each with what became of it: running, ran, or refused.
 *
 * An input is a block of the console's history: from the line its prompt was printed on to the line
 * before the next input's, so what the session printed while it ran — its output, its values, its
 * traceback — is in its block. `by repl --events` says when each input has finished and whether it
 * ran ([ByReplEvents.Event.Finished]): an input that was refused is not part of the session, which the
 * console shows rather than leaving a refused `rate = 0.3` looking like any other line.
 *
 * Told of inputs in the order `by repl` numbers them, from any thread; read while painting, so what it
 * holds is read without a lock.
 */
internal class ByConsoleBlocks(private val clock: () -> Long = System::nanoTime) {

    /** What became of an input. */
    sealed interface State {
        data object Running : State

        /** It ran, and is part of the session, taking [nanos] from being sent to having finished. */
        data class Ran(val nanos: Long) : State

        /** It did not run: `by repl` refused it, or it was interrupted before it started. */
        data class Refused(val nanos: Long) : State
    }

    /** Input [number], as `<by-input-N>` names it, printed in the history at [marker]. */
    class Block(val number: Int, val marker: RangeMarker, private val sentAt: Long) {
        @Volatile
        var state: State = State.Running
            private set

        internal fun finish(ran: Boolean, at: Long) {
            val nanos = (at - sentAt).coerceAtLeast(0)
            state = if (ran) State.Ran(nanos) else State.Refused(nanos)
        }
    }

    private val blocks = CopyOnWriteArrayList<Block>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** The blocks still in the history, in the order they were sent. */
    val all: List<Block> get() = blocks.filter { it.marker.isValid }

    /** Calls [listener] whenever a block is added or finishes, on the thread that told this. */
    fun onChange(listener: () -> Unit) {
        listeners += listener
    }

    /** Input [number] was sent, printed in the history at [marker]. */
    fun sent(number: Int, marker: RangeMarker): Block {
        val block = Block(number, marker, clock())
        blocks += block
        changed()
        return block
    }

    /** Input [number] finished; [ran] when it is part of the session. Null for an input this does not know. */
    fun finished(number: Int, ran: Boolean): Block? {
        val block = blocks.firstOrNull { it.number == number } ?: return null
        block.finish(ran, clock())
        changed()
        return block
    }

    /** Forgets the blocks whose text the history no longer has: a cleared console's. */
    fun prune() {
        blocks.removeIf { !it.marker.isValid }
    }

    private fun changed() = listeners.forEach { it() }

    /** [block] spans [firstLine] to [lastLine] of the history, both included. */
    data class Lines(val block: Block, val firstLine: Int, val lastLine: Int)

    companion object {
        /**
         * The lines of [document] each of [blocks] spans: from the line it starts on to the line before
         * the next one's, less the blank lines it ends in — the history's last line, where the next
         * thing printed goes, among them. A block whose start is not at a line of [document] is left
         * out.
         */
        fun lines(blocks: List<Block>, document: Document): List<Lines> {
            val starts = blocks.mapNotNull { block ->
                val marker = block.marker
                if (!marker.isValid || marker.document != document || marker.startOffset > document.textLength) null
                else block to document.getLineNumber(marker.startOffset)
            }.sortedBy { it.second }
            val text = document.charsSequence
            return starts.mapIndexed { index, (block, first) ->
                val next = starts.getOrNull(index + 1)?.second ?: document.lineCount
                var last = (next - 1).coerceAtLeast(first)
                while (last > first && isBlank(text, document.getLineStartOffset(last), document.getLineEndOffset(last))) last--
                Lines(block, first, last)
            }
        }

        private fun isBlank(text: CharSequence, start: Int, end: Int): Boolean =
            (start until end).all { text[it].isWhitespace() }
    }
}
