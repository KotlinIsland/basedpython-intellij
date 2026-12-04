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
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.util.LineSeparator
import dev.basedpython.pycharm.run.model.ByReplies
import dev.basedpython.pycharm.run.test.failure.ByTestFailedLines
import dev.basedpython.pycharm.run.test.report.ByRecordedConsole.Companion.drawnLabels
import dev.basedpython.pycharm.run.test.report.ByRecordedConsole.Companion.drawnLinks
import dev.basedpython.pycharm.run.test.report.ByRecordedConsole.Companion.drawnTexts
import dev.basedpython.pycharm.run.test.report.ByRecordedConsole.Companion.find
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.testFramework.asBasedPythonProject
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import dev.basedpython.pycharm.util.BasedPythonBundle
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration.Companion.minutes
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Accept Actual, as a real `by` (dcd3b1fc4) reported where the right side of each failed `==` is
 * written, whether it is a literal, in a loop and in the test's own function, the actual value as a
 * literal, and both sides as their very characters ([ByReplies.pytestAccept]), through the test
 * configuration's own console: what is offered from those alone, what is written, its undo, the file's
 * charset, the values other tests and other passes of a loop reach the same `==` with, the helper the
 * card names, the platform's own diff, and that nothing is written once the text `by` described is no
 * longer there.
 */
@TestFixtures
class ByAcceptActualTest {

    private val fixture by codeInsightFixture()

    private val run by lazy {
        ByRecordedConsole(
            fixture,
            ByReplies.pytestAccept(),
            TEST_FILE,
            lastFilePath = VALUES,
            sources = { it.endsWith(".py") || it.endsWith(".by") },
            charsets = mapOf(LATIN_1 to Charsets.ISO_8859_1),
        )
    }

    private val project get() = fixture.project

    private val accept get() = ByAcceptActual.getInstance(project)

    @AfterEach
    fun forget() = run.forget()

    /**
     * The probe's files in a project basedpython owns the `.py` of, the recording run through its console, each line
     * changed by [edit] first, then [body].
     */
    private fun recorded(
        beforeRun: () -> Unit = {},
        fromProcess: Boolean = false,
        edit: (String) -> String = { it },
        body: (SMTestProxy) -> Unit,
    ) = onEdt(RUN_TIMEOUT) {
        asBasedPythonProject(project) {
            run.addProbe()
            beforeRun()
            val tree = run.run(last = LAST_TEST, fromProcess = fromProcess, edit = edit)
            body(tree)
        }
    }

    private fun capture(tree: SMTestProxy, name: String): ByTestCapture = checkNotNull(run.reports.of(tree.find(name))) { name }

    /** What accepting [name]'s actual value writes, as the card reads it, once the file's tree has caught up with its edits. */
    private fun target(tree: SMTestProxy, name: String): ByAcceptActual.Target? {
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        return accept.target(capture(tree, name))
    }

    private fun card(tree: SMTestProxy, name: String): ByTestCardModel =
        checkNotNull(ByTestCardModel.of(tree.find(name), capture(tree, name), accept) { run.files[it] }) { name }

    private fun document(path: String = TEST_FILE): Document = checkNotNull(FileDocumentManager.getInstance().getDocument(run.files.getValue(path)))

    private fun line(number: Int, path: String = TEST_FILE): String {
        val document = document(path)
        return document.getText(TextRange(document.getLineStartOffset(number - 1), document.getLineEndOffset(number - 1)))
    }

