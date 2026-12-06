package dev.basedpython.pycharm.run.model

import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.platform.lsp.api.LspServerNotificationsHandler
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.platform.lsp.api.ProjectWideLspClientDescriptor
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.debug.dfa.ByDataFlowServer
import dev.basedpython.pycharm.lsp.ByExperimental
import dev.basedpython.pycharm.lsp.ByLspClient
import dev.basedpython.pycharm.lsp.ByLspServerSupportProvider
import dev.basedpython.pycharm.lsp.ext.ByRunModulesResponse
import dev.basedpython.pycharm.lsp.ext.ByTestCollectionOutput
import dev.basedpython.pycharm.lsp.ext.ByTestCollectionOutputParams
import dev.basedpython.pycharm.lsp.ext.ByCollectTestsParams
import dev.basedpython.pycharm.lsp.ext.ByTestFileReply
import dev.basedpython.pycharm.lsp.ext.ByTestItemReply
import dev.basedpython.pycharm.lsp.ext.ByTestItemsChangedParams
import dev.basedpython.pycharm.lsp.ext.ByTestItemsParams
import dev.basedpython.pycharm.lsp.ext.ByTestItemsResponse
import dev.basedpython.pycharm.run.test.ByTestCollection
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.settings.BasedPythonSettingsEffects
import dev.basedpython.pycharm.testFramework.AnsweringClient
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest
import org.eclipse.lsp4j.jsonrpc.services.ServiceEndpoints
import org.eclipse.lsp4j.services.LanguageServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * How the project's tests are kept current from `by/testItems`: which `testCollection` each `by` is
 * sent, what asks again — typing, a save, `by/testItemsChanged`, trust, Settings — and how answers that
 * come back out of order are put together. Against a fake `by` that answers as a test says.
 */
@TestFixtures
class ByTestItemsSyncTest {

    private val fixture by codeInsightFixture()

    private val model get() = ByProgramModel.getInstance(fixture.project)
    private val settings get() = BasedPythonSettings.getInstance(fixture.project)

    @TempDir
    lateinit var dir: Path

    @AfterEach
    fun reset() = onEdt {
        model.forgetAll()
        settings.testCollection = ByTestCollection.PYTEST
    }

    // ---- what each by is sent ---------------------------------------------------------------------

    /**
     * `by` 0.0.3, and main at `4220896d8`, answer a request naming `testCollection` with
     * `-32602 unknown field testCollection, expected uri` (measured): its params are
     * `deny_unknown_fields`. So a null must not reach the wire, as lsp4j writes it.
     */
    @Test
    fun `a request naming no collection carries no such field on the wire`() {
        val gson = MessageJsonHandler(emptyMap()).gson
        assertEquals("{}", gson.toJson(ByTestItemsParams()))
        assertEquals("""{"uri":"file:///t.py"}""", gson.toJson(ByTestItemsParams(uri = "file:///t.py")))
        assertEquals("""{"testCollection":"static"}""", gson.toJson(ByTestItemsParams(testCollection = "static")))
    }

    @Test
    fun `a by from before testCollection is sent none, and its answer is the tree`() = onEdt {
        val file = local("test_old.py")
        val by = fakeBy(notifies = false) { answered(projectOf(fileReply(file, "test_saved"))) }
        model.answerTestsWith(by)

        model.refreshTestsNow()

        assertNull(by.asked.single().testCollection)
        assertEquals(listOf("test_saved"), model.projectTests()?.byFile?.get(file)?.map { it.name })
        assertEquals(ByTestCollectionFacts(), model.projectTests()?.collection)
    }

    @Test
    fun `by is asked for pytest's collection by default, for its reading when Settings says, and never for pytest's untrusted`() = onEdt {
        val by = fakeBy(notifies = true) { answered(ByTestItemsResponse()) }
        model.answerTestsWith(by)

        model.refreshTestsNow()
        settings.testCollection = ByTestCollection.STATIC
        model.refreshTestsNow()
        settings.testCollection = ByTestCollection.PYTEST
        model.trustForTests(false)
        model.refreshTestsNow()
        model.trustForTests(true)
        model.refreshTestsNow()

        assertEquals(listOf("pytest", "static", "static", "pytest"), by.asked.map { it.testCollection })
    }

