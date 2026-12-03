package dev.basedpython.pycharm.run.test.report

import com.intellij.diff.contents.DocumentContent
import com.intellij.diff.requests.ContentDiffRequest
import com.intellij.execution.TestStateStorage
import com.intellij.execution.testframework.actions.TestDiffRequestProcessor
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.ListSelection
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.run.model.ByReplies
import dev.basedpython.pycharm.run.test.failure.ByTestFailedLines
import dev.basedpython.pycharm.run.test.report.ByRecordedConsole.Companion.find
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.testFramework.asBasedPythonProject
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import dev.basedpython.pycharm.util.BasedPythonBundle
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration.Companion.minutes
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Accept Actual, as a real `by` (1fe45383e) reported where the right side of each failed `==` is
 * written ([ByReplies.pytestAccept]), through the test configuration's own console: what is offered,
 * what is written, its undo, the platform's own diff, and that nothing is written once the text `by`
 * described is no longer there.
 */
@TestFixtures
class ByAcceptActualTest {

    private val fixture by codeInsightFixture()

    private val run by lazy {
        ByRecordedConsole(fixture, ByReplies.pytestAccept(), TEST_FILE, lastFilePath = "tests/test_edited.py") {
            it.endsWith(".py") || it.endsWith(".by")
        }
    }

    private val project get() = fixture.project

    private val accept get() = ByAcceptActual.getInstance(project)

    @AfterEach
    fun forget() = run.forget()

    /** The probe's files in a project basedpython owns the `.py` of, the recording run through its console, then [body]. */
    private fun recorded(beforeRun: () -> Unit = {}, body: (SMTestProxy) -> Unit) = onEdt(RUN_TIMEOUT) {
        asBasedPythonProject(project) {
            run.addProbe()
            beforeRun()
            val tree = run.run(last = "test_edited")
            body(tree)
        }
    }

    private fun capture(tree: SMTestProxy, name: String): ByTestCapture = checkNotNull(run.reports.of(tree.find(name))) { name }

    /** What accepting [name]'s actual value writes, as the card reads it, once the file's tree has caught up with its edits. */
    private fun target(tree: SMTestProxy, name: String): ByAcceptActual.Target? {
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        return accept.target(capture(tree, name))
    }

    private fun document(path: String = TEST_FILE): Document = checkNotNull(FileDocumentManager.getInstance().getDocument(run.files.getValue(path)))

    private fun line(number: Int, path: String = TEST_FILE): String {
        val document = document(path)
        return document.getText(com.intellij.openapi.util.TextRange(document.getLineStartOffset(number - 1), document.getLineEndOffset(number - 1)))
    }

    @Test
    fun `it is offered where the right side is a string literal holding the expected value`() = recorded { tree ->
        val offered = listOf(
            "test_str", "test_multiline_str", "test_unicode", "test_multiline_right", "test_triple", "test_triple_lines",
            "test_quote", "test_raw", "test_by_str", "test_commented",
        )
        // a number, a dict, a list, an object with no literal, a string beside an int, bytes: not a string literal holding
        // the expected value; a concatenation, an f-string, a name, a .by's triple-quoted string; a helper's 'seven' that
        // an int was compared with, which by sends as its repr; and where by sent no rightRange
        val refused = listOf(
            "test_int", "test_dict", "test_list", "test_object", "test_multiline_dict_right", "test_concatenated", "test_name",
            "test_helper", "test_other_file", "test_walrus", "test_str_vs_int", "test_bytes", "test_fstring", "test_by_triple",
            "test_by_right_written", "test_edited",
        )
        assertEquals(emptyList<String>(), offered.filter { target(tree, it) == null }, "should be offered")
        assertEquals(emptyList<String>(), refused.filter { target(tree, it) != null }, "should not be offered")
        // by's place of each, anchored as its report arrived: its columns are UTF-16 units, a right side on a line of its own
        assertEquals("\"é😀y\"", checkNotNull(target(tree, "test_unicode")).literal.text)
        assertEquals("\"abc\"", checkNotNull(target(tree, "test_multiline_right")).literal.text)
        assertEquals("\"\"\"one\n2\"\"\"", checkNotNull(target(tree, "test_triple")).literal.text)
        assertEquals("\"seven\"", capture(tree, "test_helper").expected?.text)
        assertEquals("expected", capture(tree, "test_name").expected?.text)
        assertNull(capture(tree, "test_other_file").expected)
    }