    @Test
    fun `it is offered from by's rightRange, its literal and actualLiteral alone`() = recorded { tree ->
        // a string over a plain string literal: written into the literal, a character python's repr escapes too
        val intoLiteral = listOf(
            "test_str", "test_multiline_str", "test_unicode", "test_multiline_right", "test_triple", "test_triple_lines",
            "test_quote", "test_raw", "test_by_str", "test_by_qualified_left", "test_commented", "test_latin1",
            "test_str_escapes", "test_astral", "test_control", "test_carriage_return",
        )
        // anything else: actualLiteral over the right side, a string over a concatenation, an int, a helper's literal, and
        // a str of the two halves of a surrogate pair, which no string here is of
        val overRange = listOf(
            "test_int", "test_dict", "test_list", "test_multiline_dict_right", "test_concatenated", "test_helper",
            "test_str_vs_int", "test_bytes", "test_by_int", "test_int_value", "test_float", "test_negative_zero", "test_bool",
            "test_none", "test_bytes_value", "test_tuple", "test_list_value", "test_dict_value", "test_set", "test_nested",
            "test_multiline_dict", "test_chain_last", "test_loop_else", "test_surrogate_pair", "test_nested_function",
            "test_class_in_test", "test_decorated", "test_by_trailing_lambda", "test_by_once_block", "test_by_helper",
            "test_by_init", "test_by_private", "test_by_extension", "test_by_once_in_helper", "test_by_property_get",
            "test_by_decorated",
        )
        // no actualLiteral (an object, an empty set, a frozenset, a nan); a right side that is no literal (a name, a call,
        // an f-string, a .by's call whose enum the transpile qualified, a chain's middle pair, which by says nothing of);
        // no rightRange (a helper of another module, a walrus, a .by's triple-quoted string and its ?? the transpile
        // wrote, a file the test changed); a € the latin-1 file cannot hold; and those other values reach, other cases,
        // subtests, tests (two of a .by's decorator def, checked) and passes of a loop
        val refused = listOf(
            "test_object", "test_empty_set", "test_frozenset", "test_nan", "test_name", "test_name_right", "test_call_right",
            "test_fstring", "test_by_qualified", "test_chain_middle", "test_other_file", "test_walrus", "test_by_triple",
            "test_by_right_written", "test_edited", "test_euro", "test_double[2]", "(i=1)", "test_square_three", "test_square_five",
            "test_loop", "test_while", "test_function_in_loop", "test_by_decorator_def", "test_by_decorator_parens",
        )
        assertEquals(emptyList<String>(), intoLiteral.filter { target(tree, it)?.literal == null }, "should be written into the literal")
        assertEquals(emptyList<String>(), overRange.filter { target(tree, it).let { it == null || it.literal != null } }, "should be written over")
        assertEquals(emptyList<String>(), refused.filter { target(tree, it) != null }, "should not be offered")
        // the string is actualLiteral's, read as python's repr writes it, the half of a surrogate pair too
        assertEquals("say \"hi\"\\", checkNotNull(target(tree, "test_quote")).string)
        val escapes = checkNotNull(target(tree, "test_str_escapes"))
        assertEquals("'tab\\there\\x00\\u200b\\udc80'", escapes.actualLiteral)
        assertEquals("tab\there\u0000\u200b\udc80", escapes.string)
        // written through the literal's own escapes: the nul and the half of a pair, which no file holds as themselves, escaped
        assertEquals("\"tab\there\\x00\u200b\\udc80\"", escapes.text)
        // the two halves of a pair: what the IDE reads of the str is the character they make, which python's str is not
        assertEquals("'\\ud83d\\ude00'", checkNotNull(target(tree, "test_surrogate_pair")).text)
        // by's place of each, anchored as its report arrived: its columns are UTF-16 units, a right side on a line of its own
        assertEquals("\"é😀y\"", checkNotNull(target(tree, "test_unicode")).literal?.text)
        assertEquals("\"abc\"", checkNotNull(target(tree, "test_multiline_right")).literal?.text)
        assertEquals("\"\"\"one\n2\"\"\"", checkNotNull(target(tree, "test_triple")).literal?.text)
        assertEquals("expected", capture(tree, "test_name").expected?.text)
        assertNull(capture(tree, "test_other_file").expected)
    }