    @Test
    fun `the request matrix of setting, trust and server`() {
        for (chosen in ByTestCollection.entries) {
            for (trusted in listOf(true, false)) {
                assertNull(ByTestCollection.requested(chosen, trusted, takesIt = false), "a by that refuses the field")
            }
            assertEquals(ByTestCollection.STATIC, ByTestCollection.requested(chosen, trusted = false, takesIt = true))
            assertEquals(chosen, ByTestCollection.requested(chosen, trusted = true, takesIt = true))
        }
        assertEquals(ByTestCollection.PYTEST, ByTestCollection.of(null))
        assertEquals(ByTestCollection.PYTEST, ByTestCollection.of("from a newer plugin"))
        assertEquals(ByTestCollection.STATIC, ByTestCollection.of("static"))
    }

    @Test
    fun `the setting is pytest until chosen, and keeps what was chosen`() = onEdt {
        assertEquals(ByTestCollection.PYTEST, BasedPythonSettings.State().let { ByTestCollection.of(it.testCollection) })
        settings.testCollection = ByTestCollection.STATIC
        val saved = settings.state.copy()
        val loaded = BasedPythonSettings()
        loaded.loadState(saved)
        assertEquals(ByTestCollection.STATIC, loaded.testCollection)
    }

    // ---- typing, with a by that reads the text -----------------------------------------------------

    @Test
    fun `typing in a file of a by that reads the text asks for that file once typing stops, and takes its answer`() = onEdt {
        val file = local("test_typing.py")
        val by = fakeBy(notifies = false) { params ->
            answered(if (params.uri == null) projectOf(fileReply(file, "test_saved")) else projectOf(fileReply(file, "test_saved", "test_typed")))
        }
        model.answerTestsWith(by)
        model.refreshTestsNow()

        val lastEdit = TimeSource.Monotonic.markNow()
        var stopped = lastEdit
        repeat(5) {
            model.documentChanged(file)
            stopped = TimeSource.Monotonic.markNow()
            delay(20.milliseconds)
        }
        until { model.projectTests()?.byFile?.get(file)?.size == 2 }
        val waited = stopped.elapsedNow()

        assertTrue(waited >= ByProgramModel.TYPING_DEBOUNCE, "asked $waited after the last edit")
        delay(ByProgramModel.TYPING_DEBOUNCE * 2)
        val perFile = by.asked.filter { it.uri != null }
        assertEquals(1, perFile.size, "five edits in a burst are one request: ${by.asked}")
        assertEquals(by.descriptor.getFileUri(file), perFile.single().uri)
        assertNull(perFile.single().testCollection)
        assertEquals(listOf("test_saved", "test_typed"), model.projectTests()?.byFile?.get(file)?.map { it.name })
    }

    @Test
    fun `an edit cancels the request an earlier edit is still waiting on`() = onEdt {
        val file = local("test_overtaken.py")
        val stalled = CompletableFuture<ByTestItemsResponse?>()
        val perFile = CopyOnWriteArrayList<ByTestItemsParams>()
        val by = fakeBy(notifies = false) { params ->
            when {
                params.uri == null -> answered(projectOf(fileReply(file, "test_saved")))
                perFile.add(params) && perFile.size == 1 -> stalled
                else -> answered(projectOf(fileReply(file, "test_second")))
            }
        }
        model.answerTestsWith(by)
        model.refreshTestsNow()

        model.documentChanged(file)
        until { perFile.size == 1 }
        model.documentChanged(file)
        until { model.projectTests()?.byFile?.get(file)?.map { it.name } == listOf("test_second") }

        assertTrue(stalled.isCancelled, "the overtaken request was left running")
    }

