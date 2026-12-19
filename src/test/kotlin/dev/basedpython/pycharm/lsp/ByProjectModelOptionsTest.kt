package dev.basedpython.pycharm.lsp

import com.google.gson.JsonObject
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.env.ByEnvironmentKind
import dev.basedpython.pycharm.env.ByLaunch
import dev.basedpython.pycharm.run.withSourceRoots
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.ServerCapabilities
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * The IDE's exclusions and source roots, sent to `by` as `src.exclude` and `sourceRoots`
 * ([ByProjectModelOptions]), and how the exclusions are written in `by`'s glob syntax ([ByExcludePatterns]).
 *
 * Each pattern's spelling was checked against a real `by` 0.0.9 over LSP: with these patterns sent,
 * `workspace/diagnostic` left out `with space/`, `br[1]/`, `ünï/`, `..cache/`, `.hidden/`, `a+b(c)/` and
 * every `*_pb2.py`, and still reported `keep/` and `foo.py`, all nine reported with none sent.
 */
@TestFixtures
class ByProjectModelOptionsTest {

    private val fixture by codeInsightFixture()

    @TempDir
    lateinit var disk: Path

    @Test
    fun `an absolute path is written absolute, every character but a letter, digit, _, - and an inner dot escaped`() {
        val base = Paths.get("/somewhere/else")
        assertEquals("/home/me/p/generated", ByExcludePatterns.folder(Paths.get("/home/me/p/generated"), base))
        assertEquals("/home/me/p/with\\ space", ByExcludePatterns.folder(Paths.get("/home/me/p/with space"), base))
        assertEquals("/home/me/p/br\\[1\\]", ByExcludePatterns.folder(Paths.get("/home/me/p/br[1]"), base))
        assertEquals("/home/me/p/a\\+b\\(c\\)", ByExcludePatterns.folder(Paths.get("/home/me/p/a+b(c)"), base))
        assertEquals("/home/me/p/\\ü", ByExcludePatterns.folder(Paths.get("/home/me/p/ü"), base))
        assertEquals("/home/me/p/\\\uD83D\uDE00", ByExcludePatterns.folder(Paths.get("/home/me/p/\uD83D\uDE00"), base), "a code point, not two halves")
        assertEquals("/home/me/p/\\.hidden/x.y", ByExcludePatterns.folder(Paths.get("/home/me/p/.hidden/x.y"), base))
        assertEquals("/home/me/p/\\..cache", ByExcludePatterns.folder(Paths.get("/home/me/p/..cache"), base), "`..` starting a name is a parent to by")
        assertEquals("/home/me/p/\\*\\?\\!", ByExcludePatterns.folder(Paths.get("/home/me/p/*?!"), base))
    }

    @Test
    fun `what by's syntax cannot say is left out`() {
        assertNull(ByExcludePatterns.folder(Paths.get("/home/me/back\\slash"), null), "`\\\\` is refused")
        assertNull(ByExcludePatterns.folder(Paths.get("/"), null), "the root is no directory to name")
        // a relative path stands for one by cannot anchor, as a Windows one: said relative to where by runs
        assertEquals("generated/x", ByExcludePatterns.folder(Paths.get("p/generated/x"), Paths.get("p")))
        assertNull(ByExcludePatterns.folder(Paths.get("q/generated"), Paths.get("p")), "outside where by runs")
        assertNull(ByExcludePatterns.folder(Paths.get("p"), Paths.get("p")), "where by runs is no exclusion to name")
        assertNull(ByExcludePatterns.folder(Paths.get("p/x"), null))
    }

    @Test
    fun `an Exclude files entry names files anywhere below its content root, with only star and question mark wild`() {
        val root = Paths.get("/home/me/p")
        assertEquals("/home/me/p/**/*_pb2.py", ByExcludePatterns.names(root, "*_pb2.py", null))
        assertEquals("/home/me/p/**/tmp?", ByExcludePatterns.names(root, "tmp?", null))
        assertEquals("/home/me/p/**/a*b", ByExcludePatterns.names(root, "a**b", null), "`**` in a name is `*`")
        assertEquals("/home/me/p/**/\\[x\\]\\ y", ByExcludePatterns.names(root, "[x] y", null))
        assertEquals("/home/me/p/**/\\.log", ByExcludePatterns.names(root, ".log", null))
        assertNull(ByExcludePatterns.names(root, "a/b", null), "IntelliJ matches a name, never a path")
        assertNull(ByExcludePatterns.names(root, "", null))
    }

