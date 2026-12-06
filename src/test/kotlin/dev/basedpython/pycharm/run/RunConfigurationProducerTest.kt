package dev.basedpython.pycharm.run

import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.util.Disposer
import javax.swing.tree.TreeSelectionModel
import com.intellij.execution.testframework.AbstractTestProxy
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import dev.basedpython.pycharm.run.test.ByTestConfigurationType
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.PreferredProducerFind
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.psi.PsiFile
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.lsp.build.ByBuildOutputs
import dev.basedpython.pycharm.lsp.ext.ByBuildOutput
import dev.basedpython.pycharm.run.main.ByMainArgumentHistory
import com.intellij.util.execution.ParametersListUtil
import dev.basedpython.pycharm.run.model.ByFabricatedTests
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByReplies
import dev.basedpython.pycharm.run.test.ByPytest
import dev.basedpython.pycharm.run.test.ByTestConfiguration
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Exercises the context-based run configuration producers end-to-end through real PSI files
 * created by the fixture. These are the code paths the gutter "run" icons drive via
 * [RunConfigurationProducer], so a failure here means the icons silently produce the wrong
 * (or no) configuration.
 */
@TestFixtures
class RunConfigurationProducerTest {

    private val fixture by codeInsightFixture()

    private val project get() = fixture.project

    /** Builds a [ConfigurationContext] anchored at the first leaf of [file]. */
    private fun contextFor(file: PsiFile): ConfigurationContext {
        val element = file.findElementAt(0) ?: file
        return ConfigurationContext(element)
    }

    private val model get() = ByProgramModel.getInstance(project)

    /**
     * Adds a file whose module name `by run` resolves to [module] — the answer `by/runModules` gives,
     * put in as though the server had just given it — and that `by/testItems` says holds no tests.
     * Which name a file has is the server's to decide (`run_modules_resolve_as_by_run_does` in
     * `ty_server`); what is under test here is that the producer builds its configuration from that
     * answer.
     */
    private fun addModule(path: String, text: String, module: String): PsiFile =
        addPlainFile(path, text).also { model.rememberModuleNames(mapOf(it.virtualFile to module)) }

    /** Adds a file `by/testItems` says holds no tests, which is what lets `by run` and `by check` make anything there. */
    private fun addPlainFile(path: String, text: String): PsiFile =
        fixture.addFileToProject(path, text).also { model.rememberTestItems(it.virtualFile, emptyList()) }

    /**
     * Adds a test file, with the tests `by/testItems` finds in [text] ([ByReplies]) already known, and
     * `by/buildOutput`'s answer that it is staged at [staged].
     */
    private fun addTestFile(path: String, text: String, staged: String = path.removeSuffix(".by") + ".py"): PsiFile =
        fixture.addFileToProject(path, text).also {
            val items = ByReplies.testItems(text)
            model.rememberTestItems(it.virtualFile, items)
            model.rememberProjectTests(it.virtualFile, items)
            rememberStaged(it, staged)
        }

    /** Puts in `by/buildOutput`'s answer that [file] is written to [staged] within the build. */
    private fun rememberStaged(file: PsiFile, staged: String) =
        ByBuildOutputs.getInstance(project).remember(
            file.virtualFile,
            ByBuildOutput(projectRoot = "/p", buildDirectory = "/p/build", generated = "/p/build/$staged"),
        )

    private inline fun <reified T : RunConfigurationProducer<*>> producer(): T =
        RunConfigurationProducer.getInstance(T::class.java)

    /**
     * Runs [body] with the project marked basedpython and `.py` pinned to this plugin, then puts
     * both back — the marker is a real file at the project base, and the ownership choice is a
     * persisted setting, so leaving either behind would leak into the tests after it.
     *
     * Pinned rather than left on AUTO so the outcome does not depend on whether the IDE running the
     * tests happens to provide the Python language.
     */
    private fun asBasedPythonProject(body: () -> Unit) = onEdt {
        dev.basedpython.pycharm.testFramework.asBasedPythonProject(project, body)
    }

    // ------------------------------------------------------------------
    // by run
    // ------------------------------------------------------------------

    @Test
    fun `by run producer builds module name from by file`() = onEdt {
        val file = addModule("pkg/main.by", "if __name__ == \"__main__\":\n    main()\n", "pkg.main")
        val fromContext = producer<ByRunFromFileProducer>()
            .createConfigurationFromContext(contextFor(file))
        assertNotNull(fromContext, "by run producer should produce a configuration for a .by file")
        val config = fromContext!!.configuration as ByRunConfiguration
        assertEquals("pkg.main", config.options.module)
        assertEquals("pkg.main", config.name)
    }

