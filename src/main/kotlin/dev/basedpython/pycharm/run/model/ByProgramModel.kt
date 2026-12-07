package dev.basedpython.pycharm.run.model

import com.intellij.codeInsight.codeVision.CodeVisionHost
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.psi.PsiManager
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.messages.Topic
import dev.basedpython.pycharm.lsp.ByAnswer
import dev.basedpython.pycharm.lsp.ByExperimental
import dev.basedpython.pycharm.lsp.ByLateAnswers
import dev.basedpython.pycharm.lsp.ByLspLifecycleListener
import dev.basedpython.pycharm.lsp.ByLspServerSupportProvider
import dev.basedpython.pycharm.lsp.askBy
import dev.basedpython.pycharm.lsp.awaitBy
import dev.basedpython.pycharm.lsp.build.ByBuildOutputs
import dev.basedpython.pycharm.lsp.byServerFor
import dev.basedpython.pycharm.lsp.ext.ByCollectTestsParams
import dev.basedpython.pycharm.lsp.ext.ByEntryPointParams
import dev.basedpython.pycharm.lsp.ext.ByEntryPointResponse
import dev.basedpython.pycharm.lsp.ext.ByRunModulesParams
import dev.basedpython.pycharm.lsp.ext.ByRunModulesProjectReply
import dev.basedpython.pycharm.lsp.ext.ByServerExtensions
import dev.basedpython.pycharm.lsp.ext.ByTestCollectionOutputParams
import dev.basedpython.pycharm.lsp.ext.ByTestItemsParams
import dev.basedpython.pycharm.lsp.ext.ByTestItemsResponse
import dev.basedpython.pycharm.run.test.ByTestCollection
import dev.basedpython.pycharm.run.test.ByTestRunner
import dev.basedpython.pycharm.lang.dialect.BasedPythonSources
import dev.basedpython.pycharm.run.main.ByMainFunction
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.util.CoalescedPerKey
import dev.basedpython.pycharm.util.Debounced
import dev.basedpython.pycharm.util.DebouncedPerKey
import java.net.URI
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What `by` says about how this project's modules run and which tests they hold — the one place the
 * run and test features read it from.
 *
 * Every answer here is the server's: `by/entryPoint` for a module's `main` and `__main__` guards,
 * `by/testItems` for the tests pytest would collect, `by/runModules` for the name `by run` runs each
 * file under and the project's `run.main`, `by/buildOutput` for where `by run` stages a test file.
 * None of it is worked out from the source text.
 *
 * ## Who may wait, and who may not
 *
 * A request to the server is background-only, and some callers cannot wait even there. So there are
 * two ways to ask:
 *
 *  - [entryPoint], [testItems] and [mayHoldTests] **ask and wait** off the EDT — the line-marker
 *    pass, and the action system updating a run action, are cancellable background read actions
 *    (an edit cancels them), and the wait polls for that cancellation — and serve only what is
 *    already known on the EDT, starting a request behind the answer. However many ask about a
 *    revision of a file, they wait on one request, [PATIENCE] in all; an answer that comes after that
 *    has the file drawn again ([ByLateAnswers]).
 *  - [cachedEntryPoint], [moduleName], [projectTests], [stagedPath] and [configuredMain] **never
 *    wait**. They answer from what the last request said, and start one when nothing has been said
 *    yet.
 *
 * Per-file answers are held against the document's modification stamp, so an edit is never answered
 * with what the file said before it. Project-wide answers are refreshed a moment after the project's
 * files change on disk and whenever the server (re)starts; [CHANGED] says when they have.
 *
 * ## Keeping the project's tests current
 *
 * [projectTests] is put together from project-wide answers and per-file ones ([ByTestAnswers] says
 * which wins). What asks again depends on the `by`:
 *
 *  - one that advertises [ByExperimental.TEST_ITEMS_CHANGED] says when its answer changed, about a
 *    file or the project, and is asked again only then ([testItemsChanged]) and when it starts: not on
 *    a save, nor while typing. It is told which tree to give ([ByTestCollection]), and given pytest's
 *    collection only in a trusted project;
 *  - one that does not reads the text, whatever Settings chose, since it takes no `testCollection`.
 *    It is asked about the project when files change on disk, as before, and about a file a moment
 *    after an edit to it stops ([documentChanged], [TYPING_DEBOUNCE]), so the tree follows typing.
 */
@Service(Service.Level.PROJECT)
internal class ByProgramModel(private val project: Project, scope: CoroutineScope) : Disposable {

    /** What a file is asked about: its entry point, or its tests. */
    private data class Question(val kind: String, val file: VirtualFile)

    /** An answer about one file, and the revision of the file it was given for. */
    private class Stamped<T>(val stamp: Long, val value: T)

    /** Weak keys: a file that is gone takes its answers with it. */
    private val entryPoints: MutableMap<VirtualFile, Stamped<ByEntryPoint>> = ContainerUtil.createConcurrentWeakMap()
    private val testFiles: MutableMap<VirtualFile, Stamped<List<ByTestItem>>> = ContainerUtil.createConcurrentWeakMap()