    /**
     * The fake answers every request with what it holds as the request arrives, as `by` does, and the
     * test only holds an answer back. It must not hold back every request: the model sends project-wide
     * ones of its own — anything that finds no answer yet asks for one, half a second later — and one
     * the fake never answered left the model's refresh waiting and this test's count of requests off by
     * one (1 run in 4 of the full suite).
     */
    @Test
    fun `an older project-wide answer does not undo a newer answer about a file, nor the reverse`() = onEdt {
        val file = local("test_race.py")
        val tests = AtomicReference(listOf("test_saved"))
        val holdProject = AtomicReference<CompletableFuture<Unit>?>()
        val holdFile = AtomicReference<CompletableFuture<Unit>?>()
        val by = fakeBy(notifies = false) { params ->
            val answer = projectOf(fileReply(file, *tests.get().toTypedArray()))
            val hold = (if (params.uri == null) holdProject else holdFile).getAndSet(null)
            hold?.thenApply { answer } ?: answered(answer)
        }
        model.answerTestsWith(by)
        model.refreshTestsNow()
        // One the model asks for itself, landing anywhere in what follows.
        model.requestProjectRefresh()
        coroutineScope {
            // A project-wide request goes out, then one about the file; the file's comes back first.
            val stale = CompletableFuture<Unit>().also(holdProject::set)
            val staleRefresh = async { model.refreshTestsNow() }
            until { holdProject.get() == null }
            tests.set(listOf("test_saved", "test_typed"))
            model.documentChanged(file)
            until { model.projectTests()?.byFile?.get(file)?.size == 2 }
            stale.complete(Unit)
            staleRefresh.await()
            assertEquals(listOf("test_saved", "test_typed"), model.projectTests()?.byFile?.get(file)?.map { it.name })

            // A request about the file goes out, then a project-wide one; the project's comes back first.
            val older = CompletableFuture<Unit>().also(holdFile::set)
            model.documentChanged(file)
            until { holdFile.get() == null }
            tests.set(listOf("test_renamed"))
            model.refreshTestsNow()
            older.complete(Unit)
            delay(100.milliseconds)
            assertEquals(listOf("test_renamed"), model.projectTests()?.byFile?.get(file)?.map { it.name })
        }
    }

    // ---- a by that says when its tests change ------------------------------------------------------

    @Test
    fun `a by that says when its tests change is asked nothing on typing or a save`() = onEdt {
        val file = local("test_quiet.py")
        val by = fakeBy(notifies = true) { answered(projectOf(fileReply(file, "test_saved"))) }
        model.answerTestsWith(by)
        model.refreshTestsNow()

        model.documentChanged(file)
        model.filesChanged()
        delay(1.seconds)

        assertEquals(1, by.asked.size, "asked ${by.asked}")
    }

    @Test
    fun `a save asks a by that reads the text about the project again`() = onEdt {
        val by = fakeBy(notifies = false) { answered(ByTestItemsResponse()) }
        model.answerTestsWith(by)
        model.filesChanged()
        until { by.asked.isNotEmpty() }
        assertNull(by.asked.single().uri)
    }

    @Test
    fun `by testItemsChanged with a uri asks about that file, and without one about the project`() = onEdt {
        val file = local("test_notified.py")
        val by = fakeBy(notifies = true) { params ->
            answered(if (params.uri == null) projectOf(fileReply(file, "test_saved")) else projectOf(fileReply(file, "test_saved", "test_new")))
        }
        model.answerTestsWith(by)
        model.refreshTestsNow()
        val client = ByLspClient(fixture.project, nothingHandled())

        // As lsp4j hands it over, read off the wire.
        ServiceEndpoints.toEndpoint(client).notify("by/testItemsChanged", ByTestItemsChangedParams(by.descriptor.getFileUri(file)))
        until { model.projectTests()?.byFile?.get(file)?.size == 2 }
        assertEquals(by.descriptor.getFileUri(file), by.asked.last().uri)
        assertEquals("pytest", by.asked.last().testCollection)

        val before = by.asked.size
        client.testItemsChanged(ByTestItemsChangedParams())
        until { by.asked.size > before }
        assertNull(by.asked.last().uri)
    }