    @Test
    fun `a context configuration is seeded with what the module was last run with`() = onEdt {
        // This is what keeps the argument prompt to once per program: the gutter's plain Run picks
        // up the arguments the form was last given, instead of starting bare and failing again.
        ByMainArgumentHistory.remember(project, "seeded.main", "--name bob")
        val file = addModule("seeded/main.by", "def main(name: str):\n    print(name)\n", "seeded.main")
        val fromContext = producer<ByRunFromFileProducer>()
            .createConfigurationFromContext(contextFor(file))
        assertNotNull(fromContext, "by run producer should produce a configuration for a .by file")
        val config = fromContext!!.configuration as ByRunConfiguration
        assertEquals("--name bob", config.options.programArgs)
    }

    /**
     * A `.py` the plugin does not own is PyCharm's, and offering a second configuration on it would
     * be two green arrows on one file. The fixture project carries no basedpython marker, so this
     * is that case.
     */
    @Test
    fun `by run producer ignores a py file it does not own`() = onEdt {
        val file = fixture.configureByText("main.py", "print(1)\n")
        model.rememberModuleNames(mapOf(file.virtualFile to "main"))
        val fromContext = producer<ByRunFromFileProducer>()
            .createConfigurationFromContext(contextFor(file))
        assertNull(fromContext, "by run producer should not fire on a .py it does not own")
    }

    /**
     * A `.py` the plugin *does* own is a module `by run` can start: `by run` transpiles only `.by`,
     * so the interpreter imports this file from where it was written.
     */
    @Test
    fun `by run producer builds a module name from an owned py file`() = asBasedPythonProject {
        val file = addModule("pkg/script.py", "print(1)\n", "pkg.script")
        val fromContext = producer<ByRunFromFileProducer>()
            .createConfigurationFromContext(contextFor(file))
        assertNotNull(fromContext, "by run producer should produce a configuration for an owned .py")
        assertEquals("pkg.script", (fromContext!!.configuration as ByRunConfiguration).options.module)
    }

    /**
     * A file the server lists no module name for — one of two files that build to one module, say —
     * is one a configuration produced from would run the other file of. So it produces nothing.
     */
    @Test
    fun `a file by run names nothing produces nothing`() = asBasedPythonProject {
        addModule("twin.py", "print(1)\n", "twin")
        val unnamed = addPlainFile("twin.by", "print(2)\n")
        assertNull(
            producer<ByRunFromFileProducer>().createConfigurationFromContext(contextFor(unnamed)),
            "a file with no name of its own should not offer to run the file that holds it",
        )
        assertNotNull(
            producer<ByRunFromFileProducer>()
                .createConfigurationFromContext(contextFor(addModule("other.by", "x = 1\n", "other"))),
            "the .by itself is unaffected",
        )
    }

    // ------------------------------------------------------------------
    // by check
    // ------------------------------------------------------------------

    @Test
    fun `by check producer sets path from by file`() = onEdt {
        val file = addPlainFile("pkg/main.by", "x = 1\n")
        val fromContext = producer<ByCheckFromFileProducer>()
            .createConfigurationFromContext(contextFor(file))
        assertNotNull(fromContext, "by check producer should produce a configuration for a .by file")
        val config = fromContext!!.configuration as ByCheckConfiguration
        assertTrue(
            config.options.paths.contains("main.by"),
            "check path should reference the file, was '${config.options.paths}'",
        )
    }

    // ------------------------------------------------------------------
    // pytest (gutter "Run test" icon must resolve to a ByTestConfiguration)
    // ------------------------------------------------------------------

    @Test
    fun `the pytest producer targets a top-level test function`() = onEdt {
        val file = addTestFile("test_thing.by", "def test_addition():\n    assert 1 + 1 == 2\n")
        val fromContext = producer<ByTestFromFileProducer>()
            .createConfigurationFromContext(contextFor(file))
        assertNotNull(fromContext, "the pytest producer should fire on a `def test_…` line")
        val config = fromContext!!.configuration as ByTestConfiguration
        assertEquals("test_thing.by::test_addition", config.options.paths)
        assertEquals("pytest test_thing.by::test_addition", config.name)
    }