    /**
     * What runs each file's tests, as the same `by/testItems` answer as [testFiles] said, kept and
     * forgotten with it: a runner is part of that answer, and the two must never disagree.
     */
    private val testFileRunners: MutableMap<VirtualFile, Stamped<ByTestRunner?>> = ContainerUtil.createConcurrentWeakMap()

    /** The requests about files that are out, one a question, so a stalled server is asked once. */
    private val asking = ByLateAnswers<Question>(scope + Dispatchers.IO, PATIENCE) { rehighlight(it.file) }

    @Volatile
    private var modules: ByRunModules? = null

    @Volatile
    private var tests: ByProjectTests? = null

    /** What [tests] is put together from. */
    private val testAnswers = ByTestAnswers<VirtualFile, ByTestFileAnswer, ByTestTopError<VirtualFile>>()

    /** How many [collectAgain] requests are waiting for their collection, which [tests] says as `collecting`. */
    private val collectsWaiting = AtomicInteger()

    /**
     * What a [collectAgain] collected while the tests are read from the text, which [tests] is until the
     * text's answer changes; null otherwise. See [collectAgain].
     */
    @Volatile
    private var collectedOnRequest: CollectedOnRequest? = null

    /** [tests] as pytest collected them on request, and the text's tests then, whose change ends it. */
    private class CollectedOnRequest(val tests: ByProjectTests, val textThen: Map<VirtualFile, List<ByTestItem>>)

    private val modulesRefresh = Debounced(scope, REFRESH_DEBOUNCE) { refreshModules() }
    private val testsRefresh = Debounced(scope, REFRESH_DEBOUNCE) { refreshTests() }

    /** One file's tests asked again, a moment after it was edited, of a `by` that does not say when they change. */
    private val testFileRefresh = DebouncedPerKey<VirtualFile>(scope, TYPING_DEBOUNCE) { refreshTestFile(it) }

    /** One file's tests asked again the moment `by` says they changed, one request at a time ([testItemsChanged]). */
    private val testFileNotified = CoalescedPerKey<VirtualFile>(scope) { refreshTestFile(it) }

    /** The server the project-wide answers are asked of, when a test says which. */
    @Volatile
    private var testsClientForTests: LspClient? = null

    /** Whether the project is trusted, when a test says: a headless IDE trusts every project. */
    @Volatile
    private var trustedForTests: Boolean? = null

    init {
        project.messageBus.connect(this).subscribe(
            ByLspLifecycleListener.TOPIC,
            object : ByLspLifecycleListener {
                /** A restarted server is a new project database; what the old one said may no longer hold. */
                override fun serverInitialized(serverName: String) {
                    if (serverName != BY_SERVER) return
                    asking.clear()
                    entryPoints.clear()
                    testFiles.clear()
                    testFileRunners.clear()
                    requestProjectRefresh()
                }
            },
        )
        // Pytest's collection waits for trust, and the tree is asked for again when it comes.
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(
            TrustedProjectsListener.TOPIC,
            object : TrustedProjectsListener {
                override fun onProjectTrusted(project: Project) {
                    if (project == this@ByProgramModel.project) testCollectionChanged()
                }

                override fun onProjectUntrusted(project: Project) {
                    if (project == this@ByProgramModel.project) testCollectionChanged()
                }
            },
        )
    }

    // ------------------------------------------------------------------------------------------
    // Entry points
    // ------------------------------------------------------------------------------------------

    /**
     * How [file] runs, as it stands right now; null while that is not known.
     *
     * Waits for the server off the EDT; on it, serves only an answer already held for this revision.
     */
    fun entryPoint(file: VirtualFile): ByEntryPoint? =
        stamped(entryPoints, file) ?: asked(ENTRY_POINT, file, wait = mayWait(), ask = ::askEntryPoint)

    /** What [entryPoint] already knows about [file] at its current revision, without asking. */
    fun cachedEntryPoint(file: VirtualFile): ByEntryPoint? =
        stamped(entryPoints, file) ?: run { asked(ENTRY_POINT, file, wait = false, ask = ::askEntryPoint); null }

    /**
     * The command line of the module a `by run` configuration names — [module], or the project's
     * `run.main` when it is blank — or null when that module has no `main` to fill in.
     *
     * Background only: this resolves the name and reads the file behind it, and waits for both.
     */
    fun mainFor(module: String): ByMainFunction? {
        check(!ApplicationManager.getApplication().isDispatchThread) { "asks the server; not on the EDT" }
        val client = anyClient() ?: return null
        val reply = client.askBy("by/runModules", REQUEST_TIMEOUT_MS) {
            (it as ByServerExtensions).runModules(ByRunModulesParams(module.trim().ifBlank { null }))
        }.value ?: return null
        val project = reply.projects.firstOrNull() ?: return null
        val target = if (module.isBlank()) project.main else project.requested
        val file = target?.uri?.let(::fileAt) ?: return null
        return entryPoint(file)?.commandLine
    }

    /**
     * [mainFor], from whichever thread: on the EDT it waits under a modal, cancellable progress named
     * [title] — for a caller that has just been clicked and has nothing to show until it knows —
     * and elsewhere it simply waits.
     */
    fun mainForWaiting(module: String, title: String): ByMainFunction? {
        if (!ApplicationManager.getApplication().isDispatchThread) return mainFor(module)
        return ProgressManager.getInstance().runProcessWithProgressSynchronously(
            ThrowableComputable<ByMainFunction?, RuntimeException> { mainFor(module) },
            title,
            true,
            project,
        )
    }

