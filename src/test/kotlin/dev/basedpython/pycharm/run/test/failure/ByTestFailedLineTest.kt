package dev.basedpython.pycharm.run.test.failure

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.execution.TestStateStorage
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.testframework.sm.SMStacktraceParser
import com.intellij.execution.testframework.sm.SMCustomMessagesParsing
import com.intellij.execution.testframework.sm.runner.GeneralIdBasedToSMTRunnerEventsConvertor
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.ui.TestStackTraceParser
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByTestItem
import dev.basedpython.pycharm.run.test.ByTestConfiguration
import dev.basedpython.pycharm.run.test.ByTestConfigurationType
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.testFramework.asBasedPythonProject
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import kotlinx.coroutines.yield
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Date

/**
 * A pytest failure, from the run to the editor: what the test configuration's console properties tell
 * the platform to keep of each test of a real run ([ByFailureOutputs]) — the line in the test, the
 * deepest frame in the project's own code, the message — and the marks [ByTestFailedLineInspection]
 * puts on those lines from what the platform kept, as `SMTestRunnerResultsForm` writes it once a run
 * ends.
 */
@TestFixtures
class ByTestFailedLineTest {

    private val fixture by codeInsightFixture()

    private val project get() = fixture.project

    private val written = HashSet<String>()

    @AfterEach
    fun forgetResults() {
        // the light project, and so its storage, outlives the test
        val storage = TestStateStorage.getInstance(project)
        written.forEach(storage::removeState)
        written.forEach { ByTestFailedLines.getInstance(project).ran(it, null, null) }
    }

    private lateinit var testFile: VirtualFile
    private lateinit var checks: VirtualFile

    /** Where the files are, as an absolute frame names them. */
    private val root: String get() = testFile.path.removeSuffix("/tests/test_fail.by")

    /** The probe's files, at the paths the run named them by; `by` describing each test of the test file. */
    private fun addProbe(items: List<ByTestItem> = probeItems()) {
        testFile = fixture.addFileToProject("tests/test_fail.by", ByFailureOutputs.text(ByFailureOutputs.TEST_FAIL)).virtualFile
        checks = fixture.addFileToProject("calc/checks.py", ByFailureOutputs.text(ByFailureOutputs.CHECKS)).virtualFile
        ByProgramModel.getInstance(project).rememberTestItems(testFile, items)
    }

    /** Each test of the probe's test file, by the line its `def` is on, 1-based. */
    private fun probeItems(without: String? = null): List<ByTestItem> {
        val text = ByFailureOutputs.text(ByFailureOutputs.TEST_FAIL).lines()
        fun item(id: String, line: Int, isClass: Boolean = false, children: List<ByTestItem> = emptyList()): ByTestItem {
            val name = id.substringAfterLast("::")
            val column = text[line - 1].indexOf(name)
            val position = Range(Position(line - 1, column), Position(line - 1, column + name.length))
            return ByTestItem(name, isClass, id.split("::"), Range(Position(line - 1, 0), Position(line, 0)), position, children, id = id)
        }
        fun lineOf(declaration: String) = text.indexOfFirst { declaration in it } + 1
        return listOf(
            "test_assert_in_test", "test_assert_in_helper", "test_other_file", "test_library_raise",
            "test_fixture_error", "test_param", "test_passes",
        ).filter { it != without }.map { item(it, lineOf("def $it(")) } +
            item("TestGroup", lineOf("class TestGroup"), isClass = true, children = listOf(item("TestGroup::test_method", lineOf("def test_method("))))
    }

    private fun configuration(): ByTestConfiguration =
        ByTestConfigurationType.getInstance().configurationFactories.single().createTemplateConfiguration(project) as ByTestConfiguration

    /** The test configuration's own console properties, for a run in place or a staged one. */
    private fun properties(inPlace: Boolean): SMTRunnerConsoleProperties {
        val configuration = configuration()
        return configuration.testConsoleProperties(configuration, DefaultRunExecutor.getRunExecutorInstance(), fromTarget = null, projectPaths = inPlace)
            .also { Disposer.register(fixture.testRootDisposable, it) }
    }

