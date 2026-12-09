package dev.basedpython.pycharm.console

import com.intellij.execution.console.GutterContentProvider
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.util.Disposer
import com.intellij.ui.JBColor
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import dev.basedpython.pycharm.util.BasedPythonBundle
import org.jetbrains.annotations.Nls
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.RoundRectangle2D
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.concurrent.TimeUnit

/**
 * Draws each of a console's inputs ([ByConsoleBlocks]) as a card in its history, as the terminal
 * draws each command: a rounded frame around the input and what it printed, its number on the frame's
 * top edge at the left and what became of it at the right — how long it took when it ran, *Refused*
 * in the error colour when it did not, *Running* in the focus colour until it finishes.
 *
 * All of it is decoration on the history editor, which stays one editor: the text inside the frames is
 * the text the console printed, so selecting, copying and finding across inputs work as before. A
 * range highlighter over the whole history paints every frame (`LINES_IN_RANGE`, so it is asked to
 * paint whatever part of the history is shown), a block inlay above each input makes the room between
 * two frames, and the content's border keeps the text off the frames' sides. This is how the
 * platform's terminal decorates its blocks (`TerminalBlocksDecorator`, measured in 263.8311).
 *
 * The renderers are called while the editor paints, so they read only what [ByConsoleBlocks] and the
 * editor already hold, and take no lock.
 */
