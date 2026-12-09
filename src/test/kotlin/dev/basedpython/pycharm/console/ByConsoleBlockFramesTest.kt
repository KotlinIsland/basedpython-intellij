package dev.basedpython.pycharm.console

import com.intellij.execution.console.LanguageConsoleImpl
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.UI
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.testFramework.runInEdtAndWait
import dev.basedpython.pycharm.lang.BasedPythonLanguage
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import dev.basedpython.pycharm.testFramework.withLocksForbidden
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage

/**
 * The cards a console's history draws its inputs in: room above each input, a frame around it, and
 * nothing taken while painting them, which the platform forbids.
 */
@TestFixtures
class ByConsoleBlockFramesTest {

    private val fixture by codeInsightFixture()

    private lateinit var console: LanguageConsoleImpl
    private lateinit var disposable: Disposable
    private lateinit var frames: ByConsoleBlockFrames
    private val blocks = ByConsoleBlocks()

    private val history: EditorEx get() = console.historyViewer

    /** Prints [input] as the console prints what was typed, and [output] after it; sends it as input [number]. */
    private fun run(number: Int, input: String, output: String = "") {
        val start = history.document.textLength
        console.print(ByConsoleSession.PROMPT + input + "\n", ConsoleViewContentType.USER_INPUT)
        if (output.isNotEmpty()) console.print(output, ConsoleViewContentType.NORMAL_OUTPUT)
        console.flushDeferredText()
        blocks.sent(number, history.document.createRangeMarker(start, start + ByConsoleSession.PROMPT.length + input.length))
    }

    private fun start(): ByConsoleBlockFrames {
        disposable = Disposer.newDisposable()
        console = LanguageConsoleImpl(fixture.project, "test", BasedPythonLanguage)
        Disposer.register(disposable, console)
        // a console's editors are made with its component; the history laid out as the tool window would
        console.component
        history.component.setBounds(0, 0, WIDTH, HEIGHT)
        layOut(history.component)
        console.print("answer is 42\n", ConsoleViewContentType.NORMAL_OUTPUT)
        console.flushDeferredText()
        frames = ByConsoleBlockFrames(history, blocks, disposable)
        return frames
    }

    private fun layOut(component: java.awt.Component) {
        component.doLayout()
        (component as? java.awt.Container)?.components?.forEach(::layOut)
    }

    private fun gaps(): Int = history.inlayModel.getBlockElementsInRange(0, history.document.textLength).size

    @Test
    fun `each input gets room above it, and loses it when the console is cleared`() = runInEdtAndWait {
        start()
        try {
            run(1, "let rate = 0.2")
            run(2, "taxed(10.0)", "12.0\n")
            run(3, "rate = 0.3", "error[invalid-assignment]: read-only symbol `rate` cannot be reassigned\n")
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            assertEquals(3, gaps())

            // the console empties its history at its next flush, not at once
            console.clear()
            PlatformTestUtil.waitWithEventsDispatching("the history was not cleared", { history.document.textLength == 0 }, 10)
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            assertEquals(0, gaps())
            assertEquals(emptyList<ByConsoleBlocks.Block>(), blocks.all)

            // and a console cleared goes on framing what is run in it
            run(4, "rate", "0.2\n")
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            assertEquals(1, gaps())
        } finally {
            Disposer.dispose(disposable)
        }
    }

    @Test
    fun `the frames are painted without a lock, and paint something`() {
        runInEdtAndWait {
            start()
            run(1, "let rate = 0.2")
            run(2, "taxed(10.0)", "12.0\n")
            run(3, "rate = 0.3", "error[invalid-assignment]: read-only symbol `rate` cannot be reassigned\n")
            run(4, "input()")
            blocks.finished(1, ran = true)
            blocks.finished(2, ran = true)
            blocks.finished(3, ran = false)
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        }
        try {
            val framed = timeoutRunBlocking(context = Dispatchers.UI) { withLocksForbidden { paint() } }
            onEdt { Disposer.dispose(frames) }
            val plain = timeoutRunBlocking(context = Dispatchers.UI) { paint() }
            assertNotEquals(plain, framed, "the frames changed nothing that was painted")
        } finally {
            onEdt { Disposer.dispose(disposable) }
        }
    }

    /** Paints the history and returns its pixels. */
    private fun paint(): List<Int> {
        val component = history.contentComponent
        val image = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            component.paint(g)
        } finally {
            g.dispose()
        }
        return image.getRGB(0, 0, WIDTH, HEIGHT, null, 0, WIDTH).toList()
    }

    private companion object {
        const val WIDTH = 800
        const val HEIGHT = 400
    }
}