    /**
     * A test is targeted by the `.by` as the project holds it, which is what `by run --in-place pytest`
     * collects and names it by — not where `by run` would stage it, which follows the module tree: a
     * src-layout project's `src/tests/test_staged.by` is staged as `tests/test_staged.py`. A run that
     * is not in place names it there itself ([dev.basedpython.pycharm.run.test.ByTestTargets.staged]).
     */
    @Test
    fun `a src-layout test is targeted by its own path`() = onEdt {
        val file = addTestFile(
            "src/tests/test_staged.by",
            "def test_addition():\n    assert 1 + 1 == 2\n",
            staged = "tests/test_staged.py",
        )
        val config = producer<ByTestFromFileProducer>().createConfigurationFromContext(contextFor(file))
            ?.configuration as? ByTestConfiguration
        assertNotNull(config)
        assertEquals("src/tests/test_staged.by::test_addition", config!!.options.paths)
        assertEquals(
            listOf("pytest", "-v", "src/tests/test_staged.by::test_addition"),
            ByPytest.arguments(config.options.paths, inPlace = true),
        )
    }

    /** A target is the file's own path, so a test is runnable before `by` has said where it would stage it. */
    @Test
    fun `a test file by has not placed is targeted all the same`() = onEdt {
        val file = fixture.addFileToProject("tests/test_unplaced.by", "def test_addition():\n    assert 1 + 1 == 2\n")
        val items = ByReplies.testItems(file.text)
        model.rememberTestItems(file.virtualFile, items)
        model.rememberProjectTests(file.virtualFile, items)
        val config = producer<ByTestFromFileProducer>().createConfigurationFromContext(contextFor(file))
            ?.configuration as? ByTestConfiguration
        assertEquals("tests/test_unplaced.by::test_addition", config?.options?.paths)
    }

    @Test
    fun `the pytest producer qualifies a method with its enclosing class`() = onEdt {
        val file = addTestFile("test_thing.by", "class TestMath:\n    def test_add(self):\n        assert True\n")
        // Anchor the context on the `def test_add` line (second line).
        val offset = file.text.indexOf("def test_add")
        val element = file.findElementAt(offset) ?: file
        val fromContext = producer<ByTestFromFileProducer>()
            .createConfigurationFromContext(ConfigurationContext(element))
        assertNotNull(fromContext, "the pytest producer should fire on a nested `def test_…` method")
        val config = fromContext!!.configuration as ByTestConfiguration
        assertEquals("test_thing.by::TestMath::test_add", config.options.paths)
    }

    /**
     * A case's gutter icon is on its row ([ByFabricatedTests], the format agreed with `by`, which gives
     * no cases yet), and the context there is that case alone, by its node id; a case whose parameters
     * hold a space is still one target.
     */
    @Test
    fun `a case's row runs that case alone`() = onEdt {
        val file = fixture.addFileToProject("tests/test_rows.by", ByFabricatedTests.SOURCE)
        val spaced = ByFabricatedTests.ITEMS.map { item ->
            if (item.name != "test_number") item
            else item.copy(children = item.children.map { if (it.id.endsWith("[20]")) it.copy(id = "test_number[twenty x]") else it })
        }
        model.rememberTestItems(file.virtualFile, spaced)
        model.rememberProjectTests(file.virtualFile, spaced)
        fun pathsAt(offset: Int): String? =
            (producer<ByTestFromFileProducer>().createConfigurationFromContext(ConfigurationContext(file.findElementAt(offset)!!))
                ?.configuration as? ByTestConfiguration)?.options?.paths
        val row = file.text.indexOf("@pytest")
        assertEquals("tests/test_rows.by::test_number[10]", pathsAt(file.text.indexOf("10", row)))
        assertEquals("\"tests/test_rows.by::test_number[twenty x]\"", pathsAt(file.text.indexOf("20", row)))
        assertEquals(listOf("tests/test_rows.by::test_number[twenty x]"), ParametersListUtil.parse(pathsAt(file.text.indexOf("20", row))!!))
        assertEquals("tests/test_rows.by::test_number", pathsAt(file.text.indexOf("def test_number")))
    }

    @Test
    fun `the pytest producer ignores a file with no tests`() = onEdt {
        val file = addTestFile("test_plain.by", "x = 1\n")
        val fromContext = producer<ByTestFromFileProducer>()
            .createConfigurationFromContext(contextFor(file))
        assertNull(fromContext, "the pytest producer should not fire where there is no test")
        assertNull(
            producer<ByTestFromFileProducer>().createConfigurationFromContext(ConfigurationContext(file)),
            "nor on the file as a whole",
        )
    }

