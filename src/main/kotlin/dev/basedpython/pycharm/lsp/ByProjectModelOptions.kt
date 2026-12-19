package dev.basedpython.pycharm.lsp

import com.google.gson.JsonObject
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VirtualFile
import dev.basedpython.pycharm.lsp.reload.BasedPythonLspReloader
import org.eclipse.lsp4j.InitializeResult
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting

/**
 * What the IDE's project model says about a project's files that `by` would not otherwise know, sent
 * in its initialization options: the directories a user excluded (*Mark Directory as | Excluded*,
 * *Project Structure | Modules*) and the names a module's *Exclude files* field leaves out, as
 * `configuration.src.exclude`, and the source and test source roots, as `sourceRoots`.
 *
 * `by` decides which files are the project's and where its imports resolve, and without these it
 * checked, listed and edited files the IDE leaves out, and did not resolve from a root the IDE has:
 * with `generated/` excluded, `textDocument/references` named `generated/copy.py`, a rename would
 * have edited it, and `workspace/diagnostic` reported its errors; with `lib/` a sources root, `from
 * helper import helper` was `import-not-found` (measured with `by` 0.0.9).
 *
 * `src.exclude` is an option every `by` has. An editor's patterns come after the configuration
 * file's, so an exclusion here wins over a `!` re-include in `pyproject.toml`, as the IDE's mark does
 * in the IDE. Excluded is not unresolvable: an import of an excluded module still resolves, as it
 * does for a file `pyproject.toml` excludes. Only the model's own exclusions are sent: what a
 * [com.intellij.openapi.roots.impl.DirectoryIndexExcludePolicy] adds is computed, not marked, and
 * this plugin's own policy excludes `by`'s build directories, which are `by`'s answer already.
 *
 * `sourceRoots` are roots `by` adds to its own, configured or found from the project's layout, where
 * an editor's `environment.root` would replace them: a `src/` layout would lose `src`. A `by` from
 * before the option shows a warning for a key it does not know, so they are sent only to a `by` that
 * said it takes them, under `capabilities.experimental.sourceRoots` in its `initialize` answer. That
 * comes after the options were sent, so what the project's last `by` said is kept in the workspace
 * file, and a `by` that says something else than was kept is started again with the right options.
 *
 * `by` reads its options once, at start, so [pushIfChanged] restarts it when the roots change what
 * would be sent, the way [dev.basedpython.pycharm.inspections.rules.ByRuleConfiguration] does for
 * the inspection profile.
 */