    private suspend fun askEntryPoint(client: LspClient, file: VirtualFile, stamp: Long): ByEntryPoint? {
        val answer = client.awaitBy("by/entryPoint", ANSWER_TIMEOUT_MS) {
            (it as ByServerExtensions).entryPoint(ByEntryPointParams(client.descriptor.getFileUri(file)))
        }
        val found = when (answer) {
            is ByAnswer.Answer -> ByEntryPoint.of(answer.value)
            // No project holds the file: it runs as nothing, which is an answer worth keeping.
            ByAnswer.None -> ByEntryPoint.of(ByEntryPointResponse())
            // Not remembered: nobody answering is not the same as the file having no entry point.
            ByAnswer.Failed -> return null
        }
        entryPoints[file] = Stamped(stamp, found)
        return found
    }

    // ------------------------------------------------------------------------------------------
    // Tests
    // ------------------------------------------------------------------------------------------

    /** The tests [file] holds as it stands right now; null while that is not known. */
    fun testItems(file: VirtualFile): List<ByTestItem>? =
        stamped(testFiles, file) ?: asked(TEST_ITEMS, file, testsClientForTests, wait = mayWait(), ask = ::askTestItems)

    /**
     * What `by` says runs [file]'s tests: the answer [testItems] holds for the file as it stands, else
     * the project-wide one; null when neither says, which a `by` from before the field never does.
     * Never waits.
     */
    fun testRunner(file: VirtualFile): ByTestRunner? = stamped(testFileRunners, file) ?: tests?.runners?.get(file)

    /**
     * Whether a run from a context in [file] is the test configuration's to make: [file] is a `.by`
     * file that holds tests, or one `by` has not yet said holds none. The `by run` and `by check`
     * producers make nothing there.
     *
     * Not yet known counts. The test configuration cannot be made before `by` has said where the
     * tests are, and a producer that cannot answer is simply absent from the platform's choice — so
     * while the test producer waited, `by run` was the only answer, and the first Ctrl+Shift+R in a
     * test of a freshly opened file, or straight after an edit to one, ran the whole module instead
     * of the test. Leaving the context unanswered until `by` has spoken makes that run nothing
     * rather than the wrong thing; off the EDT, where the action system asks, it waits for the
     * answer instead.
     *
     * A file `by` serves only, as the test producer's are: `.by`, and a `.py` treated as basedpython; a
     * `.py` the Python plugin owns is its pytest configuration's to run. And never while `by` is switched
     * off for the project, where no test configuration is ever made.
     */
    fun mayHoldTests(file: VirtualFile): Boolean {
        if (!BasedPythonSources.isOwnedSource(file) || !BasedPythonSettings.getInstance(project).byEnabled) return false
        return testItems(file)?.isEmpty() != true
    }

    /**
     * The tests of every file of the project, as of the last project-wide answer; null before there
     * has been one. Never waits.
     */
    fun projectTests(): ByProjectTests? = tests ?: run { askUnanswered(); null }

    /**
     * Whether the project's tests are being asked for: a request is out, or about to be. False before
     * any has been asked for and after one came to nothing, such as one to a `by` that was not running.
     */
    val askingForTests: Boolean get() = testsRefresh.isBusy

    /**
     * What the last collection of the project holding [at] wrote, as `by/testCollectionOutput` answers;
     * [at] a file or directory of it, the uri always sent (see [ByServerExtensions.testCollectionOutput]).
     * Waits for `by`: off the EDT.
     */
    suspend fun testCollectionOutput(at: VirtualFile): ByCollectionOutputAnswer {
        val client = testsClient() ?: return ByCollectionOutputAnswer.NotRunning
        var unknown = false
        val answer = client.awaitBy("by/testCollectionOutput", OUTPUT_TIMEOUT_MS, unknown = { unknown = true }) {
            (it as ByServerExtensions).testCollectionOutput(ByTestCollectionOutputParams(client.descriptor.getFileUri(at)))
        }
        return when (answer) {
            is ByAnswer.Answer -> ByCollectionOutputAnswer.Wrote(answer.value)
            ByAnswer.None -> ByCollectionOutputAnswer.NoneYet
            ByAnswer.Failed -> if (unknown) ByCollectionOutputAnswer.Unsupported else ByCollectionOutputAnswer.NotAnswered
        }
    }

    /**
     * The path pytest names [file] by when it collects the tree `by run` stages ([stagedPath]), as of
     * the last `by/buildOutput` answer about it; null when there has been none, or it places no
     * source. Never waits.
     *
     * The answer is asked for each test file whenever the project-wide answers are refreshed, and for
     * every `.by` file an editor opens ([ByBuildOutputs.warm]).
     */
    fun stagedPath(file: VirtualFile): String? = ByBuildOutputs.getInstance(project).cached(file)?.stagedPath

    /** The test file `by run` stages at [path] — the inverse of [stagedPath]. Never waits. */
    fun stagedFile(path: String): VirtualFile? =
        (tests?.byFile?.keys.orEmpty().asSequence() + testFiles.keys.asSequence())
            .firstOrNull { it.isValid && stagedPath(it) == path }

