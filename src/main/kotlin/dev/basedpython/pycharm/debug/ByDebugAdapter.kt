package dev.basedpython.pycharm.debug

import com.intellij.execution.CantRunException
import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutionResult
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.execution.ui.ExecutionConsole
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.platform.dap.DapBreakpointsDescription
import com.intellij.platform.dap.DapCustomization
import com.intellij.platform.dap.DapDebugSession
import com.intellij.platform.dap.DapExceptionBreakpoint
import com.intellij.platform.dap.DapExceptionInfo
import com.intellij.platform.dap.DapExecutionUiContext
import com.intellij.platform.dap.DapExecutionUiSupport
import com.intellij.platform.dap.DapExpressionSupport
import com.intellij.platform.dap.DapPresentationSupport
import com.intellij.platform.dap.DapSourcesSupport
import com.intellij.platform.dap.DapStartDebuggingSupport
import com.intellij.platform.dap.DapStartRequest
import com.intellij.platform.dap.DapVirtualFileResolver
import com.intellij.platform.dap.DebugAdapterDescriptor
import com.intellij.platform.dap.DebugAdapterId
import com.intellij.platform.dap.DebugAdapterSupportProvider
import com.intellij.platform.dap.connection.DebugAdapterHandle
import com.intellij.platform.dap.connection.DebugAdapterSocketConnection
import com.intellij.platform.dap.xdebugger.DapXDebugProcess
import com.intellij.platform.dap.xdebugger.DapXDebugSessionState
import com.intellij.platform.dap.xdebugger.DapXSuspendContext
import com.intellij.platform.dap.DapThreadState
import com.jetbrains.dap.protocol.StopReason
import com.intellij.xdebugger.XDebugSessionListener
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.intellij.util.PathUtil
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.breakpoints.XBreakpoint
import com.intellij.xdebugger.breakpoints.XBreakpointHandler
import com.intellij.xdebugger.frame.XDropFrameHandler
import com.intellij.xdebugger.ui.XDebugTabLayouter
import com.intellij.execution.ui.RunnerLayoutUi
import com.intellij.ui.content.Content
import com.jetbrains.dap.impl.DapClientHandlersBuilder
import com.jetbrains.dap.protocol.OutputEventArguments
import dev.basedpython.pycharm.actions.ByCli
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.platform.dap.connection.CommandLineDebugAdapterHandle
import dev.basedpython.pycharm.debug.attach.ByAttachProfile
import dev.basedpython.pycharm.debug.attach.ByAttachTarget
import dev.basedpython.pycharm.debug.attach.ByAttachedProcess
import dev.basedpython.pycharm.debug.data.ByDataBreakpointHandler
import dev.basedpython.pycharm.debug.bpd.ByBpdConnection
import dev.basedpython.pycharm.debug.bpd.ByBpdRecord
import dev.basedpython.pycharm.debug.bpd.ByBpdRun
import dev.basedpython.pycharm.debug.bpd.ByBpdWrapper
import dev.basedpython.pycharm.debug.bpd.ByChildSession
import dev.basedpython.pycharm.debug.bpd.ByStartDebuggingSupport
import dev.basedpython.pycharm.debug.bpd.ByDebugBackend
import dev.basedpython.pycharm.debug.recompose.ByRecompositionLink
import dev.basedpython.pycharm.debug.recompose.ByRecompositionRequests
import dev.basedpython.pycharm.debug.recompose.ByRecompositionSession
import dev.basedpython.pycharm.run.ByCommandLineState
import dev.basedpython.pycharm.util.BasedPythonBundle
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration.Companion.milliseconds

/** Identifies this adapter to the platform's DAP infrastructure and to `initialize`'s `adapterID`. */
object ByDebugAdapter : DebugAdapterId("basedpython", "basedpython Debugger")

class ByDebugAdapterSupportProvider : DebugAdapterSupportProvider<ByDebugAdapter> {
    override val adapterId: ByDebugAdapter = ByDebugAdapter

    override fun createDebugAdapterDescriptor(project: Project): DebugAdapterDescriptor<ByDebugAdapter> =
        ByDebugAdapterDescriptor(project)
}

/**
 * Drives one `.by` debug session.
 *
 * The shape of the session is dictated by what `by run` is: a transpile step followed by
 * `<python> _by_runner.py <module>` in a temp directory. The IDE cannot insert `-m debugpy` into
 * that command line, so instead it launches `by run` exactly as a normal run would, hands the
 * process a `sitecustomize.py` through `PYTHONPATH`, and *attaches* to the port that bootstrap
 * opens. Hence `DapStartRequest.Attach` even though this looks and behaves like a launch.
 *
 * A fresh instance per session — the platform creates one from
 * [ByDebugAdapterSupportProvider.createDebugAdapterDescriptor] each time — which is what lets it
 * hold the session's port and what the debuggee reported.
 *
 * ## nothing here races the platform
 *
 * Everything a session needs in place before the program runs a line is in place by construction,
 * never by getting a request to the adapter ahead of the platform's own `setBreakpoints` and
 * `configurationDone` — the platform promises nothing about that order, and 263.5701 took away the
 * traffic observer the plugin once used to win it:
 *
 *  - **source maps** are never sent. bpd reads `_by_sourcemap.py` itself at `launch`, out of the
 *    directory beside the program, and holds a `.by` breakpoint that arrives before it as
 *    `pending`; debugpy needs none, because `by run`'s runner compiles each `.by` module under the
 *    `.by`'s own path and lines, so pydevd finds a `.by` breakpoint in the frames that name it
 *  - **what this plugin reads** of bpd's events, and the **recomposition watch**, ride the `launch`
 *    itself ([startArguments]) — the one request that cannot arrive after the program has started,
 *    because it is what starts it
 *  - **bpd's events** are read by name whenever they arrive
 *    ([DapCustomization.registerProtocolHandlers]), which is never before the `launch` that says
 *    this plugin reads them
 */