    /** [output] through [properties]' converter into a results tree, as the SM runner builds it. */
    private suspend fun run(properties: SMTRunnerConsoleProperties, output: String): SMTestProxy.SMRootTestProxy {
        val root = SMTestProxy.SMRootTestProxy()
        root.setTestConsoleProperties(properties)
        val processor = GeneralIdBasedToSMTRunnerEventsConvertor(project, root, FRAMEWORK)
        val converter = (properties as SMCustomMessagesParsing).createTestEventsConverter(FRAMEWORK, properties)
        Disposer.register(fixture.testRootDisposable, converter)
        Disposer.register(fixture.testRootDisposable, processor)
        converter.setProcessor(processor)
        processor.onStartTesting()
        for (line in output.lineSequence()) converter.process(line + "\n", ProcessOutputTypes.STDOUT)
        converter.flushBufferOnProcessTermination(0)
        processor.onFinishTesting()
        yield()
        return root
    }

    /** What the platform is told to keep of each test of the run, by its name; written to the storage as it writes it. */
    private suspend fun stored(inPlace: Boolean, output: String = ByFailureOutputs.text(if (inPlace) ByFailureOutputs.IN_PLACE else ByFailureOutputs.STAGED, root)): Map<String, TestStackTraceParser> {
        val properties = properties(inPlace)
        val tree = run(properties, output)
        val storage = TestStateStorage.getInstance(project)
        return tree.allTests.filterIsInstance<SMTestProxy>().filter { it.isLeaf }.associate { proxy ->
            val url = checkNotNull(proxy.locationUrl) { proxy.name }
            val parser = readAction {
                (properties as SMStacktraceParser).getTestStackTraceParser(url, proxy, project)
            }
            written += url
            storage.writeState(url, TestStateStorage.Record(proxy.magnitude, Date(), 0, parser.failedLine, parser.failedMethodName, parser.errorMessage, parser.topLocationLine))
            proxy.name to parser
        }
    }

    private fun line(file: VirtualFile, line: Int) = ByFailedLine.frameLine(ByTestKeys.pathOf(project, file), line)

    private fun assertKept(kept: TestStackTraceParser?, failedLine: Int, top: String?, message: String?) {
        checkNotNull(kept)
        assertEquals(failedLine, kept.failedLine, "failed line")
        assertEquals(top, kept.topLocationLine, "deepest own frame")
        assertEquals(message, kept.errorMessage, "message")
    }

    /** Every failure of the probe, run in place by a `by` from main, whose frames are relative to the project. */
    @Test
    fun `a run in place keeps each failure's line, deepest own frame and message`() = onEdt {
        addProbe()
        val kept = stored(inPlace = true)
        assertKept(kept["test_assert_in_test"], 15, line(testFile, 15), "assert 2 == 3")
        assertKept(kept["test_assert_in_helper"], 19, line(testFile, 10), "AssertionError: add went wrong\nassert 3 == 99\n +  where 3 = add(2, 1)")
        assertKept(kept["test_other_file"], 23, line(checks, 3), "ValueError: not positive: -1")
        // the library's frames are none of the project's
        assertKept(kept["test_library_raise"], 27, line(testFile, 27), "json.decoder.JSONDecodeError: Expecting property name enclosed in double quotes: line 1 column 2 (char 1)")
        // never reached the test: the fixture's raise is all there is to mark
        assertKept(kept["test_fixture_error"], -1, line(testFile, 32), "error at setup: RuntimeError: fixture broke")
        assertKept(kept["test_param[2]"], 41, line(testFile, 41), "assert 2 == 1")
        assertKept(kept["test_method"], 46, line(testFile, 46), "assert 0 == 1\n +  where 0 = add(0, 0)")
        assertEquals("test_assert_in_helper", kept["test_assert_in_helper"]?.failedMethodName)
        assertEquals("test_param", kept["test_param[2]"]?.failedMethodName)
        for (passed in listOf("test_param[1]", "test_passes")) assertKept(kept[passed], -1, null, null)
    }