@Service(Service.Level.PROJECT)
@State(name = "BasedPythonProjectModelOptions", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
internal class ByProjectModelOptions(private val project: Project) :
    SimplePersistentStateComponent<ByProjectModelOptions.Remembered>(Remembered()), Disposable {

    class Remembered : BaseState() {
        /** Whether the project's `by` said, the last time it started, that it takes `sourceRoots`. */
        var takesSourceRoots by property(false)
    }

    /** What is sent; [sourceRoots] empty where nothing is, a `by` that does not take them included. */
    data class Options(val exclude: List<String>, val sourceRoots: List<String>) {

        /** The top-level initialization options these add, beside `configuration`'s `src`. */
        val topLevel: Map<String, Any>
            get() = if (sourceRoots.isEmpty()) emptyMap() else mapOf(SOURCE_ROOTS to sourceRoots)
    }

    /** What the running `by` was started with; `null` before one started. */
    @Volatile
    private var sent: Options? = null

    private val restartsAsked = AtomicInteger()

    init {
        project.messageBus.connect(this).subscribe(
            ModuleRootListener.TOPIC,
            object : ModuleRootListener {
                override fun rootsChanged(event: ModuleRootEvent) = pushIfChanged()
            },
        )
    }

    /** What to send `by` now, remembered as what it was started with. */
    fun current(): Options = now().also { sent = it }

    /**
     * What a `by` that started answered [result], kept for its next start, and the servers restarted
     * when it changes what that `by` should have been sent. On the descriptor's listener's thread,
     * which holds no lock.
     */
    fun initialized(result: InitializeResult) = heard(takesSourceRoots(result))

    @VisibleForTesting
    fun heard(takes: Boolean) {
        if (state.takesSourceRoots != takes) state.takesSourceRoots = takes
        pushIfChanged()
    }

    /** Restarts the servers when what to send differs from what the running `by` was started with. */
    fun pushIfChanged() {
        if (project.isDisposed) return
        val before = sent ?: return
        if (now() == before) return
        restartsAsked.incrementAndGet()
        BasedPythonLspReloader.getInstance(project).onSettingsChanged()
    }

    /** How many times a change has restarted the servers, for tests. */
    @get:TestOnly
    val restarts: Int get() = restartsAsked.get()

    /**
     * The `--source-root` arguments for `by [command]`, one per source and test source root, where the
     * `by` that [flags] describe takes the flag for that command, and none where it does not. What a
     * program `by` starts imports from, so that a module the editor resolves from a source root is one
     * the program finds too. [flags] is asked only when the project has a source root, since asking it
     * can start `by`.
     */
    fun sourceRootArguments(command: String, flags: () -> ByCommandFlags): List<String> {
        val roots = now(gated = false).sourceRoots
        if (roots.isEmpty() || !flags().takes(command, ByCommandFlags.SOURCE_ROOT)) return emptyList()
        return roots.flatMap { listOf(ByCommandFlags.SOURCE_ROOT_FLAG, it) }
    }

    private fun now(gated: Boolean = true): Options = ReadAction.computeBlocking<Options, RuntimeException> {
        if (project.isDisposed) return@computeBlocking Options(emptyList(), emptyList())
        val base = ByServerRoots.workingDirectory(project)
        val exclude = sortedSetOf<String>()
        val sourceRoots = sortedSetOf<String>()
        for (module in ModuleManager.getInstance(project).modules) {
            val roots = ModuleRootManager.getInstance(module)
            for (entry in roots.contentEntries) {
                for (folder in entry.excludeFolders) {
                    localPath(folder.file)?.let { ByExcludePatterns.folder(it, base) }?.let(exclude::add)
                }
                val root = localPath(entry.file) ?: continue
                for (name in entry.excludePatterns) ByExcludePatterns.names(root, name, base)?.let(exclude::add)
            }
            // source and test source roots, as python puts both on its path
            for (file in roots.getSourceRoots(true)) localPath(file)?.let { sourceRoots.add(it.toString()) }
        }
        Options(exclude.toList(), if (state.takesSourceRoots || !gated) sourceRoots.toList() else emptyList())
    }

    /**
     * Where [file] is on disk. A directory that does not exist yet has no file and is left out: it
     * holds nothing to exclude, and the project model's roots change when it appears.
     */
    private fun localPath(file: VirtualFile?): Path? =
        file?.takeIf { it.isInLocalFileSystem }?.let { runCatching { it.toNioPath() }.getOrNull() }

    override fun dispose() = Unit

    companion object {
        /** The initialization option, and the `experimental` capability a `by` that takes it names. */
        const val SOURCE_ROOTS: String = "sourceRoots"

        /** Whether [result] says, under `capabilities.experimental`, that this `by` takes [SOURCE_ROOTS]. */
        fun takesSourceRoots(result: InitializeResult?): Boolean {
            val value = (result?.capabilities?.experimental as? JsonObject)?.get(SOURCE_ROOTS) ?: return false
            return value.isJsonPrimitive && value.asJsonPrimitive.isBoolean && value.asBoolean
        }

        fun getInstance(project: Project): ByProjectModelOptions = project.service()
    }
}

/**
 * The IDE's exclusions written as `by`'s `src.exclude` patterns: its portable globs, where a letter, a
 * digit, `_`, `-` and `.` are themselves, `/` separates, and any other character is escaped with `\`.
 *
 * Absolute where the path is (`/home/me/project/generated`), since an editor's relative pattern is
 * anchored at the server's working directory, not at a project's root, and a content root can be
 * outside that directory. A Windows path is not one `by` can anchor (`C:` is no glob), so there the
 * pattern is relative to [ByServerRoots.workingDirectory], which is where `by` runs, and an exclusion
 * outside that directory cannot be said. A path with a `\` in a name cannot be said either: the
 * syntax refuses `\\`.
 */
internal object ByExcludePatterns {

    /** The pattern for the excluded directory [path], or `null` where `by`'s syntax cannot say it. */
    fun folder(path: Path, base: Path?): String? = anchored(path, base)

    /**
     * The pattern for a content root's *Exclude files* entry [name] (`*.log`, `tmp?`): the files and
     * directories so named anywhere below [root]. IntelliJ matches the entry against a name, with `*`
     * and `?` its only wildcards.
     */
    fun names(root: Path, name: String, base: Path?): String? {
        if (name.isEmpty() || '/' in name || '\\' in name) return null
        val glob = buildString {
            var star = false
            var first = true
            name.codePoints().forEach { c ->
                when (c) {
                    // `**` inside a name is not a glob `by` takes, and in a name it means `*`
                    '*'.code -> if (!star) append('*')
                    '?'.code -> append('?')
                    else -> appendEscaped(c, first)
                }
                star = c == '*'.code
                first = false
            }
        }
        return anchored(root, base)?.let { "$it/**/$glob" }
    }

    private fun anchored(path: Path, base: Path?): String? {
        val absolute = path.root?.toString() == "/"
        val names = if (absolute) {
            path.normalize().map { it.toString() }
        } else {
            val within = base?.takeIf { path.startsWith(it) && path != it } ?: return null
            within.relativize(path).normalize().map { it.toString() }
        }
        if (names.isEmpty() || names.any { it.isEmpty() || '\\' in it || it == "." || it == ".." }) return null
        val joined = names.joinToString("/") { component ->
            buildString {
                var first = true
                component.codePoints().forEach { appendEscaped(it, first); first = false }
            }
        }
        return if (absolute) "/$joined" else joined
    }

    /**
     * The code point [c] as a glob matches it. A `.` starting a name is escaped too: `by` reads `..`
     * there as a parent directory, which its globs refuse, so a directory named `..cache` needs it.
     */
    private fun StringBuilder.appendEscaped(c: Int, first: Boolean) {
        val plain = c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code ||
            c == '_'.code || c == '-'.code || (c == '.'.code && !first)
        if (!plain) append('\\')
        appendCodePoint(c)
    }
}