    @Test
    fun `by is sent the excluded directories and Exclude files entries of a content root on disk`() = onEdt {
        val root = directory(disk.resolve("project"))
        val generated = directory(disk.resolve("project/generated"))
        PsiTestUtil.addContentRoot(fixture.module, root)
        try {
            PsiTestUtil.addExcludedRoot(fixture.module, generated)
            ModuleRootModificationUtil.updateModel(fixture.module) { model ->
                model.contentEntries.single { it.file == root }.addExcludePattern("*_pb2.py")
            }
            val names = ByExcludePatterns.names(root.toNioPath(), "*_pb2.py", null)!!
            val folder = ByExcludePatterns.folder(generated.toNioPath(), null)!!
            assertTrue(names.endsWith("/**/*_pb2.py") && folder.endsWith("/generated"), "$names, $folder")
            assertEquals(listOf(names, folder).sorted(), excludeSent())
        } finally {
            PsiTestUtil.removeContentEntry(fixture.module, root)
        }
        assertEquals(null, excludeSent(), "nothing excluded, no src key")
    }

    @Test
    fun `a change to the exclusions restarts by once it has been started, and a change to nothing else does not`() = onEdt {
        val options = ByProjectModelOptions.getInstance(fixture.project)
        val root = directory(disk.resolve("other"))
        val generated = directory(disk.resolve("other/generated"))
        PsiTestUtil.addContentRoot(fixture.module, root)
        try {
            options.current()
            val before = options.restarts
            directory(disk.resolve("other/src")).let { PsiTestUtil.addSourceRoot(fixture.module, it) }
            assertEquals(before, options.restarts, "a source root changes nothing by is sent yet")
            PsiTestUtil.addExcludedRoot(fixture.module, generated)
            assertEquals(before + 1, options.restarts)
            options.current()
            PsiTestUtil.removeExcludedRoot(fixture.module, generated)
            assertEquals(before + 2, options.restarts)
        } finally {
            PsiTestUtil.removeContentEntry(fixture.module, root)
            options.current()
        }
    }

    @Test
    fun `an excluded directory that does not exist yet is sent once it does, which restarts by`() = onEdt {
        val options = ByProjectModelOptions.getInstance(fixture.project)
        val root = directory(disk.resolve("later"))
        PsiTestUtil.addContentRoot(fixture.module, root)
        try {
            ModuleRootModificationUtil.updateModel(fixture.module) { model ->
                model.contentEntries.single { it.file == root }.addExcludeFolder(root.url + "/generated")
            }
            assertEquals(null, excludeSent(), "nothing there yet to exclude")
            val before = options.restarts
            val generated = directory(disk.resolve("later/generated"))
            assertEquals(before + 1, options.restarts)
            assertEquals(listOf(ByExcludePatterns.folder(generated.toNioPath(), null)), excludeSent())
        } finally {
            PsiTestUtil.removeContentEntry(fixture.module, root)
            options.current()
        }
    }

    @Test
    fun `source roots go only to a by that said it takes them, which restarts by when what it said changes what it is sent`() = onEdt {
        val options = ByProjectModelOptions.getInstance(fixture.project)
        val root = directory(disk.resolve("rooted"))
        val lib = directory(disk.resolve("rooted/lib"))
        val tests = directory(disk.resolve("rooted/tests"))
        PsiTestUtil.addContentRoot(fixture.module, root)
        try {
            PsiTestUtil.addSourceRoot(fixture.module, lib)
            PsiTestUtil.addSourceRoot(fixture.module, tests, true)
            assertNull(sent()["sourceRoots"], "a by not known to take them is sent none: it would warn")
            val before = options.restarts

            options.heard(true)
            assertEquals(before + 1, options.restarts, "a by that takes them was started without them")
            assertEquals(listOf(lib.toNioPath().toString(), tests.toNioPath().toString()).sorted(), sent()["sourceRoots"])
            options.heard(true)
            assertEquals(before + 1, options.restarts, "it said the same and was sent them")

            PsiTestUtil.removeSourceRoot(fixture.module, tests)
            assertEquals(before + 2, options.restarts)
            assertEquals(listOf(lib.toNioPath().toString()), sent()["sourceRoots"])

            options.heard(false)
            assertEquals(before + 3, options.restarts, "a by that does not take them was sent them, and warned")
            assertNull(sent()["sourceRoots"])
        } finally {
            options.heard(false)
            PsiTestUtil.removeContentEntry(fixture.module, root)
            options.current()
        }
    }