    /**
     * Right-clicking a test file anywhere outside a test — its imports, or the file itself in the
     * project view — runs the whole file, rather than falling through to `by run tests.test_math`.
     */
    @Test
    fun `a test file outside any test is run whole`() = onEdt {
        val source =
            "import pytest\n\nclass TestA:\n    def test_one(self):\n        assert True\n\n" +
                "def outer():\n    def test_inner():\n        assert False\n\ndef test_top():\n    assert True\n"
        val file = addTestFile("tests/test_whole.by", source)
        for (context in listOf(contextFor(file), ConfigurationContext(file))) {
            val config = producer<ByTestFromFileProducer>().createConfigurationFromContext(context)
                ?.configuration as? ByTestConfiguration
            assertNotNull(config, "a test file should be runnable as a whole")
            assertEquals("tests/test_whole.by", config!!.options.paths)
        }
    }

    /**
     * A `def test_…` nested in a function is not a test pytest collects, whatever class came before
     * it — so a context inside it is inside the enclosing function, which is no test, and the file is
     * what runs.
     */
    @Test
    fun `a test nested in a function is not qualified with the class above it`() = onEdt {
        val source =
            "import pytest\n\nclass TestA:\n    def test_one(self):\n        assert True\n\n" +
                "def outer():\n    def test_inner():\n        assert False\n\ndef test_top():\n    assert True\n"
        val file = addTestFile("tests/test_nested.by", source)
        val element = file.findElementAt(source.indexOf("test_inner"))!!
        val config = producer<ByTestFromFileProducer>().createConfigurationFromContext(ConfigurationContext(element))
            ?.configuration as? ByTestConfiguration
        assertNotNull(config)
        assertEquals("tests/test_nested.by", config!!.options.paths)
    }

    @Test
    fun `gutter context on a test line resolves to a test config`() = onEdt {
        val file = addTestFile("test_thing.by", "def test_addition():\n    assert 1 + 1 == 2\n")
        val context = contextFor(file)
        val produced = RunConfigurationProducer.getProducers(project)
            .mapNotNull { it.createConfigurationFromContext(context)?.configuration }
        val testConfig = produced.filterIsInstance<ByTestConfiguration>().firstOrNull()
        assertNotNull(
            testConfig,
            "a .by test line should yield a test configuration; produced=${produced.map { it::class.simpleName }}",
        )
    }

    // ------------------------------------------------------------------
    // Precedence: run > check, and a file of tests is the test configuration's alone
    //
    // `by run` and `by check` both match every .by file. With nothing arbitrating, a context run
    // (Ctrl+Shift+R) offers a chooser — and that chooser labels entries by configuration *type*,
    // which is the same type for both factories, so it reads "basedpython" twice with no way to
    // tell them apart.
    // ------------------------------------------------------------------

    @Test
    fun `by run takes precedence over by check on a plain by file`() = onEdt {
        val file = addModule("pkg/app.by", "x = 1\n", "pkg.app")
        val context = contextFor(file)
        val run = producer<ByRunFromFileProducer>().createConfigurationFromContext(context)
        val check = producer<ByCheckFromFileProducer>().createConfigurationFromContext(context)
        assertNotNull(run, "by run should match a plain .by file")
        assertNotNull(check, "by check should also match it — that is the ambiguity")

        assertTrue(
            producer<ByRunFromFileProducer>().isPreferredConfiguration(run, check),
            "by run must be preferred over by check, or a context run is ambiguous",
        )
        assertTrue(
            producer<ByRunFromFileProducer>().shouldReplace(run!!, check!!),
            "by run must replace by check, or the platform shows an unreadable chooser",
        )
    }

    @Test
    fun `precedence between run and check is not mutual`() = onEdt {
        val file = addModule("pkg/other.by", "x = 1\n", "pkg.other")
        val context = contextFor(file)
        val run = producer<ByRunFromFileProducer>().createConfigurationFromContext(context)
        val check = producer<ByCheckFromFileProducer>().createConfigurationFromContext(context)
        assertFalse(
            producer<ByCheckFromFileProducer>().shouldReplace(check!!, run!!),
            "if check also displaced run, the winner would be arbitrary",
        )
    }

    // ------------------------------------------------------------------
    // Cross-factory scanning
    //
    // findExistingConfiguration scans by configuration *type*, and `by run`/`by build`/`by check`
    // share one. Each producer must narrow to its own configuration class, or the generic bridge
    // casts a sibling and throws ClassCastException on rerun.
    // ------------------------------------------------------------------