    @Test
    fun `accepting writes the actual value into the literal in its own quotes, as one command undo takes back`() = recorded { tree ->
        fixture.openFileInEditor(run.testFile)
        val editor = FileEditorManager.getInstance(project).getSelectedEditor(run.testFile)
        val undo = UndoManager.getInstance(project)
        val written = mapOf(
            "test_str" to (18 to "    assert \"abc\" + \"d\" == \"abcd\""),
            "test_multiline_str" to (22 to "    assert \"one\\ntwo\\nthree\" == \"one\\ntwo\\nthree\""),
            "test_unicode" to (38 to "    assert \"é😀\" + \"x\" == \"é😀x\""),
            "test_multiline_right" to (43 to "        \"abcd\""),
            "test_quote" to (65 to "    assert 'say \"hi\"\\\\' == 'say \"hi\"\\\\'"),
            "test_raw" to (69 to "    assert \"a\\\\d\" == r\"a\\d\""),
        )
        for ((test, expected) in written) {
            val (number, text) = expected
            val before = document().text
            assertTrue(accept.accept(capture(tree, test)), test)
            assertEquals(text, line(number), test)
            assertTrue(undo.getUndoActionNameAndDescription(editor).first.endsWith(BasedPythonBundle.message("acceptActual.command")), test)
            undo.undo(editor)
            assertEquals(before, document().text, "$test: undone")
            // and again, now that undo put the expected value back
            assertTrue(accept.accept(capture(tree, test)), "$test: again")
            assertEquals(text, line(number), "$test: again")
            // once written, it is not offered again: the literal holds the actual value
            assertNull(accept.target(capture(tree, test)), "$test: written")
        }
        // a triple-quoted string keeps its line breaks, and a .by's literal is written as a .py's is
        assertTrue(accept.accept(capture(tree, "test_triple")))
        assertEquals(listOf("    assert \"one\\ntwo\" == \"\"\"one", "two\"\"\""), listOf(line(55), line(56)))
        assertTrue(accept.accept(capture(tree, "test_by_str")))
        assertEquals("    assert word == \"ab\"", line(6, "tests/test_by.by"))
    }

    @Test
    fun `an edit made after the run moves the place, and one of its text takes the offer away`() = recorded { tree ->
        val document = document()
        // two lines above: the place moves with them
        WriteCommandAction.runWriteCommandAction(project) { document.insertString(0, "# one\n# two\n") }
        assertTrue(accept.accept(capture(tree, "test_str")))
        assertEquals("    assert \"abc\" + \"d\" == \"abcd\"", line(20))
        // the expected value edited: nothing is offered, and nothing written
        val at = document.text.indexOf("\"one\\n2\\nthree\"")
        WriteCommandAction.runWriteCommandAction(project) { document.replaceString(at + 6, at + 7, "3") }
        assertNull(target(tree, "test_multiline_str"))
        val edited = document.text
        assertFalse(accept.accept(capture(tree, "test_multiline_str")))
        assertEquals(edited, document.text)
        // edited, then put back as it was: what by described is there again
        WriteCommandAction.runWriteCommandAction(project) { document.replaceString(at + 6, at + 7, "2") }
        assertNotNull(target(tree, "test_multiline_str"))
        // the assertion deleted: its marker goes with it
        val start = document.getLineStartOffset(39)
        WriteCommandAction.runWriteCommandAction(project) { document.deleteString(start, document.getLineEndOffset(39)) }
        assertNull(target(tree, "test_unicode"))
    }

    @Test
    fun `a file with unsaved changes as the report arrives is offered nothing, even once saved`() = recorded(
        beforeRun = {
            val document = document()
            WriteCommandAction.runWriteCommandAction(project) { document.insertString(document.textLength, "# unsaved\n") }
            assertTrue(FileDocumentManager.getInstance().isDocumentUnsaved(document))
        },
    ) { tree ->
        assertNull(capture(tree, "test_str").expected)
        FileDocumentManager.getInstance().saveAllDocuments()
        assertNull(target(tree, "test_str"))
        assertFalse(accept.accept(capture(tree, "test_str")))
        // a file the run did not see changed is offered as ever
        assertNotNull(target(tree, "test_by_str"))
    }