class ByDebugAdapterDescriptor(private val project: Project) : DebugAdapterDescriptor<ByDebugAdapter>() {

    override val id: ByDebugAdapter = ByDebugAdapter

    private var setup: ByDebugSetup? = null

    /**
     * The child of another session's program this session takes up, when it is one
     * ([ByStartDebuggingSupport]); null for a session the user started. Set in
     * [configureProfileState], before anything else of the session is decided.
     */
    @Volatile
    private var child: ByChildSession? = null

    /**
     * The running process this session attaches to, when the user picked one in *Attach to Process*
     * ([dev.basedpython.pycharm.debug.attach.ByAttachDebuggerProvider]); null for a session that runs its program. Set in
     * [configureProfileState], like [child].
     */
    @Volatile
    private var attach: ByAttachTarget? = null

    /**
     * Which debugger drives this session: the setup's, or bpd for a child, which only bpd hands
     * over, and for an attach, which only bpd makes.
     */
    private val backend: ByDebugBackend?
        get() = setup?.backend ?: (child ?: attach)?.let { ByDebugBackend.BPD }

    /**
     * What answers bpd's `startDebugging` for this session's children, and so what makes the platform
     * tell bpd in `initialize` that it can take one up.
     */
    private val children = ByStartDebuggingSupport(
        parent = { bpdRecord ?: child?.parent },
        run = { run },
    )

    /**
     * The program this session debugs under bpd, once [configureProfileState] has seen the run: the
     * record its wrapper writes, and whether the run configuration runs it in place. A child's is its
     * parent's. Null for a debugpy session.
     */
    internal val run: ByBpdRun?
        get() = child?.run ?: setup?.takeIf { it.backend == ByDebugBackend.BPD }?.let { ByBpdRun(it.infoFile, runsInPlace) }

    /**
     * The state of the run this session debugs, as [configureProfileState] was handed it: whether its
     * `by run` runs the program in place is read off it when asked rather than then, since a run on a
     * target learns it from the target's `by` once the target exists, after this session is set up
     * and before the program starts.
     */
    @Volatile
    private var commandLine: ByCommandLineState? = null

    /** Whether the run configuration's `by run` runs the program in place ([ByCommandLineState.inPlace]). */
    private val runsInPlace: Boolean
        get() = commandLine?.inPlace ?: false

    /** What a bpd session's wrapper recorded, once [launchDebugAdapter] has read it. */
    @Volatile
    private var bpdRecord: ByBpdRecord.Launch? = null

    /**
     * This session's link to bpd's compose runtime: the identity every recomposition call of this
     * session carries, so that with two sessions running one's records never reach the other's
     * window. Made in [createXDebugProcess], from the session that is its executor, and read by the
     * events that session's adapter sends.
     */
    @Volatile
    private var recompositionLink: ByRecompositionRequests? = null

    override val customization: DapCustomization = object : DapCustomization() {
        override val executionUiSupport: DapExecutionUiSupport = ByOutputSupport { backend }

        /**
         * Only a bpd session that bpd can be reached at a second time answers `startDebugging`: one
         * whose adapter listens ([ByBpdRecord.Ready]), as a session here does. A session on a run
         * target is dialled by bpd instead, and a debugpy session has no use for it; for those the
         * platform tells the adapter it cannot take a child up, which is the truth. Read when the
         * platform builds `initialize`, by which time [configureProfileState] has said which this is.
         */
        override val startDebuggingSupport: DapStartDebuggingSupport?
            get() = when {
                child != null -> children
                setup?.backend == ByDebugBackend.BPD && setup?.onTarget == null -> children
                else -> null
            }

        /**
         * A session on a run target reports the target's paths — `by run`'s source maps name the
         * files where it ran — and is given breakpoints in them; translated through where the
         * project is there ([dev.basedpython.pycharm.debug.bpd.ByBpdOnTarget.paths]). A session
         * here is the platform's own.
         */
        override val sourcesSupport: DapSourcesSupport = object : DapSourcesSupport() {
            override fun createVirtualFileResolver(): DapVirtualFileResolver = ByTargetFileResolver { setup?.onTarget?.paths }
        }

        /** *Evaluate Expression*, Watches and *Quick Evaluate* edit `.by`: [BySessionEditorsProvider]. */
        override val expressionSupport: DapExpressionSupport = ByExpressionSupport

        /**
         * Frames whose evaluator asks `by` which expression a position is on, [ByDapEvaluator], and
         * variables that ask it where their type is declared, [ByDapXValue].
         */
        override val presentationSupport: DapPresentationSupport = ByPresentationSupport(project) { backend }

        /**
         * bpd's own events, bound to the client's dispatch by name. Nothing else is listened to:
         * the platform handles every event the base protocol has.
         */
        override fun registerProtocolHandlers(builder: DapClientHandlersBuilder) {
            ByBpdEvents.register(
                builder,
                bpdEvents(
                    onMoved = ::report,
                    onRestarting = ::report,
                    onRecomposed = { event ->
                        recompositionLink?.let { ByRecompositionSession.getInstance(project).append(it, event) }
                    },
                ),
            )
            // DAP's own event, which the platform reads for the breakpoints it sends; a data
            // breakpoint is this plugin's, and so is bpd's word that the place it watches is gone
            builder.event(ByDataBreakpointHandler.BREAKPOINT_EVENT) { body -> process?.dataBreakpoints?.changed(body) }
        }
    }