    /**
     * `by` sends `by/testItemsChanged` once its own collection has settled, so a wait of the plugin's own
     * only added to the tree's latency (measured with `by` from main at `4b6d1214b`: asked again 304 ms
     * after a file's notification and 506 ms after the project's).
     */
    @Test
    fun `a notification is asked about at once, not after a wait of the plugin's own`() = onEdt {
        val file = local("test_at_once.py")
        val by = fakeBy(notifies = true) { answered(projectOf(fileReply(file, "test_saved"))) }
        model.answerTestsWith(by)
        model.refreshTestsNow()

        for (uri in listOf(by.descriptor.getFileUri(file), null)) {
            val before = by.asked.size
            val notified = TimeSource.Monotonic.markNow()
            model.testItemsChanged(uri)
            until { by.asked.size > before }
            val waited = notified.elapsedNow()
            assertTrue(waited < 150.milliseconds, "asked about ${uri ?: "the project"} $waited after the notification")
            assertEquals(uri, by.asked.last().uri)
        }
    }

    @Test
    fun `notifications while a request is out are one more request after it, for a file and for the project`() = onEdt {
        val file = local("test_coalesced.py")
        for (perFile in listOf(true, false)) {
            val holds = CopyOnWriteArrayList<CompletableFuture<Unit>>()
            val answers = CopyOnWriteArrayList<CompletableFuture<ByTestItemsResponse?>>()
            val by = fakeBy(notifies = true) { params ->
                val reply = projectOf(fileReply(file, "test_saved"))
                if ((params.uri != null) != perFile) return@fakeBy answered(reply)
                CompletableFuture<Unit>().also(holds::add).thenApply { reply }.also(answers::add)
            }
            model.answerTestsWith(by)
            val asked = { by.asked.count { (it.uri != null) == perFile } }
            val uri = if (perFile) by.descriptor.getFileUri(file) else null

            model.testItemsChanged(uri)
            until { asked() == 1 }
            repeat(5) { model.testItemsChanged(uri) }
            // Longer than any wait the plugin ever had of its own, so a request it would send beside or
            // instead of the first has gone out by now.
            delay(800.milliseconds)
            assertEquals(1, asked(), "a second request went out beside the first")
            assertTrue(answers.none { it.isCancelled }, "the request out was cancelled, its answer thrown away")

            holds.single().complete(Unit)
            until { asked() == 2 }
            holds.last().complete(Unit)
            delay(800.milliseconds)
            assertEquals(2, asked(), "five notifications while the first was out are one more request")
            model.forgetAll()
        }
    }

    /**
     * While `by` had not yet answered about the project's tests, the tree read the model each time an
     * answer about modules came, which asked for both again: `by/runModules` went out every 500 ms, 24
     * times in the 12 s `by` took over its first `by/testItems` (measured with `by` from main at
     * `4b6d1214b`), and `by/testItems` a second time once it answered.
     */
    @Test
    fun `waiting for the first answer asks for nothing again`() = onEdt {
        val file = local("test_first.py")
        val hold = CompletableFuture<Unit>()
        val by = fakeBy(notifies = true) { hold.thenApply { projectOf(fileReply(file, "test_saved")) } }
        model.answerTestsWith(by)
        // What the tree does whenever the model says it changed: reads it.
        fixture.project.messageBus.connect(fixture.testRootDisposable).subscribe(ByProgramModel.CHANGED, Runnable { model.projectTests() })

        assertNull(model.projectTests())
        delay(2.seconds)

        assertEquals(1, by.askedModules.get(), "by/runModules asked while by/testItems was out")
        assertEquals(1, by.asked.size, "by/testItems asked while it was out: ${by.asked}")
        hold.complete(Unit)
        until { model.projectTests() != null }
        delay(1.seconds)
        assertEquals(1, by.askedModules.get())
        assertEquals(1, by.asked.size, "by/testItems asked again once it answered: ${by.asked}")
    }

    @Test
    fun `the notification is one lsp4j reads off the wire`() {
        val method = ServiceEndpoints.getSupportedMethods(ByLspClient::class.java)["by/testItemsChanged"]
        assertTrue(method?.isNotification == true, "lsp4j does not know by/testItemsChanged as a notification: $method")
        assertEquals(ByTestItemsChangedParams::class.java, method?.parameterTypes?.single())
    }