    private suspend fun askTestItems(client: LspClient, file: VirtualFile, stamp: Long): List<ByTestItem>? =
        askTestFile(client, file, stamp)?.items

    /**
     * `by/testItems` about [file] at revision [stamp], held for that revision; null when it could not
     * be asked. A file no project holds has no tests.
     *
     * Whoever asked, the gutter or a notification, the answer goes into [projectTests] too, unless
     * something newer about the file came first: it is the newest word on the file, and the tree has no
     * other way to hear it. A `by` collecting with pytest says nothing when an edit leaves a file
     * `unsaved` — it sends `by/testItemsChanged` once a collection changed its answer, and for an edit
     * only while it reads the text — so the gutter's request after an edit was the only one to learn it,
     * and the tree never marked the file (measured with `by` from main at `34465044035d`: no
     * notification in 8 s after a test was typed into an unsaved file, whose answer said `unsaved`).
     * The answer's status counts only when it says something about the file: `by` answers a file no
     * project holds with no files and no `collecting`.
     */
    private suspend fun askTestFile(client: LspClient, file: VirtualFile, stamp: Long): ByTestFileAnswer? {
        val issued = testAnswers.issue()
        val answer = client.awaitBy("by/testItems", ANSWER_TIMEOUT_MS) {
            (it as ByServerExtensions).testItems(ByTestItemsParams(client.descriptor.getFileUri(file), collectionFor(client)))
        }
        val found = when (answer) {
            is ByAnswer.Answer -> answer.value.files.firstOrNull()?.let(ByTestFileAnswer::of) ?: ByTestFileAnswer.NONE
            ByAnswer.None -> ByTestFileAnswer.NONE
            ByAnswer.Failed -> return null
        }
        testFileRunners[file] = Stamped(stamp, found.runner)
        testFiles[file] = Stamped(stamp, found.items)
        val status = answer.value?.takeIf { it.files.isNotEmpty() }?.status()
        if (testAnswers.file(issued, file, found, status)) testsChanged()
        return found
    }

    /**
     * Takes what an edit to [file] did to the project's tests, a moment after it stops: asked of a `by`
     * that reads the text, which does not say when that changed. A no-op for a `by` that says, and
     * before the project's tests are known at all. Called for every edit of every document, so it
     * asks nothing: a file `by` does not serve is dropped when the moment comes.
     */
    fun documentChanged(file: VirtualFile) {
        if (tests == null) return
        val client = testsClient() ?: return
        if (ByExperimental.advertises(client, ByExperimental.TEST_ITEMS_CHANGED)) return
        testFileRefresh.request(file)
    }

    /**
     * `by/testItemsChanged`: what `by` answers about [uri]'s tests changed, or with none, about the
     * project's. Any thread.
     *
     * Asked again at once, with no wait of its own: `by` sends this once its collection has settled, so
     * a wait here only added to the time the tree took to follow. From `4b2da6a42` on it also sends one
     * without a uri as a collection becomes due, a save among what asks for one, and the answer asked
     * then says `collecting`, so the tree says so until the one sent as it ends (measured in the sandbox:
     * *collecting…* 90 ms after a save, the notification and the answer within 7 ms of it, and gone
     * as the collection ended, 4.8 s on, three `by/testItems` in all: no loop) (measured with `by` from main at
     * `4b6d1214b`: 304 ms after a file's notification and 506 ms after the project's, of 1.19 s from a
     * save to the tree). Still one request at a time for a file, and one for the project: a
     * notification while it is out asks once more after it, however many come.
     */
    fun testItemsChanged(uri: String?) {
        val file = uri?.let(::fileAt)
        if (file == null) testsRefresh.request(Duration.ZERO) else testFileNotified.request(file)
    }