    @Test
    fun `accepting writes the string into its literal, and any other value as by wrote it, as one command undo takes back`() = recorded { tree ->
        val written = mapOf(
            TEST_FILE to listOf(
                "test_str" to (18 to "    assert \"abc\" + \"d\" == \"abcd\""),
                "test_multiline_str" to (22 to "    assert \"one\\ntwo\\nthree\" == \"one\\ntwo\\nthree\""),
                "test_unicode" to (38 to "    assert \"é😀\" + \"x\" == \"é😀x\""),
                "test_multiline_right" to (43 to "        \"abcd\""),
                "test_quote" to (65 to "    assert 'say \"hi\"\\\\' == 'say \"hi\"\\\\'"),
                "test_raw" to (69 to "    assert \"a\\\\d\" == r\"a\\d\""),
                "test_int" to (14 to "    assert total == 3"),
                "test_dict" to (26 to "    assert {\"a\": 1, \"b\": [1, 2, 3]} == {'a': 1, 'b': [1, 2, 3]}"),
                "test_list" to (30 to "    assert [1, 2, 3] == [1, 2, 3]"),
                // the dict's four lines become one
                "test_multiline_dict_right" to (48 to "    assert {\"a\": 1, \"b\": 2} == {'a': 1, 'b': 2}"),
                "test_concatenated" to (73 to "    assert \"abc\" == 'abc'"),
                "test_helper" to (9 to "    assert value == 2"),
                "test_str_vs_int" to (94 to "    assert \"9\" == '9'"),
                "test_bytes" to (98 to "    assert b\"a\" == b'a'"),
            ),
            VALUES to listOf(
                "test_int_value" to (5 to "    assert 1 + 1 == 2"),
                "test_float" to (9 to "    assert 0.1 + 0.2 == 0.30000000000000004"),
                "test_negative_zero" to (13 to "    assert -0.0 * 1 == -0.0"),
                "test_bool" to (18 to "    assert flag == False"),
                "test_none" to (22 to "    assert {}.get(\"a\") == None"),
                "test_bytes_value" to (26 to "    assert b\"ab\" + b\"\\x00\" == b'ab\\x00'"),
                "test_tuple" to (30 to "    assert (1, \"a\") + (2.5,) == (1, 'a', 2.5)"),
                "test_list_value" to (34 to "    assert [1, [2, 3]] + [None] == [1, [2, 3], None]"),
                "test_dict_value" to (38 to "    assert dict(a=1, b=[1, 2]) == {'a': 1, 'b': [1, 2]}"),
                "test_set" to (42 to "    assert {1, 2} | {3} == {1, 2, 3}"),
                "test_nested" to (46 to "    assert {\"k\": [(1, 2.5, None), {True, b\"x\"}], \"s\": \"é\\n\"} == {'k': [(1, 2.5, None), {b'x', True}], 's': 'é\\n'}"),
                // into its literal: its tab and zero-width space as themselves, its nul and half a surrogate pair escaped
                "test_str_escapes" to (50 to "    assert \"tab\\there\\x00\u200b\" + \"\\udc80\" == \"tab\there\\x00\u200b\\udc80\""),
                "test_multiline_dict" to (55 to "    assert actual == {'alpha': 1, 'beta': [1, 2, 3], 'gamma': {'delta': 'epsilon'}, 'zeta': (1, 2)}"),
                "test_chain_last" to (76 to "    assert 1 == 1 == 1"),
                // a loop's else runs once
                "test_loop_else" to (138 to "        assert 2 * 2 == 4"),
                "test_astral" to (142 to "    assert \"a\" + \"😀\" == \"a😀\""),
                // the halves as python's repr writes them, as no string here holds them apart from the character they make
                "test_surrogate_pair" to (146 to "    assert \"\\ud83d\" + \"\\ude00\" == '\\ud83d\\ude00'"),
                "test_control" to (150 to "    assert \"\\x1b[1m\" + \"bold\" == \"\\x1b[1mbold\""),
                // in a function defined in the test
                "test_nested_function" to (160 to "        assert value == 4"),
            ),
            "tests/test_by.by" to listOf(
                "test_by_str" to (6 to "    assert word == \"ab\""),
                "test_by_int" to (23 to "    assert total == 2"),
                "test_by_qualified_left" to (39 to "    assert name_of(Red) == \"Red\""),
                // in a trailing lambda's block, in the .by as written
                "test_by_trailing_lambda" to (52 to "        assert 2 * 2 == 4"),
            ),
            LATIN_1 to listOf("test_latin1" to (9 to "    assert \"\\xe8\" == \"è\"")),
        )
        val undo = UndoManager.getInstance(project)
        for ((path, tests) in written) {
            fixture.openFileInEditor(run.files.getValue(path))
            val editor = FileEditorManager.getInstance(project).getSelectedEditor(run.files.getValue(path))
            for ((test, expected) in tests) {
                val (number, text) = expected
                val before = document(path).text
                assertTrue(accept.accept(capture(tree, test)), test)
                assertEquals(text, line(number, path), test)
                assertTrue(undo.getUndoActionNameAndDescription(editor).first.endsWith(BasedPythonBundle.message("acceptActual.command")), test)
                undo.undo(editor)
                assertEquals(before, document(path).text, "$test: undone")
                // and again, now that undo put the expected value back
                assertTrue(accept.accept(capture(tree, test)), "$test: again")
                assertEquals(text, line(number, path), "$test: again")
                // once written, it is not offered again: the range holds the actual value
                assertNull(target(tree, test), "$test: written")
                // undone, so the lines of the next are the run's
                undo.undo(editor)
                assertEquals(before, document(path).text, "$test: undone again")
            }
        }
        // a triple-quoted string keeps its line breaks
        assertTrue(accept.accept(capture(tree, "test_triple")))
        assertEquals(listOf("    assert \"one\\ntwo\" == \"\"\"one", "two\"\"\""), listOf(line(55), line(56)))
        // and a carriage return is escaped there too, which python would read as a line break and no document holds
        assertTrue(accept.accept(capture(tree, "test_carriage_return")))
        assertEquals(listOf("    assert \"one\\r\\ntwo\" == \"\"\"one\\r", "two\"\"\""), listOf(line(154, VALUES), line(155, VALUES)))
    }

