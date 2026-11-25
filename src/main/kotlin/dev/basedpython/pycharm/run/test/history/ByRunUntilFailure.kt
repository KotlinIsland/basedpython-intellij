package dev.basedpython.pycharm.run.test.history

import com.intellij.execution.ExecutionManager
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.initiateProcessTermination
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.runners.ProgramRunner
import com.intellij.execution.testframework.sm.runner.SMTRunnerEventsAdapter
import com.intellij.execution.testframework.sm.runner.SMTRunnerEventsListener
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.platform.util.progress.reportSequentialProgress
import com.intellij.psi.PsiDocumentManager
import com.intellij.util.concurrency.annotations.RequiresEdt
import dev.basedpython.pycharm.util.BasedPythonBundle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds

/** How one run of a test came out, as running it until it fails reads it. */
internal enum class ByRunOutcome { PASSED, FAILED, STOPPED }

/** How running a test until it fails ended. */
internal sealed interface ByRepeatResult {
    /** Run [run] failed. */
    data class Failed(val run: Int) : ByRepeatResult

    /** Every run passed, [runs] of them: the cap. */
    data class Passed(val runs: Int) : ByRepeatResult

    /** Stopped before the cap after [passed] runs had passed: the user stopped a run, or it could not start. */
    data class Stopped(val passed: Int) : ByRepeatResult
}

/**
 * Runs [runOnce] again and again until a run fails, a run is stopped, or [cap] runs have all passed,
 * telling [onRun] which run is starting. Cancelling the coroutine stops it too: no run starts after that.
 */
internal suspend fun repeatUntilFailure(cap: Int, onRun: suspend (run: Int) -> Unit, runOnce: suspend (run: Int) -> ByRunOutcome): ByRepeatResult {
    for (run in 1..cap) {
        onRun(run)
        when (runOnce(run)) {
            ByRunOutcome.PASSED -> continue
            ByRunOutcome.FAILED -> return ByRepeatResult.Failed(run)
            ByRunOutcome.STOPPED -> return ByRepeatResult.Stopped(run - 1)
        }
    }
    return ByRepeatResult.Passed(cap)
}

/**
 * How a finished run came out: stopped when the user asked its process to end — the run tab's Stop, or
 * cancelling the loop — or its tree was cut short; failed when a test failed or errored, when the process
 * said so though no test did (pytest exits 1 for a failure in a fixture's teardown, 5 when it collected
 * nothing, 4 for a usage error), or when no test ran at all; and passed otherwise. A skipped test
 * passes: it did not fail.
 */
internal fun outcomeOf(stopRequested: Boolean, treeCutShort: Boolean, failed: Boolean, exitCode: Int?, testsRan: Boolean): ByRunOutcome = when {
    stopRequested || treeCutShort -> ByRunOutcome.STOPPED
    failed || (exitCode != null && exitCode != 0) || !testsRan -> ByRunOutcome.FAILED
    else -> ByRunOutcome.PASSED
}

/**
 * *run until it fails* above a flaky test: runs it again and again, until a run fails, the user stops a
 * run or cancels the loop, or [CAP] runs have passed. pytest has no option for it, as JUnit's
 * configurations have *Repeat: until failure*, so the plugin repeats the run.
 *
 * Each run is the one the test's gutter icon starts: the configuration [dev.basedpython.pycharm.run.ByTestFromFileProducer]
 * makes from the test's name, the one already there or a new temporary one, as the icon's
 * `ExecutorAction` finds it, run with the Run executor. So each run reuses the one run tab, and the
 * failing run is the one left in it. Which run of [CAP] is going is said in the background progress,
 * which cancels it, and on the test's own line.
 */
@Service(Service.Level.PROJECT)
internal class ByRunUntilFailure(private val project: Project, private val scope: CoroutineScope) {

    /** A loop that is going: the run it is on, and the coroutine that stops it. */
    class Repeat(val job: Job) {
        @Volatile
        var run: Int = 0
    }

    private val going = ConcurrentHashMap<String, Repeat>()

    /** The loop going over the test [key] names; null when there is none. */
    fun repeating(key: String): Repeat? = going[key]

    /** Stops the loop over the test [key] names, and the run it is on. */
    fun stop(key: String) {
        going[key]?.job?.cancel()
    }