    @Test
    fun `an answer from pytest's collection says which files are unsaved, that it is collecting, and what it refused`() = onEdt {
        val file = local("test_collected.py")
        val other = local("test_other.py")
        val reply = ByTestItemsResponse(
            files = listOf(
                fileReply(file, "test_ok").copy(
                    source = "pytest",
                    unsaved = true,
                    tests = listOf(item("test_ok"), ByTestItemReply(name = "Error", kind = "error", message = "ImportError: nope")),
                ),
                fileReply(other, "test_static").copy(source = "static", unsaved = true),
            ),
            collecting = true,
            errors = listOf(JsonPrimitive("conftest.py: boom")),
        )
        model.answerTestsWith(fakeBy(notifies = true) { answered(reply) })

        model.refreshTestsNow()

        val tests = checkNotNull(model.projectTests())
        assertEquals(listOf("test_ok"), tests.byFile[file]?.walk()?.map { it.name }?.toList())
        assertEquals(setOf(file), tests.collection.unsaved)
        assertEquals(mapOf(file to listOf(ByTestFileError("ImportError: nope"))), tests.collection.fileErrors)
        assertEquals(listOf(ByTestTopError<VirtualFile>(null, "conftest.py: boom")), tests.collection.errors)
        assertTrue(tests.collection.collecting)
        assertNull(tests.collection.unavailable)
    }

    // ---- one cache of what by said ------------------------------------------------------------------

    /**
     * `by` collecting with pytest sends no `by/testItemsChanged` when an edit leaves a file unsaved, so the
     * gutter's request after the edit is the one that hears it (measured with `by` from main at
     * `34465044035d`: the tree was not marked for 8 s while that answer said `unsaved`).
     */
    @Test
    fun `what by says of a file the gutter asks about reaches the tree, unsaved and all`() = onEdt {
        val file = local("test_gutter.py")
        val by = fakeBy(notifies = true) { params ->
            val reply = fileReply(file, "test_saved").copy(source = "pytest", unsaved = params.uri != null)
            answered(projectOf(reply))
        }
        model.answerTestsWith(by)
        model.refreshTestsNow()
        assertEquals(emptySet<VirtualFile>(), model.projectTests()?.collection?.unsaved)

        val items = withContext(Dispatchers.IO) { model.testItems(file) }

        assertEquals(listOf("test_saved"), items?.map { it.name })
        assertEquals(by.descriptor.getFileUri(file), by.asked.last().uri)
        until { model.projectTests()?.collection?.unsaved == setOf(file) }
    }

    @Test
    fun `an answer about a file no project holds says nothing of pytest's collection`() = onEdt {
        val file = local("test_project.py")
        val outside = local("scratch.py")
        val by = fakeBy(notifies = true) { params ->
            answered(
                if (params.uri == null) projectOf(fileReply(file, "test_static")).copy(collectionUnavailable = "pytest is not installed")
                else ByTestItemsResponse(),
            )
        }
        model.answerTestsWith(by)
        model.refreshTestsNow()

        withContext(Dispatchers.IO) { model.testItems(outside) }

        assertTrue(by.asked.any { it.uri == by.descriptor.getFileUri(outside) }, "asked ${by.asked}")
        assertEquals("pytest is not installed", model.projectTests()?.collection?.unavailable)
    }

    /**
     * A file's own answer is held against its text, but pytest's collection of it changes when another
     * file does (measured: a `pytest_generate_tests` hook cut from three cases to two, and the open file
     * still offered to run 3 tests while the tree held 2).
     */
    @Test
    fun `a file's own answer the project's tests now say otherwise of is asked again`() = onEdt {
        val file = local("test_generated.py")
        val tests = AtomicReference(listOf("test_a", "test_b"))
        val by = fakeBy(notifies = true) { answered(projectOf(fileReply(file, *tests.get().toTypedArray()))) }
        model.answerTestsWith(by)
        model.refreshTestsNow()
        assertEquals(listOf("test_a", "test_b"), withContext(Dispatchers.IO) { model.testItems(file) }?.map { it.name })

        tests.set(listOf("test_a"))
        model.refreshTestsNow()
        val asked = by.asked.count { it.uri != null }

        assertEquals(listOf("test_a"), withContext(Dispatchers.IO) { model.testItems(file) }?.map { it.name })
        assertEquals(asked + 1, by.asked.count { it.uri != null }, "the file was not asked again: ${by.asked}")
        assertEquals(listOf("test_a"), model.projectTests()?.byFile?.get(file)?.map { it.name })
    }

