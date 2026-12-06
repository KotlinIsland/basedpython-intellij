package dev.basedpython.pycharm.run.test.node

import dev.basedpython.pycharm.run.model.ByCollectionOutputAnswer
import dev.basedpython.pycharm.run.model.ByReplies
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.time.ZoneOffset

/**
 * What *View Collection Output* shows of what a real `by` answered to `by/testCollectionOutput`
 * ([ByReplies.outputProbe]): the only answer to "why did the collection fail", and to "why not the
 * tests I expected".
 */
class ByCollectionOutputTest {

    private fun render(answer: ByCollectionOutputAnswer, static: Boolean = false, windows: Boolean = false) =
        ByCollectionOutput.render(answer, static, tempDirectory = Path.of("/home/me/tmp"), windows = windows, zone = ZoneOffset.UTC)

    private fun wrote(probe: String) = ByCollectionOutputAnswer.Wrote(ByReplies.outputProbe(probe).output)

    @Test
    fun `the probes were recorded with the by that answers by testCollectionOutput`() {
        assertEquals("by 0.0.5 (69ec4b6c6 2026-12-07)", ByReplies.outputProbesBy)
    }

    @Test
    fun `how the collection ran comes first, then the command line by ran and how to run it by hand`() {
        val text = render(wrote("clean"))
        val lines = text.lines()
        assertEquals("by's last collection of /probe", lines[0], text)
        // In the zone given, from by's RFC 3339 instant, which carries microseconds.
        assertTrue(Regex("""^ {2}started {4}2026-12-06 \d\d:\d\d:\d\d\.\d{3} \(Z\)$""").matches(lines[1]), text)
        assertTrue(Regex("""^ {2}took {7}\d+ ms$""").matches(lines[2]), text)
        // 0 is by collect-tests' own status, never a verdict on the collection, which says so.
        assertTrue(lines[3].startsWith("  exit code  0 (by collect-tests' own"), text)
        assertTrue("by ran, in /probe:" in text, text)
        val command = ByReplies.outputProbe("clean").output.command!!
        assertEquals(listOf("/probe/.venv/bin/by", "collect-tests", "--out"), command.take(3))
        assertTrue("  ${command.joinToString(" ")}\n" in text, text)
        // By hand: a file of the user's after --out, and nothing tying the collection to a server.
        assertTrue("\n  /probe/.venv/bin/by collect-tests --out /home/me/tmp/collected.json\n" in text, text)
    }

    @Test
    fun `everything the collection wrote follows, pytest's report as it wrote it`() {
        val text = render(wrote("clean"))
        assertTrue(Regex("""--- what it wrote ---\ntests/test_calc.by::test_add\ntests/test_calc.by::test_sub\n\n2 tests collected in \d\.\d\ds\n$""").containsMatchIn(text), text)
    }

    @Test
    fun `a conftest that fails to load is told of as pytest and by check wrote it`() {
        val text = render(wrote("broken-conftest"))
        assertTrue("error[invalid-syntax]: Expected a parameter or the end of the parameter list\n --> tests/conftest.by:4:12" in text, text)
        assertTrue("ImportError while loading conftest '/probe/tests/conftest.by'." in text, text)
        assertTrue(text.trimEnd().endsWith("SyntaxError: Expected a parameter or the end of the parameter list"), text)
    }

    @Test
    fun `a test module that failed to import is told of as pytest's errors section and summary`() {
        val text = render(wrote("broken-import"))
        assertTrue("ERROR tests/test_uses.by" in text, text)
        assertTrue(Regex("""2 tests collected, 1 error in \d\.\d\ds$""").containsMatchIn(text.trimEnd()), text)
    }

    @Test
    fun `an output by cut says so, and one it did not cut does not`() {
        val cut = ByReplies.outputProbe("cut").output
        assertTrue(cut.cut)
        assertTrue(Regex("""\n… \d+ bytes cut …\n""").containsMatchIn(cut.output))
        val text = render(ByCollectionOutputAnswer.Wrote(cut))
        assertTrue("--- what it wrote ---\n(by kept the start and the end of what it wrote; a line \"… N bytes cut …\" marks where the rest was)\n" in text, text)
        assertFalse("bytes cut …\" marks" in render(wrote("clean")))
    }

    @Test
    fun `a collection that never started says why, and no command, exit code or start`() {
        val untrusted = ByReplies.outputProbe("untrusted").output
        assertNull(untrusted.command)
        assertNull(untrusted.exitCode)
        val text = render(ByCollectionOutputAnswer.Wrote(untrusted))
        assertEquals("by started no collection of /probe:\n\nthe workspace is not trusted, and collecting its tests would run its code\n", text)
    }

    @Test
    fun `with no collection finished yet it says so, and why there will be none where by reads the text`() {
        val pytest = render(ByCollectionOutputAnswer.NoneYet)
        assertTrue(pytest.startsWith("No collection of this project has finished yet."), pytest)
        assertTrue("Refresh" in pytest, pytest)
        val static = render(ByCollectionOutputAnswer.NoneYet, static = true)
        assertTrue("Collect tests with" in static && "by collects nothing" in static, static)
    }

    @Test
    fun `a by that is not running, did not answer or has no such request is said to be that`() {
        assertEquals("by is not running, so there is no collection to show.", render(ByCollectionOutputAnswer.NotRunning))
        assertTrue("did not answer" in render(ByCollectionOutputAnswer.NotAnswered))
        assertTrue("a newer by does" in render(ByCollectionOutputAnswer.Unsupported))
    }

    @Test
    fun `the command lines are quoted for the shell they are run in`() {
        val command = listOf("/my project/.venv/bin/by", "collect-tests", "--out", "/tmp/x/collected.json", "--until-stdin-closes", "--python", "/it's/.venv")
        assertEquals(
            "'/my project/.venv/bin/by' collect-tests --out /tmp/x/collected.json --until-stdin-closes --python '/it'\"'\"'s/.venv'",
            ByCollectionOutput.quoted(command, windows = false),
        )
        assertEquals(
            """"C:\my project\by.exe" collect-tests --out C:\tmp\collected.json""",
            ByCollectionOutput.quoted(listOf("""C:\my project\by.exe""", "collect-tests", "--out", """C:\tmp\collected.json"""), windows = true),
        )
        assertEquals(
            listOf("/my project/.venv/bin/by", "collect-tests", "--out", "/home/me/tmp/collected.json", "--python", "/it's/.venv"),
            ByCollectionOutput.rerunnable(command, Path.of("/home/me/tmp")),
        )
    }
}