    @Test
    fun `a by command is given the source roots after its subcommand, where that by takes the flag for it`() = onEdt {
        val root = directory(disk.resolve("flagged"))
        val lib = directory(disk.resolve("flagged/lib"))
        PsiTestUtil.addContentRoot(fixture.module, root)
        try {
            PsiTestUtil.addSourceRoot(fixture.module, lib)
            val takes = ByCommandFlags.ofPrinted("""{"run": {"sourceRoot": true, "inPlace": true}, "build": {"sourceRoot": false}}""")
            val run = listOf("run", "--in-place", "main", "--", "--flag")
            val path = lib.toNioPath().toString()

            assertEquals(listOf("run", "--source-root", path, "--in-place", "main", "--", "--flag"), withSourceRoots(fixture.project, run) { takes })
            assertEquals(listOf("build"), withSourceRoots(fixture.project, listOf("build")) { takes }, "this by's build does not take it")
            assertEquals(run, withSourceRoots(fixture.project, run) { ByCommandFlags.NONE }, "a by that says nothing")
            assertEquals(emptyList<String>(), withSourceRoots(fixture.project, emptyList()) { takes })
            assertNull(sent()["sourceRoots"], "the server's option stays gated on its own capability")
        } finally {
            PsiTestUtil.removeContentEntry(fixture.module, root)
            ByProjectModelOptions.getInstance(fixture.project).current()
        }
        val withoutRoots = withSourceRoots(fixture.project, listOf("run", "main")) { error("asking can start by, and a project without source roots has nothing to ask for") }
        assertEquals(listOf("run", "main"), withoutRoots, "no source roots, no flag")
    }

    @Test
    fun `a by takes source roots when its initialize answer says so under experimental`() {
        fun answer(experimental: Any?) = InitializeResult(ServerCapabilities().apply { this.experimental = experimental })
        assertTrue(ByProjectModelOptions.takesSourceRoots(answer(JsonObject().apply { addProperty("sourceRoots", true) })))
        assertFalse(ByProjectModelOptions.takesSourceRoots(answer(JsonObject().apply { addProperty("sourceRoots", false) })))
        assertFalse(ByProjectModelOptions.takesSourceRoots(answer(JsonObject().apply { addProperty("sourceRoots", "yes") })))
        assertFalse(ByProjectModelOptions.takesSourceRoots(answer(JsonObject())), "a by from before it")
        assertFalse(ByProjectModelOptions.takesSourceRoots(answer(null)))
        assertFalse(ByProjectModelOptions.takesSourceRoots(null))
    }

    private fun sent(): Map<*, *> {
        val launch = ByLaunch(Paths.get("/nonexistent/by"), emptyList(), emptyMap(), venvRoot = null, kind = ByEnvironmentKind.PATH)
        return ByLspServerDescriptor(fixture.project, launch, emptyList()).createInitializationOptions() as Map<*, *>
    }

    /** What the `by` descriptor's initialization options say for `configuration.src.exclude`. */
    private fun excludeSent(): Any? {
        val configuration = sent()["configuration"] as Map<*, *>
        return (configuration["src"] as Map<*, *>?)?.get("exclude")
    }

    private fun directory(path: Path): VirtualFile {
        Files.createDirectories(path)
        return WriteAction.computeAndWait<VirtualFile, RuntimeException> {
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
        }
    }
}