    /** Saves a real `by run` configuration, the way a first context run would. */
    private fun saveByRunConfiguration(): RunnerAndConfigurationSettings {
        val type = BasedPythonRunConfigurationType.getInstance()
        val settings = RunManager.getInstance(project)
            .createConfiguration("by run pkg.saved", type.runFactory)
        (settings.configuration as ByRunConfiguration).options.module = "pkg.saved"
        RunManager.getInstance(project).addConfiguration(settings)
        return settings
    }

    @Test
    fun `check producer does not choke on a saved by run configuration`() = onEdt {
        saveByRunConfiguration()
        val file = fixture.addFileToProject("pkg/saved.by", "x = 1\n")
        // Before the fix this threw:
        //   ByRunConfiguration cannot be cast to ByCheckConfiguration
        producer<ByCheckFromFileProducer>().findExistingConfiguration(contextFor(file))
    }

    @Test
    fun `run producer does not choke on a saved by check configuration`() = onEdt {
        val type = BasedPythonRunConfigurationType.getInstance()
        val settings = RunManager.getInstance(project)
            .createConfiguration("by check pkg/saved.by", type.checkFactory)
        (settings.configuration as ByCheckConfiguration).options.paths = "pkg/saved.by"
        RunManager.getInstance(project).addConfiguration(settings)

        val file = fixture.addFileToProject("pkg/saved2.by", "x = 1\n")
        producer<ByRunFromFileProducer>().findExistingConfiguration(contextFor(file))
    }

    /**
     * A file of tests is the test configuration's alone, so neither `by run` nor `by check` is ever
     * offered beside it — nor ranked against it, which is not enough (see the next test).
     */
    @Test
    fun `in a test file neither by run nor by check makes anything`() = onEdt {
        val file = addTestFile("test_chain.by", "def test_addition():\n    assert 1 + 1 == 2\n")
        model.rememberModuleNames(mapOf(file.virtualFile to "test_chain"))
        for (context in listOf(contextFor(file), ConfigurationContext(file))) {
            assertNotNull(producer<ByTestFromFileProducer>().createConfigurationFromContext(context))
            assertNull(producer<ByRunFromFileProducer>().createConfigurationFromContext(context))
            assertNull(producer<ByCheckFromFileProducer>().createConfigurationFromContext(context))
        }
    }

    /**
     * Until `by` has said which tests a file holds — the first moment after it is opened, and after
     * every edit — the test configuration cannot be made. `by run` used to be made instead, the only
     * producer that could answer, so the first Ctrl+Shift+R in a test ran the whole module (measured
     * in PyCharm 263.7528: three times out of three straight after an edit). Nothing is made until
     * `by` has answered; off the EDT the producers wait for it.
     */
    @Test
    fun `while by has not said which tests a file holds, nothing is made in it`() = onEdt {
        val text = "def test_addition():\n    assert 1 + 1 == 2\n"
        val file = fixture.addFileToProject("tests/test_pending.by", text)
        model.rememberModuleNames(mapOf(file.virtualFile to "tests.test_pending"))
        rememberStaged(file, "tests/test_pending.py")
        val context = ConfigurationContext(file.findElementAt(text.indexOf("assert"))!!)

        val configurations = PreferredProducerFind.getConfigurationsFromContext(context.location, context, true, false)

        assertEquals(emptyList<String>(), configurations.orEmpty().map { it.configuration.name })
    }

    /** With `by` switched off no test configuration is ever made, so there is nothing to wait for. */
    @Test
    fun `with by switched off by check is made in a file nothing has been said about`() = onEdt {
        val settings = dev.basedpython.pycharm.settings.BasedPythonSettings.getInstance(project)
        val before = settings.state.byEnabled
        settings.byEnabled = false
        try {
            val file = fixture.addFileToProject("pkg/off.by", "x = 1\n")
            assertNotNull(producer<ByCheckFromFileProducer>().createConfigurationFromContext(contextFor(file)))
        } finally {
            settings.state.byEnabled = before
        }
    }

    @Test
    fun `inside a test the platform's context run is the test alone, ahead of by run and by check`() = onEdt {
        val text = "def test_addition():\n    assert 1 + 1 == 2\n"
        val file = addTestFile("test_context.by", text)
        model.rememberModuleNames(mapOf(file.virtualFile to "test_context"))
        val context = ConfigurationContext(file.findElementAt(text.indexOf("assert"))!!)

        // the list Ctrl+Shift+R runs the first of, offering a chooser when it has more than one
        val configurations = PreferredProducerFind.getConfigurationsFromContext(context.location, context, true, false)

        assertEquals(listOf("pytest test_context.by::test_addition"), configurations?.map { it.configuration.name })
    }

