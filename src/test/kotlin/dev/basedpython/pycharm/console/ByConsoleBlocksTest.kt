package dev.basedpython.pycharm.console

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.console.ByConsoleBlocks.State
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * A console's inputs as blocks of its history: what became of each, from `by repl`'s `finished`
 * events, and which lines of the history each spans.
 */
@TestFixtures
class ByConsoleBlocksTest {

    private val fixture by codeInsightFixture()

    /** A history as the console prints one: what the session printed first, then each input and its output. */
    private val history = """
        |answer is 42
        |>>> let rate = 0.2
        |>>> def taxed(amount: float) -> float:
        |...     return amount * (1 + rate)
        |>>> taxed(10.0)
        |12.0
        |
        |>>> rate = 0.3
        |error[invalid-assignment]: read-only symbol `rate` cannot be reassigned
        |>>> taxed(
        |""".trimMargin()

    private var now = 0L
    private val blocks = ByConsoleBlocks { now }

    /** Sends input [number] of [document], which starts on [line]. */
    private fun send(document: Document, number: Int, line: Int) {
        blocks.sent(number, document.createRangeMarker(document.getLineStartOffset(line), document.getLineEndOffset(line)))
    }

    /** Sends the inputs of [document], numbered from 1, each starting on the line [lines] gives. */
    private fun sendAll(document: Document, vararg lines: Int) =
        lines.forEachIndexed { index, line -> send(document, index + 1, line) }

    @Test
    fun `an input runs until by repl says it finished, and then ran or was refused, after the time it took`() = onEdt {
        val document = EditorFactory.getInstance().createDocument(history)
        now = 1_000
        send(document, 1, line = 1)
        now = 5_000
        send(document, 2, line = 4)
        assertEquals(listOf(State.Running, State.Running), blocks.all.map { it.state })

        now = 39_000_000
        blocks.finished(1, ran = true)
        now = 40_000_000
        blocks.finished(2, ran = false)

        assertEquals(listOf(State.Ran(38_999_000), State.Refused(39_995_000)), blocks.all.map { it.state })
        assertNull(blocks.finished(3, ran = true), "an input never sent")
    }

    @Test
    fun `a block spans its input and what it printed, up to the next input, less the blank lines it ends in`() = onEdt {
        val document = EditorFactory.getInstance().createDocument(history)
        sendAll(document, 1, 2, 4, 7, 9)

        val spans = ByConsoleBlocks.lines(blocks.all, document).map { it.block.number to (it.firstLine..it.lastLine) }

        assertEquals(
            listOf(
                1 to 1..1,
                // the continuation line is part of the input
                2 to 2..3,
                // its value is part of it, the blank line after it is not
                3 to 4..5,
                4 to 7..8,
                // the last input, running: the empty line the next print goes on is not part of it
                5 to 9..9,
            ),
            spans,
        )
    }

    @Test
    fun `clearing the console forgets its inputs`() = onEdt {
        val document = EditorFactory.getInstance().createDocument(history)
        sendAll(document, 1, 2)

        WriteCommandAction.runWriteCommandAction(fixture.project) { document.setText("") }
        blocks.prune()

        assertEquals(emptyList<ByConsoleBlocks.Block>(), blocks.all)
        assertEquals(emptyList<ByConsoleBlocks.Lines>(), ByConsoleBlocks.lines(blocks.all, document))
    }

    @Test
    fun `a frame says how long an input that ran took, and whether one was refused or is running`() {
        fun label(state: State) = ByConsoleBlockFrames.label(state)
        assertEquals("Running", label(State.Running))
        assertEquals("Refused", label(State.Refused(5_000_000)))
        assertEquals("< 1 ms", label(State.Ran(400_000)))
        assertEquals("38 ms", label(State.Ran(38_000_000)))
        assertEquals("3.1 s", label(State.Ran(3_190_000_000)))
        assertEquals("42 s", label(State.Ran(42_500_000_000)))
        assertEquals("1 min 4 s", label(State.Ran(64_000_000_000)))
    }
}