    /** by 0.0.3 stages the project and writes each frame as the absolute path of the project's file, with the `.by`'s lines. */
    @Test
    fun `a staged run keeps the same lines`() = onEdt {
        addProbe()
        val kept = stored(inPlace = false)
        assertKept(kept["test_assert_in_test"], 15, line(testFile, 15), "assert 2 == 3")
        assertKept(kept["test_assert_in_helper"], 19, line(testFile, 10), "AssertionError: add went wrong\nassert 3 == 99\n +  where 3 = add(2, 1)")
        assertKept(kept["test_other_file"], 23, line(checks, 3), "ValueError: not positive: -1")
        assertKept(kept["test_fixture_error"], -1, line(testFile, 32), "error at setup: RuntimeError: fixture broke")
        assertKept(kept["test_param[2]"], 41, line(testFile, 41), "assert 2 == 1")
        assertKept(kept["test_method"], 46, line(testFile, 46), "assert 0 == 1\n +  where 0 = add(0, 0)")
    }

    /** An environment in the project's directory is its content where nothing excludes it; its `site-packages` is still a library's. */
    @Test
    fun `a frame in site-packages inside the project is not the project's own`() = onEdt {
        val chain = fixture.addFileToProject("tests/test_chain.by", ByFailureOutputs.text(ByFailureOutputs.TEST_CHAIN)).virtualFile
        val library = fixture.addFileToProject(".venv/lib/python3.15/site-packages/lib/raising.py", "def f():\n    raise ValueError\n").virtualFile
        val places = ByFramePlaces(project, workingDir = null, staged = false, fromTarget = null)
        val failure = ByTestFailure("ValueError", listOf(ByTestFrame("tests/test_chain.by", 6, "test_chained"), ByTestFrame(".venv/lib/python3.15/site-packages/lib/raising.py", 2, "f")))
        val kept = readAction {
            assertEquals(library, places.file(".venv/lib/python3.15/site-packages/lib/raising.py"))
            ByFailedLine.of(failure, chain, "test_chained", places::place)
        }
        assertEquals(6, kept.failedLine)
        assertEquals(line(chain, 6), kept.topLine)
    }

    // ---- the marks --------------------------------------------------------------------------------

    private fun marks(file: VirtualFile): List<HighlightInfo> {
        fixture.enableInspections(ByTestFailedLineInspection())
        fixture.openFileInEditor(file)
        return fixture.doHighlighting().filter { it.inspectionToolId == "BasedPythonTestFailedLine" }
    }

    /** The 1-based line each mark is on, and what it says. */
    private fun described(file: VirtualFile): Map<Int, String> {
        val document = checkNotNull(PsiDocumentManager.getInstance(project).getDocument(fixture.psiManager.findFile(file)!!))
        return marks(file).associate { document.getLineNumber(it.startOffset) + 1 to it.description }
    }

    @Test
    fun `each failure is marked on its line in the test, with the first line of its message`() = onEdt {
        addProbe()
        stored(inPlace = true)
        val marks = described(testFile)
        assertEquals("assert 2 == 3", marks[15])
        assertEquals("AssertionError: add went wrong", marks[19])
        // and below it, the assert in the helper, saying which test failed there
        assertEquals("test_assert_in_helper: AssertionError: add went wrong", marks[10])
        assertEquals("ValueError: not positive: -1", marks[23])
        assertEquals("json.decoder.JSONDecodeError: Expecting property name enclosed in double quotes: line 1 column 2 (char 1)", marks[27])
        assertEquals("error at setup: RuntimeError: fixture broke", marks[32])
        assertEquals("assert 2 == 1", marks[41])
        assertEquals("assert 0 == 1", marks[46])
        assertEquals(setOf(10, 15, 19, 23, 27, 32, 41, 46), marks.keys)
    }

    @Test
    fun `a mark covers its statement, says all of the message on hover, and offers to debug and run the test`() = onEdt {
        addProbe()
        stored(inPlace = true)
        val mark = marks(testFile).single { it.description == "AssertionError: add went wrong" }
        assertEquals("helper(2)", fixture.editor.document.getText(TextRange(mark.startOffset, mark.endOffset)))
        val tooltip = checkNotNull(mark.toolTip)
        assertTrue("assert&nbsp;3&nbsp;==&nbsp;99" in tooltip && "where&nbsp;3&nbsp;=&nbsp;add(2,&nbsp;1)" in tooltip, tooltip)
        fixture.editor.caretModel.moveToOffset(mark.startOffset)
        val fixes = fixture.availableIntentions.map(IntentionAction::getText)
        assertTrue("Debug 'test_assert_in_helper'" in fixes && "Run 'test_assert_in_helper'" in fixes, fixes.toString())
    }