    /**
     * The line and exception breakpoint types.
     *
     * On the descriptor rather than on the session's breakpoint support, because 263.5701 declares
     * it here and nowhere else.
     */
    override val breakpointsDescription: DapBreakpointsDescription = object : DapBreakpointsDescription(
        sourceBreakpointType = ByLineBreakpointType::class.java,
        exceptionBreakpointType = ByExceptionBreakpointType::class.java,
    ) {
        /**
         * DAP does not say *which* exception breakpoint a stop belongs to, and the platform needs
         * one to attach the stop to. There is exactly one exception breakpoint here — the type's
         * single default — so any exception stop is that one.
         */
        override fun doesExceptionMatchBreakpoint(
            exceptionInfo: DapExceptionInfo,
            breakpoint: DapExceptionBreakpoint,
        ): Boolean = breakpoint.ideBreakpoint.type is ByExceptionBreakpointType
    }

    /**
     * Points the process the run configuration is about to start at this session's port.
     *
     * The platform calls this after building the state and before executing it, which is the only
     * moment where the environment of a process somebody else launches can still be changed.
     */
    override fun configureProfileState(environment: ExecutionEnvironment, state: RunProfileState) {
        // an attached process was running before the session, and nothing of it is the IDE's to set up
        (environment.runProfile as? ByAttachProfile)?.let {
            attach = it.target
            return
        }
        // a child's process is already running, under the parent's `by run`: nothing to point at a port
        ByStartDebuggingSupport.take(environment)?.let {
            child = it
            return
        }
        val setup = ByDebugSetups.getInstance(project).take(environment.runProfile)
            ?: throw ExecutionException(BasedPythonBundle.message("debug.error.noSetup"))
        this.setup = setup

        val commandLine = state as? ByCommandLineState
            ?: throw ExecutionException(BasedPythonBundle.message("debug.error.unsupportedState"))
        this.commandLine = commandLine

        // The platform ends the session's process when the session ends, and the adapter ends a
        // session itself when the program has finished — at which point `by run` is on its way out
        // with the program's exit code, and killing it would replace that code with SIGKILL's. Stop
        // ends the process first and the session after it, so a session already over when the
        // process is ended is one the adapter ended.
        commandLine.finishesOnItsOwn = { process?.dapDebugSession?.sessionStopped?.isCompleted == true }

        when (setup.backend) {
            ByDebugBackend.DEBUGPY -> {
                commandLine.infrastructureEnv[ByDebugSetup.ENV_PORT] = setup.port.toString()
                commandLine.infrastructureEnv[ByDebugSetup.ENV_INFO_OUT] = setup.infoFile.toString()
                // pydevd warns on stderr about frozen modules on every start otherwise, which
                // reads like a failure in the run console.
                commandLine.infrastructureEnv[PYDEVD_DISABLE_FILE_VALIDATION] = "1"
                commandLine.pythonPathPrefix += setup.bootstrapDir.toString()
            }

            // bpd is reached by *being* the process `by run` starts rather than by running inside
            // it, so the wrapper is `by run`'s launcher: `by run` chooses the interpreter as it
            // would for a plain run and hands it to the wrapper in front of the program. See
            // `ByBpdWrapper` for why that is the only place a debugger fits.
            ByDebugBackend.BPD -> {
                val onTarget = setup.onTarget
                if (onTarget != null) {
                    // On a run target what `by run` is handed comes in the target's terms, through the
                    // infrastructure the runner that prepared the target gave the state
                    // (ByTargetDebugRunner); none of the paths and ports below exist there
                    if (commandLine.targetInfrastructure !== onTarget) {
                        throw ExecutionException(BasedPythonBundle.message("target.error.notPrepared"))
                    }
                } else {
                    commandLine.infrastructureArgs += listOf(BY_LAUNCHER_FLAG, setup.wrapper.toString())
                    commandLine.infrastructureEnv[ByBpdWrapper.ENV_PORT] = setup.port.toString()
                    // What `by run` starts is bpd, so Stop's SIGTERM to `by` reaches the program only if
                    // bpd passes it on. A bpd that does says so by answering DAP's `terminate`
                    // (`supportsTerminateRequest`): that request asks it for the same graceful end, and it
                    // came with the same change (bpd be235a4). One that does not — bpd 0.0.1-a3 — exited
                    // on the signal and left the program running with no parent (measured), so Stop
                    // destroys the whole tree for it, as before; as it does before the adapter has said.
                    commandLine.signalReachesProgram = { process?.adapterEndsGracefully == true }
                    commandLine.infrastructureEnv[ByBpdWrapper.ENV_RECORD] = setup.infoFile.toString()
                    // empty rather than absent, so a variable of the same name in the IDE's own
                    // environment cannot stand in for an answer the IDE did not give
                    commandLine.infrastructureEnv[ByBpdWrapper.ENV_BPD] = setup.bpd?.besideBy?.toString().orEmpty()
                    commandLine.infrastructureEnv[ByBpdWrapper.ENV_BPD_FALLBACK] =
                        setup.bpd?.fallback?.toString().orEmpty()
                }
                // what `by run` says when it ends before the wrapper has recorded anything — a
                // refused interpreter, a transpile error — is in no record, and a start that fails
                // there never shows the console it went to
                commandLine.infrastructureListeners += setup.said
                commandLine.infrastructureListeners += EndedBeforeAttaching(project, setup)
            }
        }
    }

