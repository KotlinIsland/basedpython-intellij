package dev.basedpython.pycharm.run

import com.intellij.execution.configurations.RunConfigurationOptions
import com.intellij.util.xmlb.annotations.Transient
import dev.basedpython.pycharm.env.ByEnvironmentKind

/**
 * Common option fields shared by all `by` run configurations.
 * Persisted through the stored properties declared below: the serializer and `copyFrom` (and so
 * `clone()`) see only those, so a field kept anywhere else is lost on restart and on every clone.
 */
open class ByCommonOptions : RunConfigurationOptions() {
    private val workingDirProp = string("").provideDelegate(this, "workingDir")
    private val extraArgsProp = string("").provideDelegate(this, "extraArgs")
    private val pythonVersionProp = string("").provideDelegate(this, "pythonVersion")
    private val environmentProp = string("").provideDelegate(this, "environment")
    private val envVarsProp = map<String, String>().provideDelegate(this, "envVars")
    private val passParentEnvProp = property(true).provideDelegate(this, "passParentEnv")

    var workingDir: String
        get() = workingDirProp.getValue(this) ?: ""
        set(v) { workingDirProp.setValue(this, v) }
    var extraArgs: String
        get() = extraArgsProp.getValue(this) ?: ""
        set(v) { extraArgsProp.setValue(this, v) }
    var pythonVersion: String
        get() = pythonVersionProp.getValue(this) ?: ""
        set(v) { pythonVersionProp.setValue(this, v) }

    /**
     * Which environment source resolves `by`, as a [ByEnvironmentKind.id].
     *
     * Deliberately a `String` rather than the enum itself. The serializer converts values with
     * `toString()` and back with a strict name lookup, so an enum-typed property would persist the
     * *constant name* (ignoring [ByEnvironmentKind.id]) and, worse, would throw on any value it
     * cannot match — a configuration written by a newer plugin and opened by an older one would fail
     * to load rather than degrade. Round-tripping the id through [ByEnvironmentKind.fromId] keeps
     * unknown values falling back to [ByEnvironmentKind.AUTO].
     *
     * [ByEnvironmentKind.AUTO] persists as `""` so it matches the property default and adds no
     * `<option>` line to configurations that never changed it.
     */
    var environment: String
        get() = environmentProp.getValue(this) ?: ""
        set(v) { environmentProp.setValue(this, v) }

    /** [environment] as a kind. Not serialised — [environment] is the persisted form. */
    @get:Transient
    @set:Transient
    var environmentKind: ByEnvironmentKind
        get() = ByEnvironmentKind.fromId(environment)
        set(v) { environment = if (v == ByEnvironmentKind.AUTO) "" else v.id }

    var envVars: MutableMap<String, String>
        get() = envVarsProp.getValue(this)
        set(v) { envVarsProp.setValue(this, v) }
    var passParentEnv: Boolean
        get() = passParentEnvProp.getValue(this)
        set(v) { passParentEnvProp.setValue(this, v) }
}

/**
 * A run configuration that launches `by` with [ByCommonOptions] — so its `by`, directory and
 * environment can be reused by something acting on its behalf, such as the build before it.
 *
 * An interface rather than a list of classes so asking the question loads none of them: the test
 * configuration is built on the SM test runner, which may be absent.
 */
interface ByConfiguration {
    fun getOptions(): ByCommonOptions
}

class ByRunOptions : ByCommonOptions() {
    private val moduleProp = string("").provideDelegate(this, "module")
    private val programArgsProp = string("").provideDelegate(this, "programArgs")

    var module: String
        get() = moduleProp.getValue(this) ?: ""
        set(v) { moduleProp.setValue(this, v) }

    /**
     * Arguments for the program, which `by run` forwards as `sys.argv[1:]`.
     *
     * Separate from [ByCommonOptions.extraArgs] because they are a different thing said in the same
     * place: `extraArgs` is for `by run` itself, while these belong to whatever the module does with
     * them — and for a module with a `main` function that is its parameters, which is what
     * [dev.basedpython.pycharm.run.main.ByMainArgumentsDialog] fills in.
     */
    var programArgs: String
        get() = programArgsProp.getValue(this) ?: ""
        set(v) { programArgsProp.setValue(this, v) }

    private val envFilePathsProp = list<String>().provideDelegate(this, "envFilePaths")
    private val redirectInputProp = property(false).provideDelegate(this, "redirectInput")
    private val inputFileProp = string("").provideDelegate(this, "inputFile")
    private val emulateTerminalProp = property(false).provideDelegate(this, "emulateTerminal")
    private val terminalInRunProp = property(false).provideDelegate(this, "terminalInRun")
    private val runWithConsoleProp = property(false).provideDelegate(this, "runWithConsole")

    /**
     * `.env` files whose variables the program gets, beneath [envVars], which win over them — read
     * when the run starts, as the platform reads any configuration's ([ByRunConfiguration] is its
     * `EnvFilesOptions`).
     */
    var envFilePaths: MutableList<String>
        get() = envFilePathsProp.getValue(this)
        set(v) { envFilePathsProp.setValue(this, v) }

    /** Whether the program's standard input is [inputFile] rather than the console. */
    var redirectInput: Boolean
        get() = redirectInputProp.getValue(this)
        set(v) { redirectInputProp.setValue(this, v) }

