package dev.basedpython.pycharm.run

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.RuntimeConfigurationWarning
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.run.coverage.refuseCompiled
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.jdom.Element
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * `by compile` as a run configuration, and `by run --compiled` as an option of `by run`'s: what each
 * puts on `by`'s command line, what survives being saved, and what each refuses.
 *
 * The flags are `by`'s, read from its `--help` at 376cd13e7b08, and `by` refuses a switch given twice
 * (*the argument '--verbose' cannot be used multiple times*, measured), so a switch the user also wrote
 * among `by`'s own flags is passed once.
 */
@TestFixtures
class ByCompileConfigurationTest {

    private val fixture by codeInsightFixture()

    private val type = BasedPythonRunConfigurationType()

    private fun compile(configure: ByCompileOptions.() -> Unit = {}) =
        ByCompileConfiguration(fixture.project, type.compileFactory, "compile").apply { options.configure() }

    private fun commandOf(configuration: ByTargetAwareConfiguration<*>): List<String> {
        val executor = DefaultRunExecutor.getRunExecutorInstance()
        val environment = ExecutionEnvironmentBuilder.create(fixture.project, executor, configuration).build()
        return (configuration.getState(executor, environment) as ByCommandLineState).buildCommand()
    }

    @Test
    fun `a blank configuration compiles the whole project`() = onEdt {
        assertEquals(listOf("compile"), commandOf(compile()))
    }

    /**
     * Everything that is `by`'s goes before the files, as it does for every subcommand; and no
     * `--min-version`, which `by compile` would refuse: it builds for the interpreter `by run` picks.
     */
    @Test
    fun `its fields are by compile's flags, ahead of the files, and no version is passed`() = onEdt {
        val configuration = compile {
            files = "src/pkg/main.by \"src/with space.py\""
            outputDir = "out/native"
            verbose = true
            emitCOnly = true
            noAny = true
            requireNative = true
            annotate = true
            noVerifyInstall = true
            licenceRecheck = true
            extraArgs = "--soundness none"
            pythonVersion = "3.12"
        }
        assertEquals(
            listOf(
                "compile", "--out", "out/native", "--verbose", "--emit-c-only", "--no-any", "--require-native",
                "--annotate", "--no-verify-install", "--licence-recheck", "--soundness", "none",
                "src/pkg/main.by", "src/with space.py",
            ),
            commandOf(configuration),
        )
    }

    @Test
    fun `a switch also written among by's flags is passed once`() = onEdt {
        val configuration = compile {
            verbose = true
            annotate = true
            extraArgs = "--verbose"
        }
        assertEquals(listOf("compile", "--annotate", "--verbose"), commandOf(configuration))
    }

    @Test
    fun `its options survive being written and read back, and a clone`() = onEdt {
        val original = compile {
            files = "a.by b.py"
            outputDir = "out"
            verbose = true
            emitCOnly = true
            noAny = true
            requireNative = true
            annotate = true
            noVerifyInstall = true
            licenceRecheck = true
        }
        val element = Element("configuration").also(original::writeExternal)
        val restored = compile().also { it.readExternal(JDOMUtil.load(JDOMUtil.write(element))) }
        val clone = original.clone() as ByCompileConfiguration
        for (copy in listOf(restored, clone)) {
            assertEquals(commandOf(original), commandOf(copy), JDOMUtil.write(element))
        }

        val untouched = JDOMUtil.write(Element("configuration").also(compile()::writeExternal))
        assertFalse(untouched.contains("option"), "a default configuration added option lines: $untouched")
    }

    private fun run(configure: ByRunOptions.() -> Unit) =
        ByRunConfiguration(fixture.project, type.runFactory, "run").apply {
            options.module = "app.main"
            options.configure()
        }

    /** `by run` forwards everything after the module to the program, so `--compiled` has to come before it. */
    @Test
    fun `by run's compiled option is --compiled, before the module`() = onEdt {
        // `--in-place` written, so the run's mode is decided without asking a server
        val configuration = run {
            compiled = true
            programArgs = "--name x"
            extraArgs = "--in-place"
        }
        assertEquals(listOf("run", "--compiled", "--in-place", "app.main", "--name", "x"), commandOf(configuration))
    }

    @Test
    fun `--compiled written among by's flags as well is passed once`() = onEdt {
        val configuration = run {
            compiled = true
            extraArgs = "--compiled --in-place"
        }
        assertEquals(listOf("run", "--compiled", "--in-place", "app.main"), commandOf(configuration))
    }

    /** `by run` refuses `--compiled` with `--coverage` (*cannot be used with*, measured): said first, and how to fix it. */
    @Test
    fun `coverage is refused for a compiled run, by the checkbox or by the flag`() = onEdt {
        for (compiledRun in listOf(run { compiled = true }, run { extraArgs = "--soundness none --compiled" })) {
            val refusal = assertThrows(ExecutionException::class.java) { refuseCompiled(compiledRun) }
            assertTrue(refusal.message!!.contains("Compile to native extensions"), refusal.message)
        }
        assertDoesNotThrow { refuseCompiled(run {}) }
        assertDoesNotThrow { refuseCompiled(compile { verbose = true }) }
    }

    /** `by repl --module` has no `--compiled`, so a console run would quietly not be compiled. */
    @Test
    fun `a compiled run with the console is warned that the console does not compile`() = onEdt {
        val configuration = run {
            compiled = true
            runWithConsole = true
        }
        assertThrows(RuntimeConfigurationWarning::class.java) { configuration.checkConsole() }
        assertDoesNotThrow { run { runWithConsole = true }.checkConsole() }
    }
}
