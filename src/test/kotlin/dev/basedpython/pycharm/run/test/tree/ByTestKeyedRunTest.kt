package dev.basedpython.pycharm.run.test.tree

import com.intellij.execution.Platform
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.testframework.sm.runner.GeneralIdBasedToSMTRunnerEventsConvertor
import com.intellij.execution.testframework.sm.runner.OutputToGeneralTestEventsConverter
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByFabricatedTests
import dev.basedpython.pycharm.run.target.ByTargetPaths
import dev.basedpython.pycharm.run.test.ByDjangoTests
import dev.basedpython.pycharm.run.test.ByRerunTargets
import dev.basedpython.pycharm.run.test.ByTestConfiguration
import dev.basedpython.pycharm.run.test.ByTestConfigurationType
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertEquals
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * The location URL a run gives each test and suite: its key ([ByTestKeys]), the same whichever way the
 * run was made and the same the editor computes from the file and the test's `by/testItems` id, which
 * is what the platform's `TestStateStorage` keeps its result by.
 *
 * The messages are `by`'s, measured on the pytest probe: 0.0.3's reporter in a staged run gives each
 * test its staged node id as `metainfo` and the `.by` line as its location, and no `nodeId`; a `by`
 * from main (4220896d8) in place gives each node its node id too.
 */
@TestFixtures
class ByTestKeyedRunTest {

    private val fixture by codeInsightFixture()

    private val project get() = fixture.project

    private val source = ByFabricatedTests.SOURCE

    private fun converterFor(
        properties: SMTRunnerConsoleProperties,
        staged: Boolean?,
        fromTarget: ((String) -> Path?)?,
    ): OutputToGeneralTestEventsConverter = ByTestEventsConverter(FRAMEWORK, properties, staged, fromTarget)

    private suspend fun run(
        text: String,
        staged: Boolean? = null,
        fromTarget: ((String) -> Path?)? = null,
        converter: (SMTRunnerConsoleProperties) -> OutputToGeneralTestEventsConverter = { converterFor(it, staged, fromTarget) },
    ): SMTestProxy.SMRootTestProxy {
        val type = ByTestConfigurationType.getInstance()
        val configuration = type.configurationFactories.single().createTemplateConfiguration(project) as ByTestConfiguration
        val properties = SMTRunnerConsoleProperties(configuration, FRAMEWORK, DefaultRunExecutor.getRunExecutorInstance())
        properties.isIdBasedTestTree = true
        Disposer.register(fixture.testRootDisposable, properties)
        val root = SMTestProxy.SMRootTestProxy()
        root.setTestConsoleProperties(properties)
        val processor = GeneralIdBasedToSMTRunnerEventsConvertor(project, root, FRAMEWORK)
        val made = converter(properties)
        Disposer.register(fixture.testRootDisposable, made)
        Disposer.register(fixture.testRootDisposable, processor)
        made.setProcessor(processor)
        processor.onStartTesting()
        for (line in text.lineSequence()) made.process(line + "\n", ProcessOutputTypes.STDOUT)
        made.flushBufferOnProcessTermination(1)
        processor.onFinishTesting()
        // what the processor put on the EDT, run before this resumes there
        yield()
        return root
    }

    private fun SMTestProxy.find(name: String): SMTestProxy = allTests.filterIsInstance<SMTestProxy>().single { it.name == name }

    private fun addTestFile(path: String): VirtualFile = fixture.addFileToProject(path, source).virtualFile.also {
        ByProgramModel.getInstance(project).rememberTestItems(it, ByFabricatedTests.ITEMS)
    }

    /** What 0.0.3's reporter wrote for [file], `.by`, run staged as [staged]: measured on the probe, its paths [file]'s. */
    private fun reportedBy003(file: String, staged: String) = """
        ##teamcity[enteredTheMatrix]
        ##teamcity[testCount count='4']
        ##teamcity[testSuiteStarted name='tests/test_k.by' locationHint='file://$file']
        ##teamcity[testStarted name='test_ok' locationHint='file://$file:4' metainfo='$staged::test_ok' captureStandardOutput='false']
        ##teamcity[testFinished name='test_ok' duration='0']
        ##teamcity[testSuiteStarted name='TestGroup' locationHint='file://$file:8']
        ##teamcity[testStarted name='test_in_class' locationHint='file://$file:9' metainfo='$staged::TestGroup::test_in_class' captureStandardOutput='false']
        ##teamcity[testFailed name='test_in_class' message='assert False']
        ##teamcity[testFinished name='test_in_class' duration='0']
        ##teamcity[testSuiteFinished name='TestGroup']
        ##teamcity[testStarted name='test_number|[10|]' locationHint='file://$file:13' metainfo='$staged::test_number|[10|]' captureStandardOutput='false']
        ##teamcity[testFinished name='test_number|[10|]' duration='0']
        ##teamcity[testStarted name='test_number|[20|]' locationHint='file://$file:13' metainfo='$staged::test_number|[20|]' captureStandardOutput='false']
        ##teamcity[testFailed name='test_number|[20|]' message='assert 20 == 10']
        ##teamcity[testFinished name='test_number|[20|]' duration='0']
        ##teamcity[testSuiteFinished name='tests/test_k.by']
    """.trimIndent()