    /**
     * Starts running the test [key] names, called [name], whose name [marker] is on, until it fails;
     * nothing when that test is already being run so.
     */
    @RequiresEdt
    fun start(key: String, name: String, marker: RangeMarker) {
        if (going.containsKey(key)) return
        val history = ByTestHistory.getInstance(project)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val settings = settingsFor(marker)
                if (settings == null) {
                    notify(BasedPythonBundle.message("testHistory.repeat.noConfiguration", name), NotificationType.WARNING)
                    return@launch
                }
                val result = withBackgroundProgress(project, BasedPythonBundle.message("testHistory.repeat.progress", name)) {
                    // a step a run, each saying which; not the raw reporter, whose handle is internal API
                    reportSequentialProgress(CAP) { reporter ->
                        repeatUntilFailure(
                            CAP,
                            onRun = { run ->
                                going[key]?.run = run
                                reporter.itemStep(BasedPythonBundle.message("testHistory.repeat.step", run, CAP))
                                history.redraw()
                            },
                        ) { runOnce(settings) }
                    }
                }
                when (result) {
                    is ByRepeatResult.Failed ->
                        notify(BasedPythonBundle.message("testHistory.repeat.failed", name, result.run), NotificationType.INFORMATION)
                    is ByRepeatResult.Passed ->
                        notify(BasedPythonBundle.message("testHistory.repeat.passed", name, result.runs), NotificationType.INFORMATION)
                    // the user stopped it, and knows
                    is ByRepeatResult.Stopped -> Unit
                }
            } finally {
                going.remove(key)
                withContext(NonCancellable) { history.redraw() }
            }
        }
        going[key] = Repeat(job)
        job.start()
    }

    /**
     * The configuration the gutter icon on the test's name runs: the one already there, else the one its
     * producer makes, kept as a temporary configuration and selected, as the icon's action does.
     */
    private suspend fun settingsFor(marker: RangeMarker): RunnerAndConfigurationSettings? {
        val (settings, existing) = readAction {
            if (!marker.isValid) return@readAction null
            val file = PsiDocumentManager.getInstance(project).getPsiFile(marker.document) ?: return@readAction null
            val element = file.findElementAt(marker.startOffset) ?: return@readAction null
            val context = ConfigurationContext(element)
            val existing = context.findExisting()
            (existing ?: context.configuration)?.let { it to (existing != null) }
        } ?: return null
        val runManager = project.serviceAsync<RunManager>()
        withContext(Dispatchers.EDT) {
            if (!existing && !runManager.hasSettings(settings)) runManager.setTemporaryConfiguration(settings)
            runManager.selectedConfiguration = settings
        }
        return settings
    }

    /**
     * Runs [settings] once and waits for its tests to finish. Cancelled, it stops the run's process, as
     * the run tab's Stop does, and waits for nothing more.
     */
    private suspend fun runOnce(settings: RunnerAndConfigurationSettings): ByRunOutcome {
        val finished = ConcurrentHashMap.newKeySet<SMTestProxy.SMRootTestProxy>()
        val done = CompletableDeferred<Unit>()
        val root = AtomicReference<SMTestProxy.SMRootTestProxy?>()
        // subscribed before the run starts, so a run that ends before its tab is known is not missed
        val connection = project.messageBus.connect()
        connection.subscribe(SMTRunnerEventsListener.TEST_STATUS, object : SMTRunnerEventsAdapter() {
            override fun onTestingFinished(testsRoot: SMTestProxy.SMRootTestProxy) {
                finished += testsRoot
                if (testsRoot === root.get()) done.complete(Unit)
            }
        })
        try {
            val started = CompletableDeferred<RunContentDescriptor?>()
            val abandoned = AtomicBoolean()
            val startedAs = AtomicReference<RunContentDescriptor?>()
            val callback = object : ProgramRunner.Callback {
                override fun processStarted(descriptor: RunContentDescriptor?) {
                    startedAs.set(descriptor)
                    started.complete(descriptor)
                    // the loop was cancelled before the run started: it is stopped now it has
                    if (abandoned.get()) descriptor?.processHandler?.let(::initiateProcessTermination)
                }

                override fun processNotStarted(error: Throwable?) {
                    started.complete(null)
                }
            }
            val executor = DefaultRunExecutor.getRunExecutorInstance()
            val environment = readAction { ExecutionEnvironmentBuilder.createOrNull(executor, settings)?.activeTarget()?.build(callback) }
                ?: return ByRunOutcome.STOPPED
            withContext(Dispatchers.EDT) { ExecutionManager.getInstance(project).restartRunProfile(environment) }
            val descriptor = try {
                started.await()
            } catch (e: CancellationException) {
                // cancelled as the run started: whichever of the two came second stops it
                abandoned.set(true)
                startedAs.get()?.processHandler?.let(::initiateProcessTermination)
                throw e
            } ?: return ByRunOutcome.STOPPED
            val handler = descriptor.processHandler
            val tree = (descriptor.executionConsole as? SMTRunnerConsoleView)?.resultsViewer?.testsRootNode
            // the tree's end may be told before or after it is known as this run's; either way it is seen
            root.set(tree)
            if (tree == null || tree in finished) done.complete(Unit)
            handler?.let { whenTerminated(it) { scope.launch { delay(TREE_PATIENCE); done.complete(Unit) } } }
            try {
                done.await()
            } catch (e: CancellationException) {
                handler?.let(::initiateProcessTermination)
                throw e
            }
            return withContext(Dispatchers.EDT) {
                outcomeOf(
                    stopRequested = handler?.getUserData(ProcessHandler.TERMINATION_REQUESTED) == true,
                    treeCutShort = tree == null || tree.wasTerminated() || !tree.isFinal,
                    failed = tree?.isDefect == true,
                    exitCode = handler?.exitCode,
                    testsRan = tree?.allTests.orEmpty().any { it.isLeaf && it !== tree },
                )
            }
        } finally {
            connection.disconnect()
        }
    }

    /** Calls [action] once [handler]'s process has ended, or now when it has. */
    private fun whenTerminated(handler: ProcessHandler, action: () -> Unit) {
        handler.addProcessListener(object : ProcessListener {
            override fun processTerminated(event: ProcessEvent) = action()
        })
        if (handler.isProcessTerminated) action()
    }

    private fun notify(text: @Nls String, type: NotificationType) {
        NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP).createNotification(text, type).notify(project)
    }

    companion object {
        /**
         * The runs at most. The flaky line shows only for a test that failed at least once in its last
         * ten, so one that fails one run in twenty fails within a hundred runs 99.4% of the time, and one
         * in ten 99.997%; a pytest run of one test takes a second or two, so a hundred is minutes. Past
         * that, its failures are not what running it more will find.
         */
        const val CAP: Int = 100

        /**
         * How long the tree is waited for after the process ends: the SM runner finishes it as the
         * process ends, so this is for a run whose tree never finishes.
         */
        private val TREE_PATIENCE = 5.seconds

        private const val NOTIFICATION_GROUP = "basedpython.Actions"

        fun getInstance(project: Project): ByRunUntilFailure = project.service()
    }
}