    @Test
    fun `the platform's diff makes the expected side the test's, where it is offered`() = recorded { tree ->
        fun request(name: String): ContentDiffRequest {
            val link = tree.find(name).diffViewerProviders.single()
            val producer = TestDiffRequestProcessor.createRequestChain(project, ListSelection.createSingleton(link)).requests.single()
            return runBlocking { coroutineToIndicator { producer.process(UserDataHolderBase(), it) } } as ContentDiffRequest
        }

        // the expected side's text is the literal's, from when a viewer shows it
        fun shown(name: String): DocumentContent = (request(name).contents[0] as DocumentContent).also { it.onAssigned(true) }

        val str = request("test_str")
        val expected = str.contents[0] as DocumentContent
        assertEquals("abcd", (str.contents[1] as DocumentContent).document.text)
        expected.onAssigned(true)
        try {
            assertEquals("xyz", expected.document.text)
            assertTrue(expected.document.isWritable)
            // an edit of the expected side is written into the test, each in turn
            WriteCommandAction.runWriteCommandAction(project) { expected.document.setText("abcd") }
            assertEquals("    assert \"abc\" + \"d\" == \"abcd\"", line(18))
            WriteCommandAction.runWriteCommandAction(project) { expected.document.insertString(4, "\"!") }
            assertEquals("    assert \"abc\" + \"d\" == \"abcd\\\"!\"", line(18))
        } finally {
            expected.onAssigned(false)
        }
        // the escapes of the literal are not its value: the diff shows the value
        val multiline = shown("test_multiline_str")
        assertEquals("one\n2\nthree", multiline.document.text)
        multiline.onAssigned(false)
        // where it is not offered, the expected side is the run's text, which no edit reaches the test from
        val int = shown("test_int")
        assertEquals("4", int.document.text)
        assertFalse(int.document.isWritable)
        int.onAssigned(false)
    }

    @Test
    fun `lines an accept moves are where the card and the failed-line marks look`() = recorded { tree ->
        val storage = TestStateStorage.getInstance(project)
        val quoteKey = ByTestKeys.of(project, run.testFile, "test_quote")
        assertEquals(65, storage.getState(quoteKey)?.failedLine)
        // a triple-quoted expected value of one line break, an actual value of two
        assertTrue(accept.accept(capture(tree, "test_triple_lines")))
        assertEquals(listOf("    assert \"one\\ntwo\\nthree\" == \"\"\"one", "two", "three\"\"\""), (60..62).map { line(it) })
        val quote = tree.find("test_quote")
        val card = checkNotNull(ByTestCardModel.of(quote, capture(tree, "test_quote"), accept) { run.files[it] })
        assertEquals(66, card.failing?.line)
        assertEquals("    assert 'say \"hi\"\\\\' == 'say'", card.failing?.source)
        // the platform's record of it, for a file no editor shows, written back where the mark now is
        runBlocking { ByTestFailedLines.getInstance(project).awaitWrites() }
        assertEquals(66, storage.getState(quoteKey)?.failedLine)
        // and a test above it is where it was
        assertEquals(18, checkNotNull(ByTestCardModel.of(tree.find("test_str"), capture(tree, "test_str"), accept) { run.files[it] }).failing?.line)
        // the accept undone, the card's lines are back where they were
        fixture.openFileInEditor(run.testFile)
        UndoManager.getInstance(project).undo(FileEditorManager.getInstance(project).getSelectedEditor(run.testFile))
        assertEquals(listOf("    assert \"one\\ntwo\\nthree\" == \"\"\"one", "two\"\"\""), (60..61).map { line(it) })
        assertEquals(65, checkNotNull(ByTestCardModel.of(quote, capture(tree, "test_quote"), accept) { run.files[it] }).failing?.line)
    }

    @Test
    fun `the card offers it, and draws itself again once it is accepted`() = recorded { tree ->
        val panel = checkNotNull((run.console as ByTestConsoleView).reportPanel)
        val test = tree.find("test_str")
        val model = { checkNotNull(ByTestCardModel.of(test, capture(tree, "test_str"), accept) { run.files[it] }) }
        assertTrue(model().acceptable)
        assertFalse(model().accepted)
        assertFalse(checkNotNull(ByTestCardModel.of(tree.find("test_int"), capture(tree, "test_int"), accept) { run.files[it] }).acceptable)
        run.console.resultsViewer.selectAndNotify(test)
        PlatformTestUtil.waitWithEventsDispatching("the card should be shown", { panel.showsCard }, 10)
        panel.acceptActual(capture(tree, "test_str"))
        assertEquals("    assert \"abc\" + \"d\" == \"abcd\"", line(18))
        assertFalse(model().acceptable)
        assertTrue(model().accepted)
    }

    private companion object {
        const val TEST_FILE = "tests/test_accept.py"

        /** A run of 25 tests through the console, the platform keeping each one's result, on a cold JVM. */
        val RUN_TIMEOUT = 2.minutes
    }
}
