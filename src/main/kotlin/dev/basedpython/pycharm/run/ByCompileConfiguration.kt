package dev.basedpython.pycharm.run

import com.intellij.execution.Executor
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.util.execution.ParametersListUtil

/**
 * `by compile`: the project's `.by` and `.py` modules, or the files named, compiled to native CPython
 * extension modules.
 *
 * It writes into the tree `by build` writes, `build` by default, and writes all of what a build does
 * there as well, so the tree it leaves can be imported module by module. What it wrote is generated
 * for the same reason a build's output is ([dev.basedpython.pycharm.lsp.build.ByGeneratedFiles]).
 *
 * Its output goes to the run console, as a `by build` configuration's does, where the console's
 * filter links each `path:line:column`. It does not go to the Build window: that window reads a
 * build's diagnostics from `--output-format github`, and `by compile` takes no `--output-format`
 * (measured against `by` 376cd13e7b08, which refuses the flag and leaves `TY_OUTPUT_FORMAT` unread).
 */
class ByCompileConfiguration(project: Project, factory: ConfigurationFactory, name: String) :
    ByTargetAwareConfiguration<ByCompileOptions>(project, factory, name) {

    override fun getConfigurationEditor(): SettingsEditor<out RunConfigurationBase<ByCompileOptions>> =
        ByCompileSettingsEditor(project)

    override fun checkConfiguration() = checkBy()

    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState {
        refuseOnTarget(executor)
        val opts = options
        return object : ByCommandLineState(project, opts, environment) {
            override val subcommand = "compile"

            // the extensions are built for the interpreter `by run` picks, and the python beside them
            // for the version the project declares: `by compile` takes no version to say otherwise
            override val pythonVersionFlag: String? = null

            override fun optionFlags(): List<String> = compileFlags(opts) { notWrittenIn(it) }

            override fun buildSubcommandArgs(): List<String> =
                if (opts.files.isBlank()) emptyList() else ParametersListUtil.parse(opts.files)
        }
    }
}

/**
 * `by compile`'s flags for [options]' fields: `--out` and its switches. [notWritten] leaves out a
 * switch the user also wrote among `by`'s own flags; `--out` is left to `by` to refuse when it is
 * written in both, since it has three spellings.
 */
internal fun compileFlags(options: ByCompileOptions, notWritten: (List<String>) -> List<String> = { it }): List<String> {
    val switches = buildList {
        if (options.verbose) add("--verbose")
        if (options.emitCOnly) add("--emit-c-only")
        if (options.noAny) add("--no-any")
        if (options.requireNative) add("--require-native")
        if (options.annotate) add("--annotate")
        if (options.noVerifyInstall) add("--no-verify-install")
        if (options.licenceRecheck) add("--licence-recheck")
    }
    val out = options.outputDir.trim()
    return (if (out.isEmpty()) emptyList() else listOf("--out", out)) + notWritten(switches)
}