    /** What the fixes run is what the gutter icon on the test runs. */
    @Test
    fun `the fixes run the test through its gutter icon's configuration`() = onEdt {
        addProbe()
        val url = ByTestKeys.of(project, testFile, "TestGroup::test_method")
        val configuration = checkNotNull(ByFailedTestRuns.context(project, url)?.configuration).configuration as ByTestConfiguration
        assertTrue(configuration.options.paths.endsWith("tests/test_fail.by::TestGroup::test_method"), configuration.options.paths)
    }

    @Test
    fun `the deepest own frame is marked in its own file, open`() = onEdt {
        // a `.py` is marked where `by` serves it; the record is the one a run keeps of the test, above
        asBasedPythonProject(project) {
            addProbe()
            val url = ByTestKeys.of(project, testFile, "test_other_file")
            written += url
            TestStateStorage.getInstance(project).writeState(
                url, TestStateStorage.Record(FAILED, Date(), 0, 23, "test_other_file", "ValueError: not positive: -1", line(checks, 3)),
            )
            ByTestFailedLines.getInstance(project).ran(url, ByTestKeys.pathOf(project, testFile), ByTestKeys.pathOf(project, checks))
            assertEquals(mapOf(3 to "test_other_file: ValueError: not positive: -1"), described(checks))
        }
    }

    @Test
    fun `a test that passed since is not marked`() = onEdt {
        addProbe()
        stored(inPlace = true)
        val url = ByTestKeys.of(project, testFile, "test_assert_in_test")
        TestStateStorage.getInstance(project).writeState(url, TestStateStorage.Record(PASSED, Date(), 0, -1, "", "", ""))
        assertNull(described(testFile)[15])
    }

    @Test
    fun `a test the file no longer declares is not marked`() = onEdt {
        addProbe()
        stored(inPlace = true)
        ByProgramModel.getInstance(project).rememberTestItems(testFile, probeItems(without = "test_assert_in_test"))
        assertNull(described(testFile)[15])
        assertEquals("assert 0 == 1", described(testFile)[46])
    }

    /**
     * Lines typed above the test move its mark with its statement, and once the file closes the line it
     * moved to is the record's, so it is found there when the file is opened again.
     */
    @Test
    fun `a mark follows its statement as lines are typed above it, and the record is told where it went`() = onEdt {
        addProbe()
        stored(inPlace = true)
        assertEquals("assert 2 == 3", described(testFile)[15])
        WriteCommandAction.runWriteCommandAction(project) { fixture.editor.document.insertString(0, "\n\n") }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        val moved = described(testFile)
        assertEquals("assert 2 == 3", moved[17])
        assertNull(moved[15])
        FileEditorManager.getInstance(project).closeFile(testFile)
        ByTestFailedLines.getInstance(project).awaitWrites()
        val url = ByTestKeys.of(project, testFile, "test_assert_in_test")
        assertEquals(17, TestStateStorage.getInstance(project).getState(url)?.failedLine)
        // the helper's frame, in the same file, moved with it
        assertEquals(line(testFile, 12), TestStateStorage.getInstance(project).getState(ByTestKeys.of(project, testFile, "test_assert_in_helper"))?.topStacktraceLine)
        assertEquals("assert 2 == 3", described(testFile)[17])
    }

    /** A statement deleted is no longer where the test failed. */
    @Test
    fun `a mark goes with its statement`() = onEdt {
        addProbe()
        stored(inPlace = true)
        assertEquals("assert 2 == 3", described(testFile)[15])
        val document = fixture.editor.document
        WriteCommandAction.runWriteCommandAction(project) {
            document.deleteString(document.getLineStartOffset(14), document.getLineStartOffset(15))
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertTrue(described(testFile).values.none { it == "assert 2 == 3" })
    }

    private companion object {
        const val FRAMEWORK = "pytest (by)"

        /** `TestStateInfo.Magnitude.PASSED_INDEX`'s and `FAILED_INDEX`'s numbers. */
        const val PASSED = 1
        const val FAILED = 6
    }
}