    /**
     * Waits for the bootstrap to report that it is listening, then connects.
     */
    override suspend fun launchDebugAdapter(
        environment: ExecutionEnvironment,
        executionResult: ExecutionResult?,
        sessionId: String,
    ): DebugAdapterHandle {
        child?.let { child ->
            this.executionResult = executionResult
            bpdRecord = child.parent
            return try {
                ByBpdConnection.child(child.parent)
            } catch (e: ExecutionException) {
                reportDebugStartFailure(project, e.message ?: BasedPythonBundle.message("debug.error.noSetup"), install = null)
                throw CantRunException.CustomProcessedCantRunException()
            }
        }
        attach?.let { target ->
            this.executionResult = executionResult
            // `bpd dap` on its own, with no `by run` in front of it: nothing else is started, so
            // nothing else could hand it the channel a run's wrapper does. Over its stdin and stdout,
            // the transport `bpd dap` speaks when not told to listen; its stderr goes to the log.
            // The `attach` request names the process, and bpd finds the source map of a basedpython
            // program in it itself (bpd 6cbd61f)
            return CommandLineDebugAdapterHandle(GeneralCommandLine(target.bpd.toString(), BPD_DAP))
        }
        val setup = setup ?: throw ExecutionException(BasedPythonBundle.message("debug.error.noSetup"))
        this.executionResult = executionResult
        val processHandler = executionResult?.processHandler
        ByDebugSetups.getInstance(project).releaseWith(setup, processHandler)

        if (setup.backend == ByDebugBackend.BPD) {
            // No source maps to hand anything: bpd reads `_by_sourcemap.py` itself at `launch`, from
            // the filesystem the program is on, holds a `.by` breakpoint set before then as
            // `pending`, and reports `.by` locations from the agent
            val connection = try {
                val onTarget = setup.onTarget
                if (onTarget != null) ByBpdConnection.accept(onTarget, processHandler, setup.said)
                else ByBpdConnection.open(setup.infoFile, processHandler, setup.said)
            } catch (e: ExecutionException) {
                // Every one of these is a sentence written for the user — no bpd found, the wrapper
                // exited, the record never completed — and the platform shows none of them: it
                // reports a failed adapter launch as "failed to launch" with the adapter's name.
                // Said once: `by run` ending on its own is also noticed by [EndedBeforeAttaching]
                val message = e.message ?: BasedPythonBundle.message("debug.error.noSetup")
                if (setup.settle()) fail(message, install = null, processHandler)
                processHandler?.destroyProcess()
                throw CantRunException.CustomProcessedCantRunException()
            }
            setup.settle()
            bpdRecord = connection.record
            return connection
        }

        val info = awaitDebuggeeInfo(setup.infoFile) { processHandler?.isProcessTerminated != true }
            ?: fail(BasedPythonBundle.message("debug.error.noReport"), ByDebugpyInstall.plan(project, null), processHandler)

        if (!info.isListening) {
            fail(
                info.message ?: BasedPythonBundle.message("debug.error.bootstrapFailedGeneric"),
                ByDebugpyInstall.plan(project, info.python),
                processHandler,
            )
        }

        reportCollisions(info)
        debuggee = info

        // Closing the connection ends nothing else. `by run` is the session's process
        // ([ByDapXDebugProcess]), so the platform's own end of the session ends it — Stop by killing
        // it, the program finishing by leaving it to exit with the program's code
        return DebugAdapterSocketConnection(
            host = LOCALHOST,
            port = setup.port,
            connectionAttempts = CONNECTION_ATTEMPTS,
            intervalBetweenAttempts = CONNECTION_INTERVAL_MS.milliseconds,
        )
    }

    /**
     * The run configuration's own process and console, once [launchDebugAdapter] has been handed
     * them. What a jump's report is printed on.
     */
    @Volatile
    private var executionResult: ExecutionResult? = null

    /**
     * Puts what a jump or a restart really did on the run console.
     *
     * The console rather than a notification: it is where the rest of the session's account of
     * itself is, and this belongs in sequence with it — a balloon over the editor would be reporting
     * the same move twice, once beside the code and once away from it. Nothing is printed for a move
     * that went where it was asked and disturbed nothing; see [report].
     *
     * bpd sends these as prose to a client that has not said it reads them, and this one says so in
     * the `launch` ([ByBpdEvents.UNDERSTOOD]), so this is a rewrite of a line rather than a second
     * copy of one.
     *
     * A move Jump To Cursor asked for is handed to [ByJumps] as well, which says a refusal at the
     * caret the action was invoked from: that is where the user is looking for the frame to move.
     */
    private fun report(moved: ByMoved) {
        process?.jumps?.moved(moved)
        val text = moved.report() ?: return
        val console = executionResult?.executionConsole as? ConsoleView ?: return
        val type =
            if (moved.refused) ConsoleViewContentType.ERROR_OUTPUT
            else ConsoleViewContentType.SYSTEM_OUTPUT
        console.print("$text\n", type)
    }