    @Test
    fun `nothing is written that the file's charset, as its coding cookie says, cannot hold`() = recorded { tree ->
        val file = run.files.getValue(LATIN_1)
        assertEquals(Charsets.ISO_8859_1, file.charset)
        // a € is no latin-1 character, and python's repr writes it as itself
        assertNull(target(tree, "test_euro"))
        assertFalse(accept.accept(capture(tree, "test_euro")))
        assertEquals("    assert \"\\u20ac\" == \"e\"", line(5, LATIN_1))
        // an è is, and is saved as latin-1
        assertTrue(accept.accept(capture(tree, "test_latin1")))
        FileDocumentManager.getInstance().saveDocument(document(LATIN_1))
        val saved = file.contentsToByteArray()
        val last = "    assert \"\\xe8\" == \"è\"\n".toByteArray(Charsets.ISO_8859_1)
        assertArrayEquals(last, saved.copyOfRange(saved.size - last.size, saved.size))
    }

    @Test
    fun `an assertion other values reach is not offered, and one in a helper says so`() = recorded { tree ->
        // each case of a parametrized test runs it, a subtest's test may with each subtest, two tests failed square()'s, two
        // a .by decorator def's (checked, bare and called),
        // and each pass of a loop runs it, of a for, of a while and of a function defined in a for's body, as by says
        val refusals = mapOf(
            "test_double[2]" to ByAcceptActual.Refusal.PARAMETRIZED,
            "(i=1)" to ByAcceptActual.Refusal.SUBTEST,
            "test_square_three" to ByAcceptActual.Refusal.SHARED,
            "test_square_five" to ByAcceptActual.Refusal.SHARED,
            "test_by_decorator_def" to ByAcceptActual.Refusal.SHARED,
            "test_by_decorator_parens" to ByAcceptActual.Refusal.SHARED,
            "test_loop" to ByAcceptActual.Refusal.REPEATED,
            "test_while" to ByAcceptActual.Refusal.REPEATED,
            "test_function_in_loop" to ByAcceptActual.Refusal.REPEATED,
        )
        for ((test, refusal) in refusals) {
            assertNull(target(tree, test), test)
            assertFalse(accept.accept(capture(tree, test)), test)
            assertEquals(refusal, accept.refusal(capture(tree, test)), test)
            val card = card(tree, test)
            assertFalse(card.acceptable, test)
            assertEquals(refusal, card.acceptRefusal, test)
        }
        assertEquals("    assert n * 2 == 2", line(81, VALUES))
        assertEquals("        assert n * n == 1", line(86, VALUES))
        assertEquals("Accept Actual is not offered: each pass of the loop runs this assertion", ByAcceptActual.Refusal.REPEATED.text)
        // nothing refused where it is offered, a loop's else among it, which runs once, or where by said too little to offer it
        for (test in listOf("test_str", "test_loop_else", "test_object", "test_name", "test_chain_middle")) assertNull(accept.refusal(capture(tree, test)), test)
        // a helper beside the test, as by says (inTest false): offered, and the card names it, by the deepest frame, as
        // other tests may run it; of a .by too; and the decorated def of a test whose decorator sets no __wrapped__, which
        // pytest does not run as the test, as by says
        val helpers = mapOf("test_helper" to "check", "test_by_helper" to "by_check", "test_decorated" to "test_decorated")
        for ((test, helper) in helpers) {
            assertEquals(helper, checkNotNull(target(tree, test)).helper, test)
            assertEquals("$helper()", card(tree, test).acceptHelper, test)
        }
        // the decorated def is the one the test is named by, and pytest runs the decorator's run() in its place, the frame
        // marked test; a helper's test is run as the def it is named by, which called the helper
        assertEquals(mapOf("test_helper" to null, "test_by_helper" to null, "test_decorated" to "run()"), helpers.keys.associateWith { card(tree, it).acceptWrapper })
        // a .by's helpers the transpiler renamed or wrote as blocks, named as the .by names them, where python's are
        // __init__, __check, _by_ext__int__must_be_seven, _trailing_lambda_2 and level; and a .by's decorated def
        val byHelpers = mapOf(
            "test_by_init" to "init()", "test_by_private" to "check()", "test_by_extension" to "must_be_seven()",
            "test_by_once_in_helper" to "run_once block in by_check_once()", "test_by_property_get" to "level block",
            "test_by_decorated" to "test_by_decorated()",
        )
        assertEquals(byHelpers, byHelpers.keys.associateWith { card(tree, it).acceptHelper })
        assertEquals(
            listOf("__init__", "__check", "_by_ext__int__must_be_seven", "_trailing_lambda_2", "level"),
            listOf("test_by_init", "test_by_private", "test_by_extension", "test_by_once_in_helper", "test_by_property_get").map { checkNotNull(target(tree, it)).helper },
        )
        assertEquals("run_wrapped()", card(tree, "test_by_decorated").acceptWrapper)
        // the test's own assertion, in a loop's else, in a function and a class's method defined in the test, and in a
        // .by trailing lambda's block, once or not, which the transpile writes as a function of its own: no word of it
        val own = listOf("test_loop_else", "test_str", "test_nested_function", "test_class_in_test", "test_by_trailing_lambda", "test_by_once_block")
        for (test in own) {
            assertNotNull(target(tree, test), test)
            assertNull(card(tree, test).acceptHelper, test)
        }
    }