    /**
     * Several nodes selected in a run's test tree, which now selects several ([ByTestConfiguration]'s
     * console), run by their node ids, as *Rerun Failed Tests* runs failed ones, in a copy of the run's
     * configuration: a case by its own id, where its location is its test's `def`, a test under a
     * selected file by the file, and with the root selected, what the run ran. The run's tree asks
     * with its first selected node's location, as `TestTreeView` gives it.
     */
    @Test
    fun `several nodes selected in a run's tree run by their node ids, in a copy of the run`() = onEdt {
        val text = "def test_addition():\n    assert 1 + 1 == 2\n"
        val file = addTestFile("tests/test_picked.by", text, staged = "tests/test_picked.py")
        val run = ByTestConfiguration(project, ByTestConfigurationType.getInstance().testFactory, "pytest tests")
        run.options.paths = "tests"
        run.options.extraArgs = "-x"
        val root = SMTestProxy.SMRootTestProxy()
        fun SMTestProxy.child(name: String, suite: Boolean, nodeId: String): SMTestProxy =
            SMTestProxy(name, suite, null, nodeId, false).also(::addChild)
        val suite = root.child("test_picked.py", suite = true, "tests/test_picked.py")
        val test = suite.child("test_addition", suite = true, "tests/test_picked.py::test_addition")
        val case = test.child("[a b]", suite = false, "tests/test_picked.py::test_addition[a b]")
        val other = root.child("test_other.py", suite = true, "tests/test_other.py")
        val location = PsiLocation.fromPsiElement(file.findElementAt(text.indexOf("test_addition"))!!)

        fun selecting(vararg proxies: SMTestProxy): ByTestConfiguration? {
            val data = SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, project)
                .add(Location.DATA_KEY, location)
                .add(Location.DATA_KEYS, Array(proxies.size) { location })
                .add(AbstractTestProxy.DATA_KEYS, arrayOf<AbstractTestProxy>(*proxies))
                .add(RunConfiguration.DATA_KEY, run)
                .build()
            val context = ConfigurationContext.getFromContext(data, ActionPlaces.UNKNOWN)
            assertTrue(context.containsMultipleSelection())
            return producer<ByTestFromFileProducer>().createConfigurationFromContext(context)?.configuration as? ByTestConfiguration
        }

        val picked = checkNotNull(selecting(case, other))
        assertEquals(listOf("tests/test_picked.py::test_addition[a b]", "tests/test_other.py"), ParametersListUtil.parse(picked.options.paths))
        assertEquals("pytest (2 selected)", picked.name)
        assertEquals("-x", picked.options.extraArgs, "the run's other options")
        assertEquals("tests/test_picked.py", selecting(suite, case)?.options?.paths)
        assertEquals("tests", selecting(root, case)?.options?.paths)
    }

    /** A run's test tree takes shift- and Cmd-clicks, where the platform's default selects one row. */
    @Test
    fun `a run's test tree selects several rows`() = onEdt {
        val configuration = ByTestConfiguration(project, ByTestConfigurationType.getInstance().testFactory, "pytest")
        val properties = configuration.testConsoleProperties(configuration, DefaultRunExecutor.getRunExecutorInstance(), null, projectPaths = true)
        try {
            assertEquals(TreeSelectionModel.DISCONTIGUOUS_TREE_SELECTION, properties.selectionMode)
        } finally {
            Disposer.dispose(properties)
        }
    }

    @Test
    fun `a directory runs every test file under it, each by its own path`() = onEdt {
        val text = "def test_addition():\n    assert 1 + 1 == 2\n"
        addTestFile("tests/test_a.by", text, staged = "tests/test_a.py")
        addTestFile("tests/unit/test_b.by", text, staged = "tests_unit/test_b.py")
        addPlainFile("tests/helpers.by", "x = 1\n")
        val directory = checkNotNull(fixture.psiManager.findDirectory(fixture.findFileInTempDir("tests")))
        val context = ConfigurationContext(directory)

        val test = producer<ByTestFromFileProducer>().createConfigurationFromContext(context)
        val configuration = test?.configuration as ByTestConfiguration

        assertEquals("tests/test_a.by tests/unit/test_b.by", configuration.options.paths)
        assertEquals("pytest in tests", configuration.name)
    }
}