    /**
     * *Collect Again* in the *basedpython Tests* window: `by/collectTests` with no `uri`, so every project
     * of `by`'s is collected, as the window shows every project's tests and the answer is then what a
     * project-wide `by/testItems` answers. Suspends until that collection has finished, with no time
     * limit, as `by` sets none: cancelling the caller cancels the request (the platform sends
     * `$/cancelRequest`). Any thread.
     *
     * While it waits [projectTests] says `collecting`. Where the tests are pytest's, a `by` from
     * `4b2da6a42` on says so itself: `by/testItemsChanged` comes as the collection is asked for, and the
     * project's `by/testItems` asked then says `collecting` (measured: 1 ms after the request). This one
     * says it all the same, as `by`'s own `collecting` stays false in static mode, and a `by` before that
     * tells of a collection only as it ends. `by/testItemsChanged` comes as the collection ends, before the
     * answer, so the tree has the new collection either way. Where the tests are pytest's the answer is taken as any project-wide
     * answer. Where they are the text's, `by` runs this one collection and goes on reading the text, so
     * the answer, pytest's tests, is [projectTests] until the text's answer next changes (an edit that
     * changes a file's tests, a file added or removed), Settings choose the other collection, or another
     * Collect Again answers: as the CLI collection did, which stood until the static model next changed.
     * A `RequestFailed`, `by`'s queue full, keeps the collection, so the tests are asked again.
     * Stopped, it asks them again too, as `by` goes on collecting where they are pytest's and says so.
     *
     * A `by` that does not advertise it is asked `by/testItems` again, and nothing is collected.
     */
    suspend fun collectAgain() {
        val client = testsClient() ?: return
        if (!ByExperimental.advertises(client, ByExperimental.COLLECT_TESTS)) {
            testFileRefresh.cancelAll()
            testFileNotified.cancelAll()
            testsRefresh.request(Duration.ZERO)
            return
        }
        collectsWaiting.incrementAndGet()
        testsChanged()
        try {
            val answer = client.awaitBy("by/collectTests", Long.MAX_VALUE) {
                (it as ByServerExtensions).collectTests(ByCollectTestsParams())
            }
            when (answer) {
                is ByAnswer.Answer -> takeCollected(client, answer.value)
                ByAnswer.None -> Unit
                ByAnswer.Failed -> testsRefresh.request(Duration.ZERO)
            }
        } catch (e: CancellationException) {
            // Stopped: `by` goes on collecting where the tests are pytest's, and its `by/testItems` says
            // so. A `by` from 4b2da6a42 on told of this collection as it was asked for, and the answer
            // held says so already; one before it tells of a collection only as it ends, and the answer
            // held said nothing of it (measured with 69ec4b6c6: the window read not collecting from the
            // moment it was stopped until that collection ended, 3.6 s later; asked again, it read
            // collecting until then).
            testsRefresh.request(Duration.ZERO)
            throw e
        } finally {
            collectsWaiting.decrementAndGet()
            testsChanged()
        }
    }

    /** What a [collectAgain] answered: see there. */
    private suspend fun takeCollected(client: LspClient, reply: ByTestItemsResponse) {
        val issued = testAnswers.issue()
        val (files, topErrors) = taken(reply)
        if (collectionFor(client) == ByTestCollection.STATIC.id) {
            val collected = projectTestsOf(files, reply.status(), topErrors)
            collectedOnRequest = CollectedOnRequest(
                collected.copy(collection = collected.collection.copy(onRequest = true)),
                textTests(testAnswers.snapshot()),
            )
        } else {
            collectedOnRequest = null
            testAnswers.project(issued, files, reply.status(), topErrors)
            forgetStaleFileAnswers()
        }
        testsChanged()
    }

    /** Settings chose the other collection, or the project's trust changed: the whole tree is asked again. */
    fun testCollectionChanged() {
        if (collectedOnRequest != null) {
            collectedOnRequest = null
            testsChanged()
        }
        testFileRefresh.cancelAll()
        testFileNotified.cancelAll()
        testsRefresh.request()
    }

    /**
     * Asks about [file]'s tests, puts the answer into [projectTests] if nothing newer came first, and
     * draws the file again when its icons were drawn from another answer: nothing else asks the
     * daemon again, as the text did not change.
     */
    private suspend fun refreshTestFile(file: VirtualFile) {
        if (!file.isValid) return
        val client = testsClientForTests ?: byServerFor(project, file) ?: return
        val before = testFiles[file]?.value
        val found = askTestFile(client, file, stampOf(file)) ?: return
        if (found.items != before) rehighlightSoon(file)
    }

    /**
     * What `testCollection` a request to [client] says: nothing to a `by` that refuses the field, and
     * never pytest in a project that is not trusted, since collecting runs the project's code.
     */
    private fun collectionFor(client: LspClient): String? = ByTestCollection.requested(
        chosen = BasedPythonSettings.getInstance(project).testCollection,
        trusted = trustedForTests ?: TrustedProjects.isProjectTrusted(project),
        takesIt = ByExperimental.advertises(client, ByExperimental.TEST_ITEMS_CHANGED),
    )?.id

    // ------------------------------------------------------------------------------------------
    // Module names
    // ------------------------------------------------------------------------------------------

    /**
     * The name `by run` runs [file] under, as of the last project-wide answer; null when it runs under
     * none, or when there has been no answer yet. Never waits.
     */
    fun moduleName(file: VirtualFile): String? {
        val known = modules ?: run { askUnanswered(); return null }
        return known.byPath[file.path]
    }

    /**
     * Every name `by run` runs a module of the project under, as of the last project-wide answer; null
     * when there has been none yet. Never waits.
     */
    fun moduleNames(): Collection<String>? = modules?.byPath?.values ?: run { askUnanswered(); null }

    /**
     * The project's configured `run.main`, as of the last project-wide answer. [ByRunModules.Main.known]
     * is false while there has been none, which is not the same as there being no `run.main`.
     */
    fun configuredMain(): ByRunModules.Main =
        modules?.let { ByRunModules.Main(known = true, module = it.main) }
            ?: run { askUnanswered(); ByRunModules.Main(known = false, module = null) }

    /** Asks for the project-wide answers again, a moment from now. Safe from any thread. */
    fun requestProjectRefresh() {
        modulesRefresh.request()
        testsRefresh.request()
    }