    /** What a `by` from main wrote for [file] run in place, named [nodePath] from pytest's rootdir. */
    private fun reportedInPlace(file: String, nodePath: String) = """
        ##teamcity[enteredTheMatrix]
        ##teamcity[testSuiteStarted name='tests/test_k.by' nodeId='$nodePath' parentNodeId='0' locationHint='file://$file']
        ##teamcity[testStarted name='test_ok' nodeId='$nodePath::test_ok' parentNodeId='$nodePath' locationHint='file://$file:4' metainfo='$nodePath::test_ok' captureStandardOutput='false']
        ##teamcity[testFinished name='test_ok' nodeId='$nodePath::test_ok' duration='0']
        ##teamcity[testSuiteStarted name='TestGroup' nodeId='$nodePath::TestGroup' parentNodeId='$nodePath' locationHint='file://$file:8']
        ##teamcity[testStarted name='test_in_class' nodeId='$nodePath::TestGroup::test_in_class' parentNodeId='$nodePath::TestGroup' locationHint='file://$file:9' metainfo='$nodePath::TestGroup::test_in_class' captureStandardOutput='false']
        ##teamcity[testFinished name='test_in_class' nodeId='$nodePath::TestGroup::test_in_class' duration='0']
        ##teamcity[testSuiteFinished name='TestGroup' nodeId='$nodePath::TestGroup']
        ##teamcity[testStarted name='test_number|[20|]' nodeId='$nodePath::test_number|[20|]' parentNodeId='$nodePath' locationHint='file://$file:13' metainfo='$nodePath::test_number|[20|]' captureStandardOutput='false']
        ##teamcity[testFinished name='test_number|[20|]' nodeId='$nodePath::test_number|[20|]' duration='0']
        ##teamcity[testSuiteFinished name='tests/test_k.by' nodeId='$nodePath']
    """.trimIndent()

    private fun assertKeyed(root: SMTestProxy.SMRootTestProxy, file: VirtualFile) {
        assertEquals(ByTestKeys.of(project, file, null), root.children.single().locationUrl)
        assertEquals(ByTestKeys.of(project, file, "test_ok"), root.find("test_ok").locationUrl)
        assertEquals(ByTestKeys.of(project, file, "TestGroup"), root.find("TestGroup").locationUrl)
        assertEquals(ByTestKeys.of(project, file, "TestGroup::test_in_class"), root.find("test_in_class").locationUrl)
        assertEquals(ByTestKeys.of(project, file, "test_number[20]"), root.find("test_number[20]").locationUrl)
    }

    @Test
    fun `a staged run's tests are keyed by the by they were staged from, not the python pytest ran`() = onEdt {
        val file = addTestFile("tests/test_k.by")
        val root = run(reportedBy003(file.path, "tests/test_k.py"))
        assertKeyed(root, file)
        // the two cases share a line, and so shared a location, one result kept for both
        assertEquals(ByTestKeys.of(project, file, "test_number[10]"), root.find("test_number[10]").locationUrl)
        // a rerun still names the tree pytest ran
        assertEquals("tests/test_k.py::TestGroup::test_in_class", ByRerunTargets.nodeId(root.find("test_in_class").locationUrl, root.find("test_in_class").metainfo))
    }

    @Test
    fun `a run in place gives the same keys, from each node's own node id`() = onEdt {
        val file = addTestFile("tests/test_k.by")
        assertKeyed(run(reportedInPlace(file.path, "tests/test_k.by"), staged = false), file)
    }

    /** pytest names a file from its rootdir: one above the file's directory names it `src/tests/test_k.by`. */
    @Test
    fun `the key does not follow pytest's rootdir`() = onEdt {
        val file = addTestFile("tests/test_k.by")
        assertKeyed(run(reportedInPlace(file.path, "elsewhere/tests/test_k.by"), staged = false), file)
    }

    /** `by`'s reporter on a Docker target writes the target's paths (measured); [ByTargetPaths] says whose they are. */
    @Test
    fun `a run on a target is keyed by the project's file`() = onEdt {
        val file = addTestFile("tests/test_k.by")
        val paths = ByTargetPaths(Path.of(file.parent.parent.path), "/opt/project", Platform.UNIX)
        assertKeyed(run(reportedInPlace("/opt/project/tests/test_k.by", "tests/test_k.by"), staged = false, fromTarget = paths::toLocal), file)
    }

