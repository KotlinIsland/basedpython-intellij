package dev.basedpython.pycharm.run.testmarker

import com.intellij.execution.TestStateStorage
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.testframework.sm.runner.GeneralIdBasedToSMTRunnerEventsConvertor
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.icons.AllIcons
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.run.model.ByFabricatedTests
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByTestItem
import dev.basedpython.pycharm.run.test.ByTestConfiguration
import dev.basedpython.pycharm.run.test.ByTestConfigurationType
import dev.basedpython.pycharm.run.test.tree.ByTestEventsConverter
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test
import java.util.Date
import javax.swing.Icon

/**
 * The gutter's run icon on a test shows how it last ran, as Java's and Kotlin's do: red for a failure,
 * green for a pass, the plain run icon for neither, read from the platform's `TestStateStorage` by the
 * test's key ([ByTestKeys]); a class and a parametrized test show the worst of what is under them, and
 * each case `by` gives a row to has an icon of its own on it.
 *
 * `by` gives no cases yet, so its answers here are written to the agreed format ([ByFabricatedTests]).
 */
@TestFixtures
class ByTestStateGutterTest {

    private val fixture by codeInsightFixture()

    private val project get() = fixture.project

    private val source = ByFabricatedTests.SOURCE

    private val written = ArrayList<String>()

    @AfterEach
    fun forgetResults() {
        // the light project, and so its storage, outlives the test
        val storage = TestStateStorage.getInstance(fixture.project)
        written.forEach(storage::removeState)
    }

    private fun addTestFile(path: String, text: String = source, items: List<ByTestItem> = ByFabricatedTests.ITEMS): PsiFile =
        fixture.addFileToProject(path, text).also {
            ByProgramModel.getInstance(project).rememberTestItems(it.virtualFile, items)
        }

    private fun result(file: VirtualFile, id: String?, magnitude: Int) = result(ByTestKeys.of(project, file, id), magnitude)

    private fun result(url: String, magnitude: Int) {
        written += url
        TestStateStorage.getInstance(project).writeState(url, TestStateStorage.Record(magnitude, Date(), 0, 0, "", "", ""))
    }

    /** The icon at [offset] of [file]'s text, null for none. */
    private fun iconAt(file: PsiFile, offset: Int): Icon? =
        ByTestRunLineMarkerContributor().getInfo(checkNotNull(file.findElementAt(offset)))?.icon

    /** The icon on the line [text] starts, at the leaf [at] starts, the first after [text]'s start. */
    private fun iconOn(file: PsiFile, text: String, at: String = text): Icon? {
        val line = file.text.indexOf(text).also { check(it >= 0) { text } }
        return iconAt(file, file.text.indexOf(at, line).also { check(it >= 0) { at } })
    }

    @Test
    fun `a test never run has the run icon, and one run has its result`() = onEdt {
        val file = addTestFile("tests/test_state.by")
        assertSame(AllIcons.RunConfigurations.TestState.Run, iconOn(file, "def test_ok"))
        result(file.virtualFile, "test_ok", FAILED)
        assertSame(AllIcons.RunConfigurations.TestState.Red2, iconOn(file, "def test_ok"))
        result(file.virtualFile, "test_ok", PASSED)
        assertSame(AllIcons.RunConfigurations.TestState.Green2, iconOn(file, "def test_ok"))
        result(file.virtualFile, "test_ok", IGNORED)
        assertSame(AllIcons.RunConfigurations.TestState.Run, iconOn(file, "def test_ok"))
    }

    /** Two lines above every test: what moved them is no reason to forget how they ran. */
    @Test
    fun `a result is found after the lines above the test have moved`() = onEdt {
        val file = addTestFile("tests/test_edited.by")
        result(file.virtualFile, "TestGroup::test_in_class", FAILED)
        assertSame(AllIcons.RunConfigurations.TestState.Red2, iconOn(file, "def test_in_class"))
        fixture.openFileInEditor(file.virtualFile)
        WriteCommandAction.runWriteCommandAction(project) { fixture.editor.document.insertString(0, "\n\n") }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        // what `by` says of the file as it stands now
        ByProgramModel.getInstance(project).rememberTestItems(file.virtualFile, ByFabricatedTests.ITEMS.map { it.shifted(2) })
        assertSame(AllIcons.RunConfigurations.TestState.Red2, iconOn(file, "def test_in_class"))
    }