    @Test
    fun `a right side whose test's own function by could not tell is not offered`() = recorded(
        // as a by that sends no inTest
        edit = { it.replace(IN_TEST, "") },
    ) { tree ->
        assertTrue(run.recording.output("/probe").contains("\"inTest\":true"))
        for (test in listOf("test_str", "test_helper", "test_nested_function", "test_by_trailing_lambda", "test_int_value")) {
            assertNull(capture(tree, test).report?.exception?.comparison?.rightRange?.inTest, test)
            assertNull(target(tree, test), test)
            assertFalse(accept.accept(capture(tree, test)), test)
            assertNull(accept.refusal(capture(tree, test)), test)
            assertFalse(card(tree, test).acceptable, test)
        }
        assertEquals("    assert \"abc\" + \"d\" == \"xyz\"", line(18))
    }

    @Test
    fun `the card names a helper by says the assertion is in, and nothing of the test's own functions`() = recorded { tree ->
        val panel = checkNotNull((run.console as ByTestConsoleView).reportPanel)
        for ((test, helper) in listOf("test_helper" to "check", "test_by_helper" to "by_check")) {
            run.select(tree.find(test)) { panel.shownText?.startsWith("Failed: $test") == true }
            val said = BasedPythonBundle.message("card.acceptActual.helper", "$helper()")
            PlatformTestUtil.waitWithEventsDispatching("the card should say $said", { said in panel.drawnTexts() }, 10)
        }
        assertEquals("This assertion is in check(), which other tests may run with other values", BasedPythonBundle.message("card.acceptActual.helper", "check()"))
        // the decorated def, which pytest does not run as the test: where the assertion is, and the function pytest runs, as the frames say
        run.select(tree.find("test_decorated")) { panel.shownText?.startsWith("Failed: test_decorated") == true }
        val wrapped = "This assertion is in test_decorated(), not in run(), the function pytest runs as the test"
        PlatformTestUtil.waitWithEventsDispatching("the card should say $wrapped", { wrapped in panel.drawnTexts() }, 10)
        assertTrue(panel.drawnTexts().none { "other tests may run" in it }, panel.drawnTexts().toString())
        for (test in listOf("test_nested_function", "test_class_in_test", "test_by_trailing_lambda", "test_by_once_block")) {
            run.select(tree.find(test)) { panel.shownText?.startsWith("Failed: $test") == true }
            PlatformTestUtil.waitWithEventsDispatching("$test's card should offer Accept Actual", { card(tree, test).acceptable }, 10)
            val drawn = panel.drawnTexts()
            assertTrue(drawn.none { it.startsWith("This assertion is in") || it.startsWith("Accept Actual is not offered") }, "$test: $drawn")
        }
    }