    /**
     * Asks for each project-wide answer there has been none of yet, unless it is being asked for
     * already: for a reader finding none, which the request out will answer. Safe from any thread.
     *
     * Not [requestProjectRefresh]: a reader asking again while the request is out only asks for it
     * once more after it, and the tree reads whenever either answer comes ([CHANGED]), so while the
     * tests were not yet answered each answer about modules asked for both again: `by/runModules` was
     * sent every 500 ms, 24 times in the 12 s `by` took over its first `by/testItems` (measured with `by`
     * from main at `4b6d1214b`), and the tests' request was sent a second time after the first.
     */
    private fun askUnanswered() {
        if (modules == null) modulesRefresh.requestIfIdle()
        if (tests == null) testsRefresh.requestIfIdle()
    }

    /**
     * A source or configuration file of the project changed on disk: the project-wide answers are asked
     * again, a moment from now, but for the tests of a `by` that says when those changed.
     */
    fun filesChanged() {
        modulesRefresh.request()
        val client = testsClient()
        if (client == null || !ByExperimental.advertises(client, ByExperimental.TEST_ITEMS_CHANGED)) testsRefresh.request()
    }

    private suspend fun refreshModules() {
        val client = testsClientForTests ?: anyClient() ?: return
        val runModules = client.awaitBy("by/runModules", ANSWER_TIMEOUT_MS) {
            (it as ByServerExtensions).runModules(ByRunModulesParams())
        }
        runModules.value?.let { reply ->
            val next = ByRunModules.of(reply.projects.firstOrNull() ?: ByRunModulesProjectReply(), ::pathOf)
            val changed = next != modules
            modules = next
            // The run gutter's tooltip names what a module was last run with, by its module name.
            if (changed) restartDaemon()
        }
        if (!project.isDisposed) project.messageBus.syncPublisher(CHANGED).run()
    }

    private suspend fun refreshTests() {
        val client = testsClient() ?: return
        val issued = testAnswers.issue()
        val reply = client.awaitBy("by/testItems", ANSWER_TIMEOUT_MS) {
            (it as ByServerExtensions).testItems(ByTestItemsParams(testCollection = collectionFor(client)))
        }.value
        if (reply == null) {
            // Said, though nothing changed, so that a view waiting on the answer stops waiting.
            if (!project.isDisposed) project.messageBus.syncPublisher(CHANGED).run()
            return
        }
        val (files, topErrors) = taken(reply)
        testAnswers.project(issued, files, reply.status(), topErrors)
        forgetStaleFileAnswers()
        testsChanged()
    }

    /** A project-wide answer's files and errors that are no file's, each file found and its staging known. */
    private suspend fun taken(reply: ByTestItemsResponse): Pair<Map<VirtualFile, ByTestFileAnswer>, List<ByTestTopError<VirtualFile>>> {
        // Found with a refresh: `by` reads the disk, and a file it collected from can be one the VFS has
        // not heard of yet, made by a tool outside the IDE. Looked up only in the VFS, such a file was
        // left out of the tree until the next answer, which may never come (measured: a test module
        // copied in from a shell was answered about in 3.6 s and seen by the VFS of a background IDE in 9).
        val files = withContext(Dispatchers.IO) {
            reply.files.mapNotNull { file -> file.uri?.let(::refreshedFileAt)?.let { it to ByTestFileAnswer.of(file) } }.toMap()
        }
        val topErrors = withContext(Dispatchers.IO) { reply.topErrors(::refreshedFileAt) }
        // Where each test file is staged, before anyone is told there are tests to run: a target
        // and a node id are built from it. Asked only where it is not known, since it changes
        // when a file moves or the server restarts, both of which forget it.
        val outputs = ByBuildOutputs.getInstance(project)
        withContext(Dispatchers.IO) {
            for ((file, answer) in files) {
                if (answer.items.any { it.runnable } && file.extension == BY_EXTENSION && outputs.cached(file) == null) outputs.of(file)
            }
        }
        return files to topErrors
    }

    /**
     * Drops each file's own answer that the project's tests now say otherwise of, and draws the file
     * again, so its icons are asked for again. A file's own answer is held against its text, but a
     * `by` collecting with pytest changes what it says of a file whose text did not change: another
     * file saved, a `conftest` or the configuration edited. Kept, it drew the icons of a collection
     * that had gone — measured: a `pytest_generate_tests` hook cut from three cases to two, and the
     * open file's test still offered to run 3 tests while the tree held 2.
     */
    private suspend fun forgetStaleFileAnswers() {
        val held = testAnswers.snapshot().files
        for ((file, own) in testFiles) {
            if (own.value == (held[file]?.items ?: emptyList<ByTestItem>())) continue
            testFiles.remove(file, own)
            testFileRunners.remove(file)
            rehighlightSoon(file)
        }
    }

    /**
     * Makes [tests] what [testAnswers] holds, once a project-wide answer is among it, or what a
     * [collectAgain] collected while the text's tests are what they were then, and says so; `collecting`
     * while a [collectAgain] waits, too.
     */
    private fun testsChanged() {
        val onRequest = collectedOnRequest
        if (!testAnswers.hasProjectAnswer && onRequest == null) return
        val held = testAnswers.snapshot()
        if (onRequest != null && testAnswers.hasProjectAnswer && textTests(held) != onRequest.textThen) collectedOnRequest = null
        val waiting = collectsWaiting.get() > 0
        val shown = collectedOnRequest?.tests ?: projectTestsOf(held.files, held.status, held.errors)
        tests = shown.copy(collection = shown.collection.copy(collecting = shown.collection.collecting || waiting))
        if (!project.isDisposed) project.messageBus.syncPublisher(CHANGED).run()
    }