    @Test
    fun `a class shows the worst of its tests, whatever its own result says`() = onEdt {
        val file = addTestFile("tests/test_class.by")
        result(file.virtualFile, "TestGroup", PASSED)
        assertSame(AllIcons.RunConfigurations.TestState.Green2, iconOn(file, "class TestGroup"))
        result(file.virtualFile, "TestGroup::test_in_class", ERROR)
        assertSame(AllIcons.RunConfigurations.TestState.Red2, iconOn(file, "class TestGroup"))
    }

    @Test
    fun `a parametrized test shows the worst of its cases, and each case its own on its row`() = onEdt {
        val file = addTestFile("tests/test_cases.by")
        val row = "@pytest.mark.parametrize"
        assertSame(AllIcons.RunConfigurations.TestState.Run, iconOn(file, row, at = "10"))
        result(file.virtualFile, "test_number[10]", PASSED)
        assertSame(AllIcons.RunConfigurations.TestState.Green2, iconOn(file, "def test_number"))
        result(file.virtualFile, "test_number[20]", FAILED)
        assertSame(AllIcons.RunConfigurations.TestState.Red2, iconOn(file, "def test_number"))
        assertSame(AllIcons.RunConfigurations.TestState.Green2, iconOn(file, row, at = "10"))
        assertSame(AllIcons.RunConfigurations.TestState.Red2, iconOn(file, row, at = "20"))
        // one icon each, at the start of its row, and none on the decorator's other leaves
        assertNull(iconOn(file, row, at = "@"))
        assertNull(iconOn(file, row, at = "[10"))
        assertNull(iconOn(file, row, at = ", 20"))
    }

    @Test
    fun `a case with no row has no icon, nor has an item of a kind not known`() = onEdt {
        val items = ByFabricatedTests.items(
            """
            [{"name":"test_ok","kind":"function","id":"test_ok","children":[
               {"kind":"case","id":"test_ok[a]","name":"test_ok[a]","children":[]}],
              "range":{"start":{"line":3,"character":0},"end":{"line":4,"character":15}},
              "selectionRange":{"start":{"line":3,"character":4},"end":{"line":3,"character":11}}},
             {"name":"TestGroup","kind":"error","id":"TestGroup","children":[],
              "range":{"start":{"line":7,"character":0},"end":{"line":9,"character":20}},
              "selectionRange":{"start":{"line":7,"character":6},"end":{"line":7,"character":15}}}]
            """.trimIndent(),
        )
        val file = addTestFile("tests/test_kinds.by", items = items)
        result(file.virtualFile, "test_ok[a]", FAILED)
        // the rowless case is the test's to show
        assertSame(AllIcons.RunConfigurations.TestState.Red2, iconOn(file, "def test_ok"))
        assertNull(iconOn(file, "class TestGroup"))
        assertNull(iconAt(file, 0))
    }