    @Test
    fun `a key opens the test's declaration, and a case's opens its row`() = onEdt {
        val file = addTestFile("tests/test_k.by")
        val root = run(reportedBy003(file.path, "tests/test_k.py"))
        fun offset(name: String): Int {
            val url = root.find(name).locationUrl!!
            val location = ByTestLocator(projectPaths = false).getLocation(
                url.substringBefore("://"), url.substringAfter("://"), project, GlobalSearchScope.allScope(project),
            ).single()
            return location.psiElement.textRange.startOffset
        }
        assertEquals(source.indexOf("test_in_class"), offset("test_in_class"))
        assertEquals(source.indexOf("20]"), offset("test_number[20]"))
        assertEquals(source.indexOf("TestGroup"), offset("TestGroup"))
    }

    /**
     * Without the reporter, the tree is read from pytest's `-v` lines, whose node ids are from its rootdir
     * — here a directory under the project's — which its header names.
     */
    @Test
    fun `pytest's -v lines are keyed through the rootdir its header names`() = onEdt {
        val base = Path.of(project.basePath!!)
        val directory = base.resolve("sub/tests").createDirectories()
        try {
            directory.resolve("test_r.py").writeText(source)
            val file = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory.resolve("test_r.py")))
            val lines = """
                ============================= test session starts ==============================
                rootdir: ${base.resolve("sub")}
                configfile: pyproject.toml
                tests/test_r.py::test_ok PASSED                                          [ 50%]
                tests/test_r.py::TestGroup::test_in_class FAILED                         [100%]
            """.trimIndent()
            val root = run(lines, staged = false)
            assertEquals("by_test_item://sub/tests/test_r.py::TestGroup::test_in_class", root.find("test_in_class").locationUrl)
            assertEquals(ByTestKeys.of(project, file, "TestGroup::test_in_class"), root.find("test_in_class").locationUrl)
            assertEquals(ByTestKeys.of(project, file, "TestGroup"), root.find("TestGroup").locationUrl)
            // the node id the run named it by is kept for a rerun and the node view
            assertEquals("tests/test_r.py::test_ok", root.find("test_ok").metainfo)
            // without the header the file is not the project's, and its location is the node id it was
            val unplaced = run(lines.lines().filterNot { it.startsWith("rootdir:") }.joinToString("\n"), staged = false)
            assertEquals("by_test://tests/test_r.py::test_ok", unplaced.find("test_ok").locationUrl)
        } finally {
            base.resolve("sub").toFile().deleteRecursively()
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(base)?.refresh(false, true)
        }
    }

    /**
     * `by` writes a path from the working directory the system gives it, whose links are resolved:
     * `/private/var/…` on macOS for a project at `/var/…`. Measured on 0.0.3's reporter in a project
     * under the scratchpad.
     */
    @Test
    fun `a path written through the project's directory's real path is keyed as the project's`() = onEdt {
        val base = Path.of(project.basePath!!).createDirectories()
        val real = base.toRealPath()
        try {
            base.resolve("tests").createDirectories().resolve("test_l.by").writeText(source)
            val file = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(base.resolve("tests/test_l.by")))
            val root = run(reportedInPlace(real.resolve("tests/test_l.by").toString(), "tests/test_l.by"), staged = false)
            assertEquals("by_test_item://tests/test_l.by::test_ok", root.find("test_ok").locationUrl)
            assertEquals(ByTestKeys.of(project, file, "test_ok"), root.find("test_ok").locationUrl)
        } finally {
            base.resolve("tests").toFile().deleteRecursively()
        }
    }

    @Test
    fun `a django run's tests are keyed too, and keep their node ids`() = onEdt {
        val file = fixture.addFileToProject("polls/tests/test_views.py", "class QuestionTests:\n    def test_fail(self): ...\n").virtualFile
        val output = """
            test_fail (polls.tests.test_views.QuestionTests.test_fail) ... FAIL

            ----------------------------------------------------------------------
            Ran 1 test in 0.002s
        """.trimIndent()
        val root = run(output, staged = false) { properties ->
            ByDjangoTestEventsConverter(FRAMEWORK, properties, { ByDjangoTests.moduleFile(it, "") }, staged = false)
        }
        val test = root.find("test_fail")
        assertEquals(ByTestKeys.of(project, file, "QuestionTests::test_fail"), test.locationUrl)
        assertEquals("polls/tests/test_views.py::QuestionTests::test_fail", ByRerunTargets.nodeId(test.locationUrl, test.metainfo))
        assertEquals(ByTestKeys.of(project, file, "QuestionTests"), root.find("QuestionTests").locationUrl)
    }

    private companion object {
        const val FRAMEWORK = "pytest (by)"
    }
}