    /**
     * Puts what a Reset Frame did on the run console, beside a jump's report and for the same
     * reasons: in sequence with the session, and only when there is something a person could not
     * see from the frame now on screen ([ByRestarting.report]). A refusal is error output, since
     * bpd answers it with `success` and the platform shows nothing.
     */
    private fun report(restarting: ByRestarting) {
        val text = restarting.report() ?: return
        val console = executionResult?.executionConsole as? ConsoleView ?: return
        val type =
            if (restarting is ByRestarting.Refused) ConsoleViewContentType.ERROR_OUTPUT
            else ConsoleViewContentType.SYSTEM_OUTPUT
        console.print("$text\n", type)
    }

    override fun createXDebugProcess(
        session: XDebugSession,
        dapDebugSession: DapDebugSession,
        xDebugProcessScope: CoroutineScope,
        globalScope: CoroutineScope,
        debugAdapterDescriptor: DebugAdapterDescriptor<*>,
        executionEnvironment: ExecutionEnvironment,
        executionResult: ExecutionResult?,
        startRequestType: DapStartRequest,
        startRequestArguments: Map<String, Any?>,
    ): DapXDebugProcess {
        val link = ByRecompositionRequests(dapDebugSession).also { recompositionLink = it }
        return ByDapXDebugProcess(
            session,
            dapDebugSession,
            xDebugProcessScope,
            globalScope,
            debugAdapterDescriptor,
            executionEnvironment,
            executionResult,
            startRequestType,
            startArguments(startRequestArguments),
            // The run profile's copy is gone by now — `configureProfileState` consumes it — but
            // this is the descriptor's own field and lives as long as the session. A session with
            // no setup at all never reached `launchDebugAdapter`, so the value is moot, and null is
            // the safe way to be wrong: it costs at most a duplicate of output the console already
            // has, and a hot reload button for a session nothing could have been reloaded in.
            backend = backend,
            // The record's *path*, not what is in it. The wrapper writes the runner `by run` chose
            // into this file, and `by run` has not chosen one yet when the process is built — so
            // reading it here is reading a file that does not exist. It is read when hot reload
            // asks, by which time the program is running and the record is complete.
            run = run,
            recompositionLink = link,
            letsArrivalGo = child?.stopsOnEntry == false,
        ).also { process = it }
    }

    /** The session's process, once [createXDebugProcess] has made it: where a jump's outcome goes. */
    @Volatile
    private var process: ByDapXDebugProcess? = null

    /**
     * The arguments the session is started with: [provided], as the launch-arguments provider built
     * them, completed from what `by run` recorded when the session is a bpd one, and from what the
     * bootstrap reported when it is a debugpy one ([ByDebuggeeInfo.attachArguments]).
     *
     * The provider runs before `by run` has chosen the program, so it cannot name it, and the
     * platform takes the arguments now, when the process is built — before `by run` has started.
     * What it does with them happens later: it reads them to build the `launch` request, after
     * `initialize`, by which time [launchDebugAdapter] has read the record that names the program.
     * So a bpd session's arguments are a map whose contents are that record's, read the first time
     * anything reads the map. A bpd session with no record by then is one whose adapter was never
     * reached, and has nothing to launch.
     *
     * The launch also says what this plugin reads of bpd's events and whether to stream the
     * recompositions ([ByBpdRecord.Ready.launchArguments]). The watch is read from the preference
     * here, when the platform builds the `launch`. And the exception classes and suspend policies
     * the session's breakpoints hold, which the handlers registered before the adapter was reached
     * ([ByBreakpointChannel]), so both are in force before the program runs a line.
     */
    private fun startArguments(provided: Map<String, Any?>): Map<String, Any?> = when {
        // bpd wrote a child's arguments itself, out of the parent's launch; they are complete
        child != null -> provided

        // an attach has no record to complete it from: it names the process already. It says what
        // this plugin reads and the breakpoints' channel as a launch does, read as late as a
        // launch's, when the platform builds the request
        attach != null -> ByRecordedArguments {
            provided + mapOf(
                ByBpdRecord.UNDERSTANDS to ByBpdEvents.UNDERSTOOD,
                ByBpdRecord.WATCH_RECOMPOSITIONS to ByRecompositionSession.getInstance(project).watchesFromTheStart,
            ) + process?.breakpoints?.launchArguments().orEmpty()
        }

        setup?.backend == ByDebugBackend.BPD -> ByRecordedArguments {
            val record = bpdRecord ?: throw ExecutionException(BasedPythonBundle.message("debug.error.noSetup"))
            record.launchArguments(
                provided,
                watchRecompositions = ByRecompositionSession.getInstance(project).watchesFromTheStart,
            ) + process?.breakpoints?.launchArguments().orEmpty() +
                (DEBUG_CHILDREN to (record is ByBpdRecord.Ready && ByDebuggerSettings.getInstance().debugsChildren))
        }

        // the runner the bootstrap was loaded into is only known once it has reported, which is
        // also what [launchDebugAdapter] waits for before the platform can send the `attach`
        setup?.backend == ByDebugBackend.DEBUGPY -> ByRecordedArguments {
            val info = debuggee ?: throw ExecutionException(BasedPythonBundle.message("debug.error.noSetup"))
            info.attachArguments(provided)
        }

        else -> provided
    }

    /** What a debugpy session's bootstrap reported, once [launchDebugAdapter] has read it. */
    @Volatile
    private var debuggee: ByDebuggeeInfo? = null