    /**
     * What a run stores is what the gutter reads: each test of a staged 0.0.3 run, its location written
     * by the platform under the URL the run gave it, as `SMTestRunnerResultsForm` writes them once a run
     * ends, is found by the key the gutter computes.
     */
    @Test
    fun `a run's results are drawn in the gutter`() = onEdt {
        val file = addTestFile("tests/test_k.by")
        val path = file.virtualFile.path
        val root = run(
            """
            ##teamcity[enteredTheMatrix]
            ##teamcity[testSuiteStarted name='tests/test_k.by' locationHint='file://$path']
            ##teamcity[testStarted name='test_ok' locationHint='file://$path:4' metainfo='tests/test_k.py::test_ok']
            ##teamcity[testFinished name='test_ok' duration='0']
            ##teamcity[testSuiteStarted name='TestGroup' locationHint='file://$path:8']
            ##teamcity[testStarted name='test_in_class' locationHint='file://$path:9' metainfo='tests/test_k.py::TestGroup::test_in_class']
            ##teamcity[testFailed name='test_in_class' message='assert False']
            ##teamcity[testFinished name='test_in_class' duration='0']
            ##teamcity[testSuiteFinished name='TestGroup']
            ##teamcity[testStarted name='test_number|[10|]' locationHint='file://$path:13' metainfo='tests/test_k.py::test_number|[10|]']
            ##teamcity[testFinished name='test_number|[10|]' duration='0']
            ##teamcity[testStarted name='test_number|[20|]' locationHint='file://$path:13' metainfo='tests/test_k.py::test_number|[20|]']
            ##teamcity[testFailed name='test_number|[20|]' message='assert 20 == 10']
            ##teamcity[testFinished name='test_number|[20|]' duration='0']
            ##teamcity[testSuiteFinished name='tests/test_k.by']
            """.trimIndent(),
        )
        for (proxy in root.allTests.filterIsInstance<SMTestProxy>()) {
            val url = proxy.locationUrl ?: continue
            written += url
            TestStateStorage.getInstance(project).writeState(url, TestStateStorage.Record(proxy.magnitude, Date(), 0, 0, "", "", ""))
        }
        assertSame(AllIcons.RunConfigurations.TestState.Green2, iconOn(file, "def test_ok"))
        assertSame(AllIcons.RunConfigurations.TestState.Red2, iconOn(file, "def test_in_class"))
        assertSame(AllIcons.RunConfigurations.TestState.Red2, iconOn(file, "class TestGroup"))
        assertSame(AllIcons.RunConfigurations.TestState.Red2, iconOn(file, "def test_number"))
        assertSame(AllIcons.RunConfigurations.TestState.Green2, iconOn(file, "@pytest", at = "10"))
        assertSame(AllIcons.RunConfigurations.TestState.Red2, iconOn(file, "@pytest", at = "20"))
    }

    @Test
    fun `a parametrized test's icon says how many cases it runs`() = onEdt {
        val file = addTestFile("tests/test_count.by")
        val element = checkNotNull(file.findElementAt(file.text.indexOf("def test_number")))
        val info = checkNotNull(ByTestRunLineMarkerContributor().getInfo(element))
        assertEquals("Run 2 tests with pytest", info.tooltipProvider?.apply(element))
    }

    private suspend fun run(text: String): SMTestProxy.SMRootTestProxy {
        val type = ByTestConfigurationType.getInstance()
        val configuration = type.configurationFactories.single().createTemplateConfiguration(project) as ByTestConfiguration
        val properties = SMTRunnerConsoleProperties(configuration, FRAMEWORK, DefaultRunExecutor.getRunExecutorInstance())
        properties.isIdBasedTestTree = true
        Disposer.register(fixture.testRootDisposable, properties)
        val root = SMTestProxy.SMRootTestProxy()
        root.setTestConsoleProperties(properties)
        val processor = GeneralIdBasedToSMTRunnerEventsConvertor(project, root, FRAMEWORK)
        val converter = ByTestEventsConverter(FRAMEWORK, properties)
        Disposer.register(fixture.testRootDisposable, converter)
        Disposer.register(fixture.testRootDisposable, processor)
        converter.setProcessor(processor)
        processor.onStartTesting()
        for (line in text.lineSequence()) converter.process(line + "\n", ProcessOutputTypes.STDOUT)
        converter.flushBufferOnProcessTermination(0)
        processor.onFinishTesting()
        // what the processor put on the EDT, run before this resumes there
        yield()
        return root
    }

    private fun ByTestItem.shifted(lines: Int): ByTestItem = copy(
        range = range?.shifted(lines),
        selectionRange = selectionRange?.shifted(lines),
        children = children.map { it.shifted(lines) },
    )

    private fun Range.shifted(lines: Int) = Range(Position(start.line + lines, start.character), Position(end.line + lines, end.character))

    private companion object {
        const val FRAMEWORK = "pytest (by)"

        /**
         * What a record's magnitude says, as `TestStateInfo.Magnitude` numbers them, which is internal:
         * that each draws the icon it should is what these tests pin.
         */
        const val PASSED = 1
        const val IGNORED = 5
        const val FAILED = 6
        const val ERROR = 8
    }
}
