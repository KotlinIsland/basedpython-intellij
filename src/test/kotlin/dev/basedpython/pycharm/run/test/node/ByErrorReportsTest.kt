package dev.basedpython.pycharm.run.test.node

import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** An error row's tooltip: the whole report, escaped and monospaced, capped where a tooltip has to be. */
@TestApplication
class ByErrorReportsTest {

    /** The text in the tooltip's `pre`, its line breaks as the newlines they stand for. */
    private fun body(html: String): String =
        html.substringAfter("<pre>").substringBefore("</pre>").replace("<br/>", "\n").replace("&#39;", "'")

    @Test
    fun `a report is shown whole, escaped, in a pre`() {
        val report = "ImportError while importing test module 'tests/t.py'.\nTraceback:\n  x < 1 & y > 2\nE   ImportError: No module named 'x'\n"
        val html = ByErrorReports.tooltip(report)
        assertTrue(html.startsWith("<html><body><pre>"), html)
        assertEquals(
            "ImportError while importing test module 'tests/t.py'.\nTraceback:\n  x &lt; 1 &amp; y &gt; 2\nE   ImportError: No module named 'x'",
            body(html),
        )
    }

    @Test
    fun `a long report keeps its first lines and its last, and says how many it left out`() {
        val report = (1..100).joinToString("\n") { "line $it" }
        val lines = body(ByErrorReports.tooltip(report)).lines()
        assertEquals(ByErrorReports.MAX_LINES, lines.size)
        assertEquals((1..ByErrorReports.HEAD_LINES).map { "line $it" }, lines.take(ByErrorReports.HEAD_LINES))
        val tail = ByErrorReports.MAX_LINES - ByErrorReports.HEAD_LINES - 1
        assertEquals(((100 - tail + 1)..100).map { "line $it" }, lines.takeLast(tail))
        assertEquals("⋮ ${100 - ByErrorReports.HEAD_LINES - tail} lines more; Copy Error Report copies them all", lines[ByErrorReports.HEAD_LINES])
    }

    @Test
    fun `a long line is cut`() {
        val line = body(ByErrorReports.tooltip("x".repeat(1000)))
        assertEquals(ByErrorReports.MAX_LINE, line.length)
        assertTrue(line.endsWith("…"))
        assertFalse(line.dropLast(1).contains("…"))
    }
}