    @Test
    fun `a file's own answer the project's tests agree with is kept`() = onEdt {
        val file = local("test_steady.py")
        val by = fakeBy(notifies = true) { answered(projectOf(fileReply(file, "test_a"))) }
        model.answerTestsWith(by)
        model.refreshTestsNow()
        withContext(Dispatchers.IO) { model.testItems(file) }
        model.refreshTestsNow()
        val asked = by.asked.count { it.uri != null }

        withContext(Dispatchers.IO) { model.testItems(file) }

        assertEquals(asked, by.asked.count { it.uri != null })
    }

    /**
     * `by` reads the disk, and a test module a tool outside the IDE made is one the VFS may not have heard
     * of yet (measured in a background IDE: answered about in 3.6 s, seen by the VFS in 9).
     */
    @Test
    fun `a file by answers about that the VFS has not heard of yet is in the tree`() = onEdt {
        val path = Files.writeString(dir.resolve("test_from_a_shell.py"), "def test_shell(): pass\n")
        assertNull(LocalFileSystem.getInstance().findFileByNioFile(path), "the VFS knew the file already")
        val reply = ByTestFileReply(uri = path.toUri().toString(), tests = listOf(item("test_shell")))
        model.answerTestsWith(fakeBy(notifies = true) { answered(projectOf(reply)) })

        model.refreshTestsNow()

        val held = model.projectTests()?.byFile.orEmpty().entries.singleOrNull()
        assertEquals(path.toRealPath().toString(), held?.key?.toNioPath()?.toRealPath()?.toString())
        assertEquals(listOf("test_shell"), held?.value?.map { it.name })
    }

    // ---- what asks for the whole tree again ---------------------------------------------------------

    @Test
    fun `the project becoming trusted asks for the tree again`() = onEdt {
        val by = fakeBy(notifies = true) { answered(ByTestItemsResponse()) }
        model.answerTestsWith(by)
        ApplicationManager.getApplication().messageBus.syncPublisher(TrustedProjectsListener.TOPIC).onProjectTrusted(fixture.project)
        until { by.asked.isNotEmpty() }
        assertEquals("pytest", by.asked.single().testCollection)
    }