    /** The file [redirectInput] reads from, relative to the working directory when not absolute. */
    var inputFile: String
        get() = inputFileProp.getValue(this) ?: ""
        set(v) { inputFileProp.setValue(this, v) }

    /**
     * Whether the program runs in a pseudo-terminal and its output in a terminal console, as `.py`'s
     * *Emulate terminal in output console*: what reads a key at a time, draws progress bars or asks
     * `isatty()` behaves as it does in a terminal.
     */
    var emulateTerminal: Boolean
        get() = emulateTerminalProp.getValue(this)
        set(v) { emulateTerminalProp.setValue(this, v) }

    /**
     * Whether a Run on this machine has a terminal as [emulateTerminal] gives it, and a debug session, or
     * a run on a target, which can have none, goes without: for a configuration made to be run by either.
     */
    var terminalInRun: Boolean
        get() = terminalInRunProp.getValue(this)
        set(v) { terminalInRunProp.setValue(this, v) }

    /**
     * Whether Run starts the module in a basedpython console — `by repl --module` — and leaves the
     * console open on its names, as `.py`'s *Run with Python Console*, rather than `by run`.
     */
    var runWithConsole: Boolean
        get() = runWithConsoleProp.getValue(this)
        set(v) { runWithConsoleProp.setValue(this, v) }

    private val compiledProp = property(false).provideDelegate(this, "compiled")

    /**
     * Whether `by run --compiled` compiles every module the program imports to a native extension
     * first, as `by compile` does, and runs on those. The module run stays interpreted, since running
     * one as `__main__` needs a code object, and a function the compiler declines runs as written, so
     * it changes speed and not behaviour. It needs a C toolchain and the interpreter's headers, and
     * `by run` takes it with no `--coverage`.
     */
    var compiled: Boolean
        get() = compiledProp.getValue(this)
        set(v) { compiledProp.setValue(this, v) }
}

class ByBuildOptions : ByCommonOptions()

/**
 * `by compile`'s options: the files it compiles to native CPython extension modules, where it writes
 * them, and its switches, each the flag of the same name.
 *
 * It takes no Python version: the extensions are built for the interpreter `by run` would pick, and
 * the python it writes beside them for the version the project declares, so
 * [ByCommonOptions.pythonVersion] is never set from its editor. Its lowering options (`--soundness`
 * and the like) are `by`'s own flags, in [ByCommonOptions.extraArgs].
 */
class ByCompileOptions : ByCommonOptions() {
    private val filesProp = string("").provideDelegate(this, "files")
    private val outputDirProp = string("").provideDelegate(this, "outputDir")
    private val verboseProp = property(false).provideDelegate(this, "verbose")
    private val emitCOnlyProp = property(false).provideDelegate(this, "emitCOnly")
    private val noAnyProp = property(false).provideDelegate(this, "noAny")
    private val requireNativeProp = property(false).provideDelegate(this, "requireNative")
    private val annotateProp = property(false).provideDelegate(this, "annotate")
    private val noVerifyInstallProp = property(false).provideDelegate(this, "noVerifyInstall")
    private val licenceRecheckProp = property(false).provideDelegate(this, "licenceRecheck")

    /** The files to compile, split as a shell would; blank compiles every `.by` and `.py` of the project. */
    var files: String
        get() = filesProp.getValue(this) ?: ""
        set(v) { filesProp.setValue(this, v) }

    /** `--out`: where the C and the extensions go; blank is `by`'s default, the project's `build`. */
    var outputDir: String
        get() = outputDirProp.getValue(this) ?: ""
        set(v) { outputDirProp.setValue(this, v) }

    /** `--verbose`: every function left to its interpreted definition, with the reason, as a diagnostic. */
    var verbose: Boolean
        get() = verboseProp.getValue(this)
        set(v) { verboseProp.setValue(this, v) }

    /** `--emit-c-only`: the generated C, with no C compiler run. */
    var emitCOnly: Boolean
        get() = emitCOnlyProp.getValue(this)
        set(v) { emitCOnlyProp.setValue(this, v) }

    /** `--no-any`: fails when a compiled function has a gradual type. */
    var noAny: Boolean
        get() = noAnyProp.getValue(this)
        set(v) { noAnyProp.setValue(this, v) }

    /** `--require-native`: fails when any function is left to its interpreted definition. */
    var requireNative: Boolean
        get() = requireNativeProp.getValue(this)
        set(v) { requireNativeProp.setValue(this, v) }

    /** `--annotate`: a `<module>.annotated` report beside the generated C. */
    var annotate: Boolean
        get() = annotateProp.getValue(this)
        set(v) { annotateProp.setValue(this, v) }

    /** `--no-verify-install`: leaves out the import-time check that each compiled class is the one installed. */
    var noVerifyInstall: Boolean
        get() = noVerifyInstallProp.getValue(this)
        set(v) { noVerifyInstallProp.setValue(this, v) }

    /** `--licence-recheck`: every call that skipped a lookup asks it again, and aborts when the answer differs. */
    var licenceRecheck: Boolean
        get() = licenceRecheckProp.getValue(this)
        set(v) { licenceRecheckProp.setValue(this, v) }
}

class ByCheckOptions : ByCommonOptions() {
    private val pathsProp = string("").provideDelegate(this, "paths")
    var paths: String
        get() = pathsProp.getValue(this) ?: ""
        set(v) { pathsProp.setValue(this, v) }
}