    /** The tests of a project-wide answer's [files]. */
    private fun projectTestsOf(
        files: Map<VirtualFile, ByTestFileAnswer>,
        status: ByTestAnswers.Status,
        errors: List<ByTestTopError<VirtualFile>>,
    ): ByProjectTests = ByProjectTests(
        // A file whose only items are errors holds no tests: those are its collection's errors.
        byFile = files.filterValues { answer -> answer.items.any { it.runnable } }.mapValues { it.value.items },
        runners = files.mapNotNull { (file, answer) -> answer.runner?.let { file to it } }.toMap(),
        collection = ByTestCollectionFacts(
            unsaved = files.filterValues { it.unsaved }.keys,
            fileErrors = files.filterValues { it.errors.isNotEmpty() }.mapValues { it.value.errors },
            errors = errors,
            collecting = status.collecting,
            unavailable = status.unavailable,
        ),
    )

    /** Each file's tests in [held]: what a [CollectedOnRequest] stands while they are unchanged. */
    private fun textTests(held: ByTestAnswers.Snapshot<VirtualFile, ByTestFileAnswer, ByTestTopError<VirtualFile>>): Map<VirtualFile, List<ByTestItem>> =
        held.files.mapValues { it.value.items }

    /** The server the project's tests are asked of. */
    private fun testsClient(): LspClient? = testsClientForTests ?: anyClient()

    // ------------------------------------------------------------------------------------------

    private fun <T> stamped(map: Map<VirtualFile, Stamped<T>>, file: VirtualFile): T? =
        map[file]?.takeIf { it.stamp == stampOf(file) }?.value

    /** Whether the caller may wait for `by`: anywhere but the EDT. */
    private fun mayWait(): Boolean = !ApplicationManager.getApplication().isDispatchThread

    /**
     * What [ask] answers about [file] as it stands, or null when no answer has come within [PATIENCE]
     * of asking — or yet, without [wait] — and the request goes on behind the caller.
     */
    private fun <T : Any> asked(
        kind: String,
        file: VirtualFile,
        given: LspClient? = null,
        wait: Boolean,
        ask: suspend (client: LspClient, file: VirtualFile, stamp: Long) -> T?,
    ): T? {
        // Nothing to ask: no request is worth starting, and in a test there is never a server but the
        // one it put in ([given]).
        val client = given ?: byServerFor(project, file) ?: return null
        val stamp = stampOf(file)
        return asking.answer(Question(kind, file), stamp, wait) { ask(client, file, stamp) }
    }

    private fun stampOf(file: VirtualFile): Long =
        FileDocumentManager.getInstance().getCachedDocument(file)?.modificationStamp ?: file.modificationStamp

    private fun anyClient(): LspClient? =
        LspClientManager.getInstance(project)
            .getClients(ByLspServerSupportProvider::class.java)
            .firstOrNull { it.state == LspServerState.Running }

    /**
     * Draws [file] again, whose answer came after it was drawn without it: its highlighting, and the code
     * vision its editors work out outside the daemon, the test history's among it, which no highlighting
     * pass asks again.
     */
    private fun rehighlight(file: VirtualFile) {
        ApplicationManager.getApplication().invokeLater({ redraw(file) }, project.disposed)
    }

    /** [rehighlight], from a coroutine. */
    private suspend fun rehighlightSoon(file: VirtualFile) {
        withContext(Dispatchers.EDT) { if (!project.isDisposed) redraw(file) }
    }

    private fun redraw(file: VirtualFile) {
        if (!file.isValid) return
        val psi = PsiManager.getInstance(project).findFile(file) ?: return
        DaemonCodeAnalyzer.getInstance(project).restart(psi, LATE_REASON)
        val codeVision = project.service<CodeVisionHost>()
        for (editor in EditorFactory.getInstance().allEditors) {
            if (editor.project == project && FileDocumentManager.getInstance().getFile(editor.document) == file) {
                codeVision.invalidateProvider(CodeVisionHost.LensInvalidateSignal(editor))
            }
        }
    }

    private fun restartDaemon() {
        ApplicationManager.getApplication().invokeLater(
            { DaemonCodeAnalyzer.getInstance(project).restart(RESTART_REASON) },
            project.disposed,
        )
    }

    override fun dispose() {
        testFileRefresh.cancelAll()
        testFileNotified.cancelAll()
        asking.clear()
        entryPoints.clear()
        testFiles.clear()
        testFileRunners.clear()
    }

    /** The seams a test needs: answers put in as though the server had just given them. */
    @TestOnly
    fun rememberEntryPoint(file: VirtualFile, reply: ByEntryPointResponse) {
        entryPoints[file] = Stamped(stampOf(file), ByEntryPoint.of(reply))
    }

    @TestOnly
    fun rememberTestItems(file: VirtualFile, items: List<ByTestItem>) {
        testFiles[file] = Stamped(stampOf(file), items)
    }