    /**
     * The card names each function of a `.by` the transpiler wrote or renamed as the `.by` does, from what `by`
     * says it stands for: a renamed function by the name the `.by` gave it, `init`, `check` of a `private def`
     * and an extension's `must_be_seven`, a block as the block of its call or construct in the function around
     * it, and the transpiler's own helper under python's name, marked as such; in Where, in the helper's note,
     * and in a skip's link. Nothing transpiler-written is shown where `by` gave the `.by`'s name.
     */
    @Test
    fun `the card names a by module's functions as the by does`() = recorded { tree ->
        fun where(test: String) = card(tree, test).frames.map { it.function }
        assertEquals(
            mapOf(
                "test_by_trailing_lambda" to listOf("test_by_trailing_lambda", "run", "run block in test_by_trailing_lambda()"),
                "test_by_once_block" to listOf("test_by_once_block", "run_once", "run_once block in test_by_once_block()"),
                "test_by_init" to listOf("test_by_init", "init"),
                "test_by_private" to listOf("test_by_private", "open", "check"),
                "test_by_extension" to listOf("test_by_extension", "must_be_seven"),
                "test_by_once_in_helper" to listOf("test_by_once_in_helper", "by_check_once", "run_once", "run_once block in by_check_once()"),
                "test_by_property_get" to listOf("test_by_property_get", "level block"),
                "test_by_decorator_parens" to listOf("test_by_decorator_parens", "inner", "checked"),
                "test_by_decorated" to listOf("run_wrapped", "test_by_decorated"),
            ),
            listOf(
                "test_by_trailing_lambda", "test_by_once_block", "test_by_init", "test_by_private", "test_by_extension", "test_by_once_in_helper",
                "test_by_property_get", "test_by_decorator_parens", "test_by_decorated",
            ).associateWith(::where),
        )
        // the function a decorator def hands back is the transpiler's own, which the .by names nothing of
        assertEquals(listOf(false, true, false), card(tree, "test_by_decorator_parens").frames.map { it.helper })
        val parens = card(tree, "test_by_decorator_parens").text()
        assertTrue(parens.contains(" in inner (transpiler helper)\n"), parens)
        // a skip raised in a trailing lambda's block: where it came from, the frame it was raised from, once, as the .by names it
        val skipped = card(tree, "test_by_skip_in_block")
        assertEquals("run block in test_by_skip_in_block()" to 134, skipped.skippedAt?.let { it.function to it.line })
        assertNull(skipped.skipRaisedAt)
        val panel = checkNotNull((run.console as ByTestConsoleView).reportPanel)
        run.select(tree.find("test_by_skip_in_block")) { panel.shownText?.startsWith("Skipped: test_by_skip_in_block") == true }
        assertEquals(listOf("run block in test_by_skip_in_block()"), panel.drawnLinks())
        // drawn: Where's links and the helper chip, and each note, none of python's names among them; checked()'s
        // assertion two tests failed, refused as square()'s is
        run.select(tree.find("test_by_decorator_parens")) { panel.shownText?.startsWith("Failed: test_by_decorator_parens") == true }
        PlatformTestUtil.waitWithEventsDispatching("the card should refuse it", { ByAcceptActual.Refusal.SHARED.text in panel.drawnTexts() }, 10)
        assertTrue(panel.drawnLinks().containsAll(listOf("test_by_decorator_parens", "inner", "checked")), panel.drawnLinks().toString())
        assertTrue(panel.drawnLabels().contains("transpiler helper"), panel.drawnLabels().toString())
        for ((test, said) in listOf(
            "test_by_once_in_helper" to "This assertion is in run_once block in by_check_once(), which other tests may run with other values",
            "test_by_extension" to "This assertion is in must_be_seven(), which other tests may run with other values",
            "test_by_decorated" to "This assertion is in test_by_decorated(), not in run_wrapped(), the function pytest runs as the test",
        )) {
            run.select(tree.find(test)) { panel.shownText?.startsWith("Failed: $test") == true }
            PlatformTestUtil.waitWithEventsDispatching("the card should say $said", { said in panel.drawnTexts() }, 10)
            val links = panel.drawnLinks()
            assertTrue(links.none { it.startsWith("_") }, "$test: $links")
        }
    }

    /**
     * When the card names the function pytest runs in place of the def a helper's assertion is in: where that
     * def is the one the test is named by, `test_x` of `test_x[1]` too, and the frame marked `test` is another,
     * as a decorator's `run`. A helper a decorated test calls is still a helper, and so is a function of the
     * test's own name that a test method of that name calls, which pytest runs as the test.
     */
    @Test
    fun `the function pytest runs in place of the decorated def is named only where the assertion is in that def`() {
        fun frame(function: String, test: Boolean = false) =
            ByTestReport.Frame("tests/test_x.py", 1, function, library = false, test = test, args = emptyMap(), locals = emptyMap())
        fun report(vararg frames: ByTestReport.Frame) = ByTestReport(
            outcome = ByTestReport.Outcome.FAILED, phase = "call", durationMs = null, params = emptyList(), paramReprs = emptyMap(),
            exception = null, causes = emptyList(), frames = frames.toList(), log = emptyList(), warnings = emptyList(),
        )
        assertEquals("run", ByTestCardModel.wrapper(report(frame("run", test = true), frame("test_x")), "test_x", "test_x")?.function)
        assertEquals("run", ByTestCardModel.wrapper(report(frame("run", test = true), frame("test_x")), "test_x[1]", "test_x")?.function)
        assertNull(ByTestCardModel.wrapper(report(frame("run", test = true), frame("test_x"), frame("check")), "test_x", "check"))
        assertNull(ByTestCardModel.wrapper(report(frame("test_x", test = true), frame("test_x")), "test_x", "test_x"))
        assertNull(ByTestCardModel.wrapper(report(frame("test_x", test = true), frame("check")), "test_x", "check"))
        // no frame marked test, as of a by that marks none
        assertNull(ByTestCardModel.wrapper(report(frame("run"), frame("test_x")), "test_x", "test_x"))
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
        // an int's right side edited
        val int = document.text.indexOf("total == 4") + "total == ".length
        WriteCommandAction.runWriteCommandAction(project) { document.replaceString(int, int + 1, "5") }
        assertNull(target(tree, "test_int"))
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
        assertNull(target(tree, "test_int"))
        // a file the run did not see changed is offered as ever
        assertNotNull(target(tree, "test_by_str"))
        assertNotNull(target(tree, "test_int_value"))
    }