internal class ByConsoleBlockFrames(
    private val editor: EditorEx,
    private val blocks: ByConsoleBlocks,
    parent: Disposable,
) : Disposable {

    /** The room made above each input; on the EDT only. */
    private val gaps = HashMap<ByConsoleBlocks.Block, Inlay<*>>()

    private var highlighter: RangeHighlighter? = null

    @Volatile
    private var disposed = false

    init {
        Disposer.register(parent, this)
        editor.contentComponent.border = JBUI.Borders.empty(0, TEXT_INSET)
        blocks.onChange(::updateLater)
        editor.document.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                // the history cleared: its inputs went with it, and so did the highlighter over it;
                // brought up to date after the change rather than inside it
                if (event.document.textLength == 0 || highlighter?.isValid != true) updateLater()
            }
        }, this)
        update()
    }

    private fun updateLater() {
        ApplicationManager.getApplication().invokeLater({ update() }, { disposed || editor.isDisposed })
    }

    /** Brings the decoration up to date with [blocks]. On the EDT. */
    fun update() {
        if (disposed || editor.isDisposed) return
        if (highlighter?.isValid != true) {
            highlighter?.dispose()
            highlighter = editor.markupModel.addRangeHighlighter(
                0, editor.document.textLength,
                // below everything else: a frame is painted behind the text it surrounds
                HighlighterLayer.FIRST - 100, null, HighlighterTargetArea.LINES_IN_RANGE,
            ).also {
                it.isGreedyToLeft = true
                it.isGreedyToRight = true
                it.customRenderer = FrameRenderer(blocks)
            }
        }
        blocks.prune()
        val shown = blocks.all
        val gone = gaps.keys - shown.toSet()
        gone.forEach { block -> gaps.remove(block)?.let(Disposer::dispose) }
        val first = shown.firstOrNull()
        for (block in shown) {
            if (gaps[block]?.isValid == true) continue
            val height = if (block === first) FIRST_GAP else GAP
            editor.inlayModel.addBlockElement(block.marker.startOffset, false, true, GAP_PRIORITY, Gap(height))?.let { gaps[block] = it }
        }
        editor.contentComponent.repaint()
    }

    override fun dispose() {
        disposed = true
        gaps.values.forEach(Disposer::dispose)
        gaps.clear()
        highlighter?.dispose()
        highlighter = null
    }

    /** Empty room of [height] unscaled pixels above an input's first line. */
    private class Gap(private val height: Int) : EditorCustomElementRenderer {
        override fun calcWidthInPixels(inlay: Inlay<*>): Int = 0
        override fun calcHeightInPixels(inlay: Inlay<*>): Int = JBUI.scale(height)
    }

    /** Paints every input's frame that the painted area shows. */
    private class FrameRenderer(private val blocks: ByConsoleBlocks) : CustomHighlighterRenderer {
        override fun paint(editor: Editor, highlighter: RangeHighlighter, g: Graphics) {
            val document = editor.document
            val clip = g.clipBounds
            val area = editor.scrollingModel.visibleArea
            val left = (area.x + JBUI.scale(FRAME_INSET)).toFloat()
            // clear of the vertical scroll bar, which the new UI lays over the content
            val scrollBar = (editor as? EditorEx)?.scrollPane?.verticalScrollBar?.takeIf { it.isVisible }?.width ?: 0
            val right = (area.x + area.width - scrollBar - JBUI.scale(FRAME_INSET)).toFloat()
            if (right <= left) return
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                g2.stroke = BasicStroke(JBUIScale.scale(1f))
                g2.font = JBFont.small()
                for (lines in ByConsoleBlocks.lines(blocks.all, document)) {
                    val top = editor.offsetToXY(document.getLineStartOffset(lines.firstLine)).y - JBUI.scale(PAD)
                    val bottom = editor.offsetToXY(document.getLineEndOffset(lines.lastLine)).y + editor.lineHeight + JBUI.scale(PAD)
                    if (clip != null && (bottom < clip.y - LEGEND_ROOM || top > clip.y + clip.height + LEGEND_ROOM)) continue
                    val state = lines.block.state
                    val arc = JBUI.scale(ARC).toFloat()
                    g2.color = frameColor(state)
                    g2.draw(RoundRectangle2D.Float(left, top.toFloat(), right - left, (bottom - top).toFloat(), arc, arc))
                    legend(g2, editor, BasedPythonBundle.message("console.block.number", lines.block.number), left + JBUI.scale(LEGEND_INSET), top, alignRight = false, NamedColorUtil.getInactiveTextColor())
                    legend(g2, editor, label(state), right - JBUI.scale(LEGEND_INSET), top, alignRight = true, labelColor(state))
                }
            } finally {
                g2.dispose()
            }
        }

        /** [text] on the frame's top edge at [y], over a gap cut in the edge, from [x] or ending at it. */
        private fun legend(g: Graphics2D, editor: Editor, text: String, x: Float, y: Int, alignRight: Boolean, color: Color) {
            val metrics = g.fontMetrics
            val width = metrics.stringWidth(text)
            val pad = JBUI.scale(LEGEND_PAD)
            val start = if (alignRight) x - width - pad else x + pad
            g.color = editor.colorsScheme.defaultBackground
            g.fillRect((start - pad).toInt(), y - metrics.ascent / 2 - 1, width + 2 * pad, metrics.ascent + 2)
            g.color = color
            g.drawString(text, start, (y + metrics.ascent / 2 - 1).toFloat())
        }
    }

    companion object {
        /** Unscaled: room between the content's edge and a frame, and between a frame and the text inside it. */
        private const val FRAME_INSET = 4
        private const val TEXT_INSET = 14

        /** Unscaled: room between a frame and the first and last line inside it. */
        private const val PAD = 6

        /** Unscaled: the room above an input, for its frame's top, the legend on it, and the gap to the frame before. */
        private const val GAP = 2 * PAD + 8
        private const val FIRST_GAP = PAD + 8

        private const val ARC = 12
        private const val LEGEND_INSET = 10
        private const val LEGEND_PAD = 4

        /** Pixels above and below the painted area in which a frame's legend can still reach into it. */
        private const val LEGEND_ROOM = 16

        /** Before other block inlays at the same place, so the room is above them. */
        private const val GAP_PRIORITY = Int.MAX_VALUE

        private fun frameColor(state: ByConsoleBlocks.State): Color = when (state) {
            ByConsoleBlocks.State.Running -> JBUI.CurrentTheme.Focus.focusColor()
            is ByConsoleBlocks.State.Ran -> JBColor.border()
            is ByConsoleBlocks.State.Refused -> NamedColorUtil.getErrorForeground()
        }

        private fun labelColor(state: ByConsoleBlocks.State): Color = when (state) {
            ByConsoleBlocks.State.Running -> JBUI.CurrentTheme.Focus.focusColor()
            is ByConsoleBlocks.State.Ran -> NamedColorUtil.getInactiveTextColor()
            is ByConsoleBlocks.State.Refused -> NamedColorUtil.getErrorForeground()
        }

        /** What a frame says became of its input. */
        @Nls
        fun label(state: ByConsoleBlocks.State): String = when (state) {
            ByConsoleBlocks.State.Running -> BasedPythonBundle.message("console.block.running")
            is ByConsoleBlocks.State.Ran -> duration(state.nanos)
            is ByConsoleBlocks.State.Refused -> BasedPythonBundle.message("console.block.refused")
        }

        /**
         * [nanos] as short as a frame's edge needs it: milliseconds under a second, seconds to a tenth
         * under ten, whole seconds under a minute, and minutes and seconds after that. The platform's
         * own narrow form writes 3.1 seconds as *3 sec 100 ms*.
         */
        @Nls
        private fun duration(nanos: Long): String {
            val millis = TimeUnit.NANOSECONDS.toMillis(nanos)
            return when {
                millis < 1 -> BasedPythonBundle.message("console.block.underAMillisecond")
                millis < 1_000 -> BasedPythonBundle.message("console.block.milliseconds", millis)
                millis < 10_000 -> BasedPythonBundle.message("console.block.seconds", TENTHS.get().format(millis / 1_000.0))
                millis < 60_000 -> BasedPythonBundle.message("console.block.seconds", millis / 1_000)
                else -> BasedPythonBundle.message("console.block.minutes", millis / 60_000, millis % 60_000 / 1_000)
            }
        }

        /** Seconds to a tenth, in the user's locale; a format is not safe to share between threads. */
        private val TENTHS = ThreadLocal.withInitial {
            NumberFormat.getNumberInstance().apply {
                minimumFractionDigits = 1
                maximumFractionDigits = 1
                roundingMode = RoundingMode.DOWN
            }
        }
    }
}

/**
 * The history's gutter while its inputs are cards: no `>` before an input and no rule under a line.
 *
 * The cards say where each input starts and ends, by number, so the platform's marks would only say
 * it again; and they would say it in the wrong place. The language console draws both at a fixed
 * height per line, `(line + 1) * lineHeight` (`ConsoleGutterComponent.paintAnnotations`, and the
 * separators' renderer in `LanguageConsoleBuilder.GutteredLanguageConsole`, in 263.8311), which the
 * room the cards make between inputs moves every line below away from: measured in the sandbox, the
 * marks of the third input onwards sat lines above it.
 */
internal object ByConsoleCardGutter : GutterContentProvider() {
    override fun hasText(): Boolean = false
    override fun getText(line: Int, editor: Editor): String? = null
    override fun getToolTip(line: Int, editor: Editor): String? = null
    override fun doAction(line: Int, editor: Editor) = Unit
    override fun drawIcon(line: Int, g: Graphics, y: Int, editor: Editor): Boolean = false
    override fun isShowSeparatorLine(line: Int, editor: Editor): Boolean = false
}