    /**
     * Report why the session cannot start, then abort without the platform reporting it again.
     *
     * The platform reports a failed adapter launch itself, as "failed to launch" and the adapter's
     * name, and says nothing more: whatever sentence the exception carried stays in the log. A
     * missing `debugpy` is an ordinary, one-command-away situation, and a bpd that could not be
     * found is a sentence about where it was looked for; each gets a notification that says so,
     * with the command on it when there is one. [CantRunException.CustomProcessedCantRunException]
     * is the platform's word for "already reported", which it stops the session on quietly.
     *
     * The debuggee is killed on the way out. The bootstrap reports a failure at interpreter startup
     * — before the program body runs — so without this the user would press Debug, get no
     * breakpoints, and still have the program run to completion with all its side effects.
     */
    private fun fail(message: String, install: ByDebugpyInstall?, processHandler: ProcessHandler?): Nothing {
        processHandler?.destroyProcess()
        reportDebugStartFailure(project, message, install)
        throw CantRunException.CustomProcessedCantRunException()
    }

    /**
     * Says what the bootstrap found wrong with a session that is otherwise healthy: two `.by` files
     * transpiled to one module, of which only the last runs, or why it could not look.
     */
    private fun reportCollisions(info: ByDebuggeeInfo) {
        val collisions = info.realCollisions
        val detail = when {
            collisions.isNotEmpty() -> describeCollisions(collisions)
            info.message != null -> info.message
            else -> return
        }
        LOG.warn("basedpython debug session started with a .by file that does not run: $detail")
        ByCli.notifyWarning(
            project,
            BasedPythonBundle.message("debug.warning.collision.title"),
            detail,
        )
    }

    /**
     * Names the sources that collided and which of them actually ran, because the survivor is the
     * only one whose code exists at runtime.
     */
    private fun describeCollisions(collisions: List<ByGeneratedCollision>): String =
        collisions.joinToString("\n") { collision ->
            val sources = collision.sources.orEmpty().map { PathUtil.getFileName(it) to it }
            val survivor = sources.last().second
            BasedPythonBundle.message(
                "debug.warning.collision",
                sources.joinToString(", ") { it.second },
                PathUtil.getFileName(collision.generated.orEmpty()),
                survivor,
            )
        }

    private companion object {
        private val LOG = Logger.getInstance(ByDebugAdapterDescriptor::class.java)

        private const val LOCALHOST = "127.0.0.1"

        /** What starts bpd speaking DAP on its own stdin and stdout. */
        private const val BPD_DAP = "dap"

        /** What `by run` starts the program through, in front of the interpreter it chose. */
        private const val BY_LAUNCHER_FLAG = "--launcher"

        /**
         * bpd's launch field for taking up the program's children. Sent only to an adapter that
         * listens: bpd refuses it, and with it the whole launch, from one it cannot reach a second
         * time ([ByBpdRecord.Ready]). A bpd from before it ignores the field and debugs the parent
         * alone, as it always did.
         */
        private const val DEBUG_CHILDREN = "debugChildren"
        private const val PYDEVD_DISABLE_FILE_VALIDATION = "PYDEVD_DISABLE_FILE_VALIDATION"

        /** The bootstrap only writes its report once the port is open, so this is a formality. */
        private const val CONNECTION_ATTEMPTS = 5
        private const val CONNECTION_INTERVAL_MS = 200L
    }
}

/**
 * Says why a bpd session could not start when `by run` ends on its own before the wrapper's record
 * was complete — a refused interpreter, a transpile error — in `by run`'s own words.
 *
 * On the process rather than in [ByDebugAdapterDescriptor.launchDebugAdapter], because the platform
 * stops the debug session the moment the process ends: that cancels the adapter launch's wait
 * before it sees the end, or — when `by run` refuses faster than the session gets that far — before
 * the launch has begun at all. A cancelled start is one the platform reports nothing about. The
 * launch's own failure and this share [ByDebugSetup.settle], so a start is reported once.
 */
private class EndedBeforeAttaching(private val project: Project, private val setup: ByDebugSetup) : ProcessListener {
    override fun processTerminated(event: ProcessEvent) {
        val why = ByBpdConnection.endedBeforeAttaching(setup.infoFile, setup.said) ?: return
        if (setup.settle()) reportDebugStartFailure(project, why, install = null)
    }
}

/**
 * A map whose entries are computed the first time anything reads it.
 *
 * What [ByDebugAdapterDescriptor.startArguments] hands the platform for a bpd session: the platform
 * takes a session's start arguments when it builds the process and reads them only to send
 * `launch`, and the program they name is not known until between the two.
 */
private class ByRecordedArguments(resolve: () -> Map<String, Any?>) : AbstractMap<String, Any?>() {
    private val resolved by lazy(resolve)

    override val entries: Set<Map.Entry<String, Any?>> get() = resolved.entries
}

/**
 * The stock DAP process with the run configuration's own process put back.
 *
 * `DapXDebugProcess` assumes the adapter owns the debuggee and so gives the session a process
 * handler of its own. Here the IDE launched `by run` itself, and that process is what the user
 * needs to see: the transpile step and its diagnostics, which never travel over DAP whichever
 * backend is running. Reusing its handler also makes the debug session end when `by run` ends, and
 * Stop kill the right process. Its console is put back by the descriptor's customization
 * ([ByDebugAdapterDescriptor]), which is also where the program's output is filed.
 *
 * Internal rather than private because [dev.basedpython.pycharm.debug.hotswap.ByHotSwapEnabler] and
 * [dev.basedpython.pycharm.debug.recompose.ByRecompositionListener] have to recognise one: the
 * platform hands their extension points a bare `XDebugProcess`, and which debugger is behind it is a
 * fact only this class holds.
 *
 * @param backend which debugger drives this session, or null for one that never started
 */
