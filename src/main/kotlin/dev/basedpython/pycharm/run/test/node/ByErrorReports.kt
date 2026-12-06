package dev.basedpython.pycharm.run.test.node

import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.HtmlChunk
import dev.basedpython.pycharm.util.BasedPythonBundle

/**
 * An error row's tooltip: the whole report pytest or `by` gave, of which the row shows one line, as
 * it was printed — monospaced, so a traceback's carets stay under what they point at — and escaped, as
 * a report quotes source and paths that may hold anything.
 *
 * Capped, as a tooltip cannot scroll: a long report keeps its first lines and its last, since pytest
 * puts what failed first and why last (`E   ImportError: …`), and loses those between, saying how many;
 * *Copy Error Report* copies all of it. A long line is cut, as a path or a repr can run on.
 *
 * Picks no line out of the report: which line says what went wrong is `by`'s to say ([ByCollectionError.summary]).
 */
internal object ByErrorReports {

    /** At most this many lines, the elision note among them. */
    const val MAX_LINES = 40

    /** Of which this many are the report's first. */
    const val HEAD_LINES = 4

    /** A longer line is cut to this many characters, the ellipsis among them. */
    const val MAX_LINE = 160

    fun tooltip(report: String): @NlsSafe String = tooltipHtml(report).toString()

    /** [tooltip] as HTML, for `setToolTipText(HtmlChunk)`. */
    fun tooltipHtml(report: String): HtmlChunk {
        val lines = report.trimEnd().lines()
        val kept = if (lines.size <= MAX_LINES) {
            lines
        } else {
            val tail = MAX_LINES - HEAD_LINES - 1
            lines.take(HEAD_LINES) + BasedPythonBundle.message("testNodes.error.elided", lines.size - HEAD_LINES - tail) + lines.takeLast(tail)
        }
        val text = kept.joinToString("\n") { if (it.length > MAX_LINE) it.take(MAX_LINE - 1) + "…" else it }
        return HtmlChunk.html().child(HtmlChunk.body().child(HtmlChunk.text(text).wrapWith("pre")))
    }
}