    @Test
    fun `choosing the other collection in Settings asks for the tree again`() = onEdt {
        val by = fakeBy(notifies = true) { answered(ByTestItemsResponse()) }
        model.answerTestsWith(by)
        val before = BasedPythonSettingsEffects.snapshot(settings)
        settings.testCollection = ByTestCollection.STATIC
        BasedPythonSettingsEffects.announce(fixture.project, before)
        until { by.asked.isNotEmpty() }
        assertEquals("static", by.asked.single().testCollection)
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private fun local(name: String): VirtualFile =
        checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Files.writeString(dir.resolve(name), "")))

    private fun item(name: String) = ByTestItemReply(name = name, kind = "function", id = name)

    private fun fileReply(file: VirtualFile, vararg tests: String) =
        ByTestFileReply(uri = file.toNioPath().toUri().toString(), tests = tests.map(::item))

    private fun projectOf(vararg files: ByTestFileReply) = ByTestItemsResponse(files = files.toList())

    private fun answered(reply: ByTestItemsResponse?): CompletableFuture<ByTestItemsResponse?> = CompletableFuture.completedFuture(reply)

    private suspend fun until(timeout: Duration = 10.seconds, condition: () -> Boolean) {
        val start = TimeSource.Monotonic.markNow()
        while (!condition()) {
            check(start.elapsedNow() < timeout) { "not within $timeout" }
            delay(10.milliseconds)
        }
    }

    private fun nothingHandled(): LspServerNotificationsHandler =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(LspServerNotificationsHandler::class.java)) { _, _, _ -> null }
            as LspServerNotificationsHandler

    private fun fakeBy(notifies: Boolean, answer: (ByTestItemsParams) -> CompletableFuture<ByTestItemsResponse?>) =
        FakeTestItemsBy(fixture.project, notifies, answer = answer)

    /**
     * A `by` answering `by/testItems` with what [answer] says to each request, which it keeps in [asked],
     * and `by/runModules` with no modules, which it counts in [askedModules].
     */
    class FakeTestItemsBy(
        override val project: Project,
        notifies: Boolean,
        /** Answers `by/testCollectionOutput`; null for a `by` from before it, which has no such method. */
        private val output: ((ByTestCollectionOutputParams) -> CompletableFuture<ByTestCollectionOutput?>)? = null,
        /** Answers `by/collectTests`, which it then advertises; null for a `by` from before it. */
        private val collect: ((ByCollectTestsParams) -> CompletableFuture<ByTestItemsResponse?>)? = null,
        private val answer: (ByTestItemsParams) -> CompletableFuture<ByTestItemsResponse?>,
    ) : LspClient {
        val asked: MutableList<ByTestItemsParams> = CopyOnWriteArrayList()
        val askedOutput: MutableList<ByTestCollectionOutputParams> = CopyOnWriteArrayList()
        val askedCollect: MutableList<ByCollectTestsParams> = CopyOnWriteArrayList()
        val askedModules = AtomicInteger()

        override val initializeResult: InitializeResult = when {
            !notifies -> InitializeResult(ServerCapabilities())
            collect != null -> AnsweringClient.experimental(ByExperimental.TEST_ITEMS_CHANGED, ByExperimental.COLLECT_TESTS)
            else -> AnsweringClient.experimental(ByExperimental.TEST_ITEMS_CHANGED)
        }

        private val server = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ByDataFlowServer::class.java)) { _, method, args ->
            if (method.getAnnotation(JsonRequest::class.java)?.value == "by/runModules") {
                askedModules.incrementAndGet()
                return@newProxyInstance CompletableFuture.completedFuture(ByRunModulesResponse())
            }
            if (method.getAnnotation(JsonRequest::class.java)?.value == "by/testCollectionOutput") {
                val params = args!!.single() as ByTestCollectionOutputParams
                askedOutput += params
                return@newProxyInstance output?.invoke(params)
                    ?: CompletableFuture.failedFuture<ByTestCollectionOutput?>(
                        ResponseErrorException(ResponseError(ResponseErrorCode.MethodNotFound, "Unhandled method by/testCollectionOutput", null)),
                    )
            }
            if (method.getAnnotation(JsonRequest::class.java)?.value == "by/collectTests") {
                val params = args!!.single() as ByCollectTestsParams
                askedCollect += params
                return@newProxyInstance collect?.invoke(params)
                    ?: CompletableFuture.failedFuture<ByTestItemsResponse?>(
                        ResponseErrorException(ResponseError(ResponseErrorCode.MethodNotFound, "Unhandled method by/collectTests", null)),
                    )
            }
            check(method.getAnnotation(JsonRequest::class.java)?.value == "by/testItems") { "unexpected ${method.name}" }
            val params = args!!.single() as ByTestItemsParams
            asked += params
            answer(params)
        } as LanguageServer

        override val providerClass: Class<out LspIntegrationProvider> = ByLspServerSupportProvider::class.java
        override val descriptor = object : ProjectWideLspClientDescriptor(project, "fake by") {
            override fun isSupportedFile(file: VirtualFile): Boolean = true
        }
        override val state: LspServerState = LspServerState.Running

        override fun sendNotification(lsp4jSender: (LanguageServer) -> Unit) = Unit

        override suspend fun <Lsp4jResponse> sendRequest(lsp4jSender: (LanguageServer) -> CompletableFuture<Lsp4jResponse>): Lsp4jResponse? =
            lsp4jSender(server).await()

        override fun <Lsp4jResponse> sendRequestSync(timeoutMs: Int, lsp4jSender: (LanguageServer) -> CompletableFuture<Lsp4jResponse>): Lsp4jResponse? =
            lsp4jSender(server).get(timeoutMs.toLong(), TimeUnit.MILLISECONDS)

        override fun getDocumentIdentifier(file: VirtualFile) = TextDocumentIdentifier(descriptor.getFileUri(file))

        override fun invalidateServerResults() = Unit

        override fun getDocumentVersion(document: Document): Int = -1

        override fun nextDocumentVersion(document: Document): Int = -1
    }
}