internal class ByDapXDebugProcess(
    session: XDebugSession,
    dapDebugSession: DapDebugSession,
    private val xDebugProcessScope: CoroutineScope,
    globalScope: CoroutineScope,
    debugAdapterDescriptor: DebugAdapterDescriptor<*>,
    executionEnvironment: ExecutionEnvironment,
    private val result: ExecutionResult?,
    startRequestType: DapStartRequest,
    startRequestArguments: Map<String, Any?>,
    val backend: ByDebugBackend?,
    /**
     * The program a bpd session debugs: the file the wrapper writes what `by run` chose into, and
     * whether `by run` runs it in place.
     *
     * Where the program's directory comes from, and the one thing about a bpd session the IDE cannot
     * work out for itself: the directory is chosen inside `by run`, so nothing here knows it until
     * the program has started. Kept as the record's path rather than its contents because this is
     * built *before* that happens — see [ByBpdRun.runnerDirectory]. Null for a session that is not
     * bpd's.
     */
    val run: ByBpdRun?,
    /** What this session's recomposition requests are sent through, and known by. */
    internal val recompositionLink: ByRecompositionLink,
    /**
     * Whether this session is a child's that the user did not ask to stop at its start
     * ([ByChildSession.stopsOnEntry]). bpd holds a taken-up child and announces where it is held —
     * `runserver`'s serving child at its interpreter's startup, before a line of Django has run — so
     * without letting it go here, every start and every reload of the server would stop the IDE in
     * a session with no line to show.
     */
    private val letsArrivalGo: Boolean = false,
) : DapXDebugProcess(
    session,
    dapDebugSession,
    xDebugProcessScope,
    globalScope,
    debugAdapterDescriptor,
    executionEnvironment,
    result,
    startRequestType,
    startRequestArguments,
) {
    override fun doGetProcessHandler(): ProcessHandler? = result?.processHandler ?: super.doGetProcessHandler()

    /**
     * What the session's breakpoints say beside DAP's requests: their exception classes and suspend
     * policies, bpd's own channel ([ByBreakpointChannel]). Sent whole once the platform has the
     * launch's answer — its state leaves `Connecting` — and on every change after.
     */
    internal val breakpoints = ByBreakpointChannel(dapDebugSession, session, backend)

    /** The exception breakpoints' handler: *Any exception*'s filters, and the classes through [breakpoints]. */
    private val exceptions = ByExceptionBreakpointHandler(dapDebugSession, breakpoints) {
        ByExceptionBreakpointHandler.defaultIn(session.project)
    }

    /** The data breakpoints this session made (*Stop When Written*), which end with it. */
    internal val dataBreakpoints = ByDataBreakpointHandler(dapDebugSession, session, xDebugProcessScope)

    /**
     * Whether the adapter answers DAP's `terminate`, which asks it to end the debuggee gracefully —
     * for bpd, also that it passes a SIGTERM it is sent on to the program. Read by Stop, through
     * [dev.basedpython.pycharm.run.ByCommandLineState.signalReachesProgram]; false until the adapter
     * has said.
     */
    @Volatile
    var adapterEndsGracefully: Boolean = false
        private set

    init {
        // an attached session's process stands for the session alone ([ByAttachedProcess]), so it
        // ends when the session does, however that is: the program exiting, or bpd refusing it
        (result?.processHandler as? ByAttachedProcess)?.let { attached ->
            dapDebugSession.sessionStopped.invokeOnCompletion { attached.ended() }
        }
        dapDebugSession.sessionStopped.invokeOnCompletion { dataBreakpoints.removeOwn() }
        xDebugProcessScope.launch {
            sessionState.first { it == DapXDebugSessionState.Running || it == DapXDebugSessionState.Paused }
            breakpoints.started()
        }
        xDebugProcessScope.launch {
            dapDebugSession.capabilities.collect { adapterEndsGracefully = it.supportsTerminateRequest == true }
        }
        session.addSessionListener(object : XDebugSessionListener {
            override fun sessionPaused() = breakpoints.paused()
        })
        exceptions.keepDefaultAsSet()
    }

    /**
     * The platform's handlers, with [ByDapSourceBreakpointHandler] in place of its own for `.by` line
     * breakpoints — the one that decides which of them the adapter only logs, and says what each
     * one's hit holds — and [ByExceptionBreakpointHandler] for the exception breakpoints, which
     * `DapXDebugProcess` has no handler for: without it the exception type would be a checkbox that
     * changed nothing.
     */
    private val handlers: Array<XBreakpointHandler<*>> by lazy {
        val platform = super.getBreakpointHandlers()
            .map { if (it.breakpointTypeClass == ByLineBreakpointType::class.java) ByDapSourceBreakpointHandler(dapDebugSession, session, breakpoints) else it }
        (platform + exceptions + ByCatchpointHandler(breakpoints) + dataBreakpoints).toTypedArray()
    }

    override fun getBreakpointHandlers(): Array<XBreakpointHandler<*>> = handlers

    /** Reset Frame, with bpd's refusal rendered rather than handed on raw ([ByDropFrameHandler]). */
    private val dropFrames: XDropFrameHandler? by lazy {
        super.getDropFrameHandler()?.let { ByDropFrameHandler(it, session.project) }
    }

    override fun getDropFrameHandler(): XDropFrameHandler? = dropFrames

    /** The *Console* tab with a basedpython prompt under the run's console ([ByDebugPrompt]). */
    override fun createTabLayouter(): XDebugTabLayouter = object : XDebugTabLayouter() {
        override fun registerConsoleContent(ui: RunnerLayoutUi, console: ExecutionConsole): Content {
            val prompt = ByDebugPrompt(session, xDebugProcessScope)
            return super.registerConsoleContent(ui, prompt.UnderConsole(console)).also { it.setDisposer(prompt) }
        }
    }

    /** Jump To Cursor in this session: what [ByJumpToCursorAction] asks the adapter through. */
    internal val jumps = ByJumps(session, dapDebugSession, xDebugProcessScope, backend)

    /** Whether this session's first stop has been seen: the only one that can be a child's arrival. */
    private val arrived = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * A child's arrival is resumed rather than shown: the first stop of a session that
     * [letsArrivalGo], when bpd gave it DAP's `entry` reason — what it gives a child held at its
     * startup or at the line that forked, which has run nothing of its own. Any other first stop is a
     * breakpoint or an exception the user does want to see. By the time bpd announces it, the
     * platform has sent the session's breakpoints and `configurationDone`, so they are bound when it
     * runs.
     *
     * A data breakpoint's stop is that breakpoint's ([dataBreakpointHit]). An exception stop no
     * enabled breakpoint claims is shown as a pause rather than let go
     * ([ByUnclaimedStop]).
     */
    override suspend fun applySuspendContext(context: DapXSuspendContext) {
        if (!arrived.getAndSet(true) && letsArrivalGo && isArrival(context)) {
            resume(context)
            return
        }
        dataBreakpointHit(context)?.let { hit ->
            if (hit.isEnabled && session.breakpointReached(hit, null, context)) {
                sessionState.value = DapXDebugSessionState.Paused
            } else {
                resume(context)
            }
            return
        }
        if (ByUnclaimedStop.isShown(context)) {
            session.positionReached(context, true)
            sessionState.value = DapXDebugSessionState.Paused
            return
        }
        super.applySuspendContext(context)
        sayFramelessCatch(context)
    }

    /**
     * A catchpoint's stop on a thread with no python frame — an `atexit` callback that is a builtin,
     * a thread started on one — has an empty stack, so there is no frame for [ByStopDescription] to
     * put what was caught on, and the editor shows nothing. Said on the console instead. Measured
     * against bpd 6cbd61f: `atexit.register(os.remove, …)` under a catchpoint on `os.remove` stops
     * with `stackFrames: []`.
     */
    private fun sayFramelessCatch(context: DapXSuspendContext) {
        if (context.activeExecutionStack?.topFrame != null) return
        val caught = ByStopDescription.of((context.activeThread?.state as? DapThreadState.Paused)?.rawEvent) ?: return
        session.consoleView?.print(caught + "\n", ConsoleViewContentType.SYSTEM_OUTPUT)
    }

    /**
     * The data breakpoint a stop is for. The platform knows none of them — it sends only the
     * breakpoints it holds — so it reads bpd's id as no breakpoint of its own and falls back to the
     * line breakpoints on the line the write was made on, as if one of them had fired.
     */
    private fun dataBreakpointHit(context: DapXSuspendContext): XBreakpoint<*>? {
        val event = (context.activeThread?.state as? DapThreadState.Paused)?.rawEvent ?: return null
        if (event.reason != StopReason.DataBreakpoint) return null
        return event.hitBreakpointIds.orEmpty().firstNotNullOfOrNull { dataBreakpoints.breakpointOf(it.id) }
    }

    private fun isArrival(context: DapXSuspendContext): Boolean =
        (context.activeThread?.state as? DapThreadState.Paused)?.rawEvent?.reason == StopReason.Entry
}