    @Test
    fun `the platform's diff makes the expected side the test's for a string, and leaves any other value's read-only`() = recorded { tree ->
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
            // a character no file holds as itself is written as its escape
            WriteCommandAction.runWriteCommandAction(project) { expected.document.insertString(0, "\u0000") }
            assertEquals("    assert \"abc\" + \"d\" == \"\\x00abcd\\\"!\"", line(18))
        } finally {
            expected.onAssigned(false)
        }
        // the escapes of the literal are not its value: the diff shows the value
        val multiline = shown("test_multiline_str")
        assertEquals("one\n2\nthree", multiline.document.text)
        multiline.onAssigned(false)
        // a string of control characters and half a surrogate pair, each as itself on both sides, by's text being the
        // string's very characters: editable, and the actual side applied is written into the literal through its escapes
        for ((name, at) in listOf("test_str_escapes" to 50, "test_control" to 150)) {
            val written = checkNotNull(target(tree, name)).text
            val diff = request(name)
            val actual = (diff.contents[1] as DocumentContent).document.text
            assertEquals(checkNotNull(capture(tree, name).report?.exception?.comparison).left, actual, name)
            val side = (diff.contents[0] as DocumentContent).also { it.onAssigned(true) }
            try {
                assertTrue(side.document.isWritable, name)
                WriteCommandAction.runWriteCommandAction(project) { side.document.setText(actual) }
            } finally {
                side.onAssigned(false)
            }
            assertEquals(written, line(at, VALUES).substringAfter(" == "), name)
        }
        assertEquals("    assert \"tab\\there\\x00\u200b\" + \"\\udc80\" == \"tab\there\\x00\u200b\\udc80\"", line(50, VALUES))
        assertEquals("    assert \"\\x1b[1m\" + \"bold\" == \"\\x1b[1mbold\"", line(150, VALUES))
        // any other value's sides are pprint's text, not python, which no edit is written into the test as: the run's
        // text, read-only; as is that of a test other values reach, of a str of the halves of a pair, whose diff shows the
        // character they make on both sides, and of a string with a carriage return, which the diff's documents hold as a
        // line break, its separator CRLF
        val readOnly = listOf(
            "test_int" to "4", "test_dict" to "{'a': 1, 'b': [1, 2, 4]}", "test_double[2]" to "2", "test_loop" to "1",
            "test_surrogate_pair" to "😀", "test_carriage_return" to "one\ntwo",
        )
        for ((name, text) in readOnly) {
            val shown = shown(name)
            assertEquals(text, shown.document.text, name)
            assertFalse(shown.document.isWritable, name)
            shown.onAssigned(false)
        }
        assertEquals("😀", (request("test_surrogate_pair").contents[1] as DocumentContent).document.text)
        val carriage = request("test_carriage_return").contents[1] as DocumentContent
        assertEquals("one\ntwo" to LineSeparator.CRLF, carriage.document.text to carriage.lineSeparator)
        // whose card's Accept Actual writes it
        assertTrue(accept.accept(capture(tree, "test_dict")))
        assertEquals("    assert {\"a\": 1, \"b\": [1, 2, 3]} == {'a': 1, 'b': [1, 2, 3]}", line(26))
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
        assertEquals(18, card(tree, "test_str").failing?.line)
        // a dict over four lines written as one moves those below up
        assertTrue(accept.accept(capture(tree, "test_multiline_dict_right")))
        assertEquals(63, card(tree, "test_quote").failing?.line)
        // the accepts undone, the card's lines are back where they were
        fixture.openFileInEditor(run.testFile)
        val editor = FileEditorManager.getInstance(project).getSelectedEditor(run.testFile)
        UndoManager.getInstance(project).undo(editor)
        UndoManager.getInstance(project).undo(editor)
        assertEquals(listOf("    assert \"one\\ntwo\\nthree\" == \"\"\"one", "two\"\"\""), (60..61).map { line(it) })
        assertEquals(65, card(tree, "test_quote").failing?.line)
    }

    @Test
    fun `the card offers it, says why not, and draws itself again once it is accepted`() = recorded { tree ->
        val panel = checkNotNull((run.console as ByTestConsoleView).reportPanel)
        val test = tree.find("test_dict_value")
        assertTrue(card(tree, "test_dict_value").acceptable)
        assertFalse(card(tree, "test_dict_value").accepted)
        assertFalse(card(tree, "test_object").acceptable)
        run.console.resultsViewer.selectAndNotify(test)
        PlatformTestUtil.waitWithEventsDispatching("the card should be shown", { panel.showsCard }, 10)
        panel.acceptActual(capture(tree, "test_dict_value"))
        assertEquals("    assert dict(a=1, b=[1, 2]) == {'a': 1, 'b': [1, 2]}", line(38, VALUES))
        assertFalse(card(tree, "test_dict_value").acceptable)
        assertTrue(card(tree, "test_dict_value").accepted)
    }

    @Test
    fun `the card says each pass of the loop runs it, and shows, copies and writes a string's very characters`() = recorded { tree ->
        val panel = checkNotNull((run.console as ByTestConsoleView).reportPanel)
        for (test in listOf("test_loop", "test_while", "test_function_in_loop")) {
            run.select(tree.find(test)) { panel.shownText?.startsWith("Failed: $test") == true }
            val drawn = panel.drawnTexts()
            assertTrue(drawn.contains(ByAcceptActual.Refusal.REPEATED.text), "$test: $drawn")
        }
        // a loop's else runs once: offered, and no word of other values
        run.select(tree.find("test_loop_else")) { panel.shownText?.startsWith("Failed: test_loop_else") == true }
        assertTrue(panel.drawnTexts().none { it.startsWith("Accept Actual is not offered") || it.startsWith("This assertion is in") }, panel.drawnTexts().toString())
        // a string of a tab, a nul, a zero-width space and half a surrogate pair: Copy as Text has pytest's lines of it as by
        // sent them, each character as itself, and the card's diff, the platform's, the string itself as its actual side
        val escapes = "tab\there\u0000\u200b\udc80"
        run.select(tree.find("test_str_escapes")) { panel.shownText?.startsWith("Failed: test_str_escapes") == true }
        assertTrue(checkNotNull(panel.shownText).contains("+ $escapes\n"), panel.shownText)
        PlatformTestUtil.waitWithEventsDispatching("the card's diff should be drawn", { escapes in panel.drawnTexts() }, 10)
        panel.acceptActual(capture(tree, "test_str_escapes"))
        assertEquals("    assert \"tab\\there\\x00\u200b\" + \"\\udc80\" == \"tab\there\\x00\u200b\\udc80\"", line(50, VALUES))
        assertTrue(card(tree, "test_str_escapes").accepted)
    }

    @Test
    fun `by's output is UTF-8 throughout, and read as a run reads it each message holds the very characters`() = recorded(fromProcess = true) { tree ->
        // as by wrote it, decoded strictly as it was recorded: no character a byte that is not UTF-8 would be, no
        // control character but a tab and a line feed, no half of a surrogate pair, every one of them an escape
        val output = run.recording.output("/probe")
        val unwritten = output.codePoints().filter { it == 0xFFFD || Character.getType(it) == Character.SURROGATE.toInt() || (Character.isISOControl(it) && it != 0x9 && it != 0xA) }
        assertEquals(emptyList<String>(), unwritten.toArray().map { "U+%04X".format(it) })
        assertTrue(output.contains("|0x0000") && output.contains("|0xdc80") && output.contains("|0x001b") && output.contains("|0xd83d|0xde00"))
        // its bytes through the process handler of a by run, read in UTF-8 as its command line has it: each side as python
        // had it, an escape character too, which the handler reads as the start of a colour where it is written as itself
        val left = { name: String -> capture(tree, name).report?.exception?.comparison?.left }
        assertEquals("tab\there\u0000\u200b\udc80", left("test_str_escapes"))
        assertEquals("\u001b[1mbold", left("test_control"))
        assertEquals("\u001b[1mbold", tree.find("test_control").diffViewerProviders.single().right)
        assertEquals("a😀", left("test_astral"))
        assertEquals("é😀x", left("test_unicode"))
        assertEquals("one\r\ntwo", left("test_carriage_return"))
        // the str of the two halves of a pair, which UTF-16 holds as the character they make
        assertEquals("😀", left("test_surrogate_pair"))
        assertEquals("'\\ud83d\\ude00'", capture(tree, "test_surrogate_pair").report?.exception?.comparison?.actualLiteral)
        // and pytest's report of it, which writes the string's characters as themselves
        assertTrue(checkNotNull(capture(tree, "test_str_escapes").details).contains("+ tab\there\u0000\u200b\udc80\n"))
    }

    private companion object {
        const val TEST_FILE = "tests/test_accept.py"
        const val VALUES = "tests/test_values.py"
        const val LATIN_1 = "tests/test_latin1.py"

        /** The probe's last test, whose result the platform keeps last. */
        const val LAST_TEST = "test_decorated"

        /** `inTest` as `by` sends it in a `rightRange`, after `repeated`. */
        val IN_TEST = Regex(""","inTest":(true|false)""")

        /** A run of 70 tests through the console, the platform keeping each one's result, on a cold JVM. */
        val RUN_TIMEOUT = 2.minutes
    }
}