    /** Adds to the project-wide answer the names `by run` runs [names]' files under. */
    @TestOnly
    fun rememberModuleNames(names: Map<VirtualFile, String>, main: String? = null) {
        val known = modules ?: ByRunModules(emptyMap(), null)
        modules = ByRunModules(known.byPath + names.mapKeys { it.key.path }, main ?: known.main)
    }

    /** Adds [items] to the project-wide answer about tests, as [file]'s, run by [runner] when `by` named one. */
    @TestOnly
    fun rememberProjectTests(file: VirtualFile, items: List<ByTestItem>, runner: ByTestRunner? = null) {
        val known = tests ?: ByProjectTests(emptyMap())
        tests = ByProjectTests(
            byFile = known.byFile + (file to items),
            runners = if (runner == null) known.runners - file else known.runners + (file to runner),
        )
    }

    /** Forgets every answer, project-wide ones too: a light test project outlives the test that put them in. */
    @TestOnly
    fun forgetAll() {
        entryPoints.clear()
        testFiles.clear()
        modules = null
        tests = null
        testAnswers.clear()
        cancelRefreshes()
        collectsWaiting.set(0)
        collectedOnRequest = null
        testsClientForTests = null
        trustedForTests = null
    }

    /**
     * Drops every refresh asked for and stops those running: one a test, or anything it touched, asked
     * for would otherwise go to the server the next test puts in, half a second later.
     */
    private fun cancelRefreshes() {
        modulesRefresh.cancel()
        testsRefresh.cancel()
        testFileRefresh.cancelAll()
        testFileNotified.cancelAll()
    }

    /** Has the project read as trusted or not, rather than as the IDE says; null puts that back. */
    @TestOnly
    fun trustForTests(trusted: Boolean?) {
        trustedForTests = trusted
    }

    /** Sets what the project-wide answer says about pytest's collection beside the tests. */
    @TestOnly
    fun rememberTestCollection(collection: ByTestCollectionFacts) {
        tests = (tests ?: ByProjectTests(emptyMap())).copy(collection = collection)
    }

    /**
     * Has the project's tests asked of [client], rather than of the running `by`, from a clean slate:
     * no refresh asked for before this reaches it. Null puts that back.
     */
    @TestOnly
    fun answerTestsWith(client: LspClient?) {
        cancelRefreshes()
        testsClientForTests = client
    }

    /** Asks for the project's tests now, as a refresh a moment after a change would. */
    @TestOnly
    suspend fun refreshTestsNow() = refreshTests()

    companion object {
        fun getInstance(project: Project): ByProgramModel = project.service()

        /** Published on the project bus after the project-wide answers have been refreshed, or asking for the tests came to nothing. */
        @Topic.ProjectLevel
        val CHANGED: Topic<Runnable> = Topic("basedpython program model changed", Runnable::class.java)

        /** The file a `file:` URI from the server names, as its VFS path. */
        internal fun pathOf(uri: String): String? =
            pathAt(uri)?.let { LocalFileSystem.getInstance().findFileByNioFile(it)?.path ?: it.toString() }

        private fun fileAt(uri: String): VirtualFile? = pathAt(uri)?.let(LocalFileSystem.getInstance()::findFileByNioFile)

        /** [fileAt], refreshing the VFS for a file it has not heard of yet. Blocks: off the EDT, under no lock. */
        private fun refreshedFileAt(uri: String): VirtualFile? =
            pathAt(uri)?.let(LocalFileSystem.getInstance()::refreshAndFindFileByNioFile)

        private fun pathAt(uri: String): Path? = runCatching { Paths.get(URI(uri)) }.getOrNull()

        private const val BY_SERVER = "by"
        private const val BY_EXTENSION = "by"
        private const val ENTRY_POINT = "entryPoint"
        private const val TEST_ITEMS = "testItems"
        private const val REQUEST_TIMEOUT_MS = 2_000

        /** How long those who ask about a file wait for `by` between them, from when it was asked. */
        private val PATIENCE = 2.seconds

        /**
         * How long an answer nobody is waiting on is waited for. Longer than a `by` that is starting
         * takes to answer; and every test file of a project is classified, which on a large one is the
         * checker's work.
         */
        private const val ANSWER_TIMEOUT_MS = 60_000L

        /**
         * How long *View Collection Output* waits for `by`, which answers from what it holds, reading
         * nothing: a user is waiting on a tab, and a `by` that is busy says so sooner as a timeout.
         */
        private const val OUTPUT_TIMEOUT_MS = 10_000L

        /** Long enough that a save-all is one refresh. */
        private val REFRESH_DEBOUNCE = 500.milliseconds

        /**
         * How long typing has to stop before a file's tests are asked again: the platform's own
         * default for re-highlighting after typing (`DaemonCodeAnalyzerSettings.autoReparseDelay`), so
         * the tree changes with the editor's highlighting rather than between keystrokes. A shorter
         * wait would only send requests the next keystroke cancels: `by` takes 430–800 ms to answer
         * about a 10,000-line test file just edited (measured with 0.0.3 and with main at
         * `4220896d8`), and 14–65 ms about one it has already read.
         */
        internal val TYPING_DEBOUNCE = 300.milliseconds

        private const val RESTART_REASON = "basedpython run modules changed"

        private const val LATE_REASON = "basedpython run icons arrived"
    }
}