/**
 * The run configuration's console, and the adapter's `output` events filed on it when they are the
 * program's only voice — by what DAP says each category means rather than by what the platform
 * assumes.
 *
 * Under debugpy nothing is printed: the console is attached to the real `by run` process, which the
 * interpreter is a child of, so every event is a *second* copy of text the user already has — and
 * debugpy's adapter opens each session with two bare events reading `ptvsd` and `debugpy` that
 * landed in front of the program's first line.
 *
 * Under bpd the opposite holds and dropping them was a bug: bpd starts the interpreter itself and
 * captures its streams, and the wrapper points `bpd dap`'s stdout at the record file, so a program's
 * output reaches the IDE **only** as these events. (`by run`'s own diagnostics are unaffected either
 * way — they are on the process the IDE started, and were never on this path.) So the program's
 * stdout and stderr are handed to that process, as if it had written them, and reach the console,
 * a test run's results tree and everything else that reads a run's output from there
 * ([ByAdapterOutput.deliver]); only the adapter's own remarks are printed on the console directly.
 *
 * The categories are [ByAdapterOutput]'s to interpret; the platform maps everything that is not
 * `console` or `stderr` onto stdout, which would print `telemetry` at a person and bury `important`
 * — the category bpd reserves for the messages that must not scroll past.
 *
 * The platform prints these from a pump on its global scope, not the process's, so output still in
 * the channel when Stop is pressed or the program ends is not dropped — under bpd, that would be the
 * last thing the program printed.
 */
private class ByOutputSupport(private val backend: () -> ByDebugBackend?) : DapExecutionUiSupport() {

    override fun createConsole(context: DapExecutionUiContext): ExecutionConsole =
        context.executionResult?.executionConsole ?: super.createConsole(context)

    override fun formatAndPrintOutput(context: DapExecutionUiContext, event: OutputEventArguments) {
        if (backend()?.ownsDebuggeeOutput != true) return
        ByAdapterOutput.deliver(event.category?.value, event.output, context.executionResult?.processHandler, context.session.consoleView)
    }
}
