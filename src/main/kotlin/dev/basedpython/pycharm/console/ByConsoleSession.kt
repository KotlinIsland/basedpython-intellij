package dev.basedpython.pycharm.console

import com.intellij.execution.console.LanguageConsoleBuilder
import com.intellij.execution.console.LanguageConsoleImpl
import com.intellij.execution.console.LanguageConsoleView
import com.intellij.execution.filters.HyperlinkInfo
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.process.OSProcessUtil
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil
import dev.basedpython.pycharm.lang.BasedPythonLanguage
import dev.basedpython.pycharm.lsp.ByCommandFlags
import dev.basedpython.pycharm.lsp.ByLspServerSupportProvider
import dev.basedpython.pycharm.lsp.awaitByServer
import dev.basedpython.pycharm.run.ByCommonOptions
import dev.basedpython.pycharm.run.ByProcessHandler
import dev.basedpython.pycharm.run.byCommandLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

private val LOG = Logger.getInstance(ByConsoleSession::class.java)

/**
 * One basedpython console: a `by repl` process talked to through its standard streams, and the
 * language console it is typed into.
 *
 * `by repl` runs in the project as `by run` would, with `--session-file` keeping the session's source
 * for completion ([ByConsoleDocument]). What is typed is written to its standard input as
 * [ByReplInput] decides: an input framed as a paste ([ByConsoleText.framed]), so it is one input
 * whatever it holds, and a line the program reads — `input()` — as it is, which `--events` tells the
 * two apart by ([ByReplEvents]). What the program prints, the values the session shows and its
 * tracebacks are the process's output. Enter is [ByConsoleExecuteHandler]'s.
 *
 * Interrupting sends `SIGINT` to `by repl` alone, which passes it on to the interpreter: the input
 * running raises `KeyboardInterrupt` and the session carries on.
 *
 * Every input `by repl` reads is numbered, run or refused, and its tracebacks and diagnostics name it
 * `<by-input-N>`; the console keeps where each one is in its history, so those names link there.
 */
internal class ByConsoleSession private constructor(
    val project: Project,
    private val handler: KillableColoredProcessHandler,
    private val sessionFile: Path,
    private val events: ByReplEvents?,
    id: Int,
    ownsConsole: Boolean,
) : Disposable {

    val document = ByConsoleDocument("untitled:basedpython-console-$id.by")

    /** Writes to `by repl`'s standard input one at a time and in order, never on the EDT: a pipe can be full. */
    private val input = AppExecutorUtil.createBoundedApplicationPoolExecutor("basedpython console input", 1)

    /** Where each input numbered so far is in the history, by its number. */
    private val inputs = java.util.concurrent.ConcurrentHashMap<Int, SentInput>()
    private val numbered = AtomicInteger()

    /**
     * Each input sent and what became of it, drawn as a card in the history ([ByConsoleBlockFrames]).
     * Only with [events]: a `by` that cannot say what it reads cannot say when an input finished either.
     */
    private val blocks = ByConsoleBlocks()

    /**
     * How each submission is written. With no [events] — a `by` from before `--events` — everything
     * is an input, framed, as it was before there was a way to know.
     */
    private val reader = ByReplInput(
        write = ::write,
        sentAsInput = { submission ->
            // numbered as `by repl` numbers it, whether or not the console found where it printed it
            val number = numbered.incrementAndGet()
            (submission.place as? SentInput)?.let { sent ->
                inputs[number] = sent
                if (events != null) blocks.sent(number, sent.marker)
            }
        },
        alwaysInput = events == null,
    )

    /**
     * Whether what is typed now is a line for the program or the rest of an input rather than an input
     * of its own: Enter sends it as it is then, without asking `by` whether it is whole.
     */
    val readsLine: Boolean get() = reader.readsLine

    val executeHandler = ByConsoleExecuteHandler(this)

    val console: LanguageConsoleView = LanguageConsoleBuilder()
        .processHandler(handler)
        // the cards mark each input; the platform's marks would land in the wrong place beside them
        .gutterContentProvider(if (events != null) ByConsoleCardGutter else null)
        .initActions(executeHandler, HISTORY_TYPE)
        .build(project, BasedPythonLanguage)
        .also { console ->
            console.prompt = PROMPT
            console.addMessageFilter(ByConsoleInputFilter(this))
            ByConsoleExecuteHandler.registerRunNow(console, executeHandler)
            console.attachToProcess(handler)
        }

    init {
        if (events != null) (console as? LanguageConsoleImpl)?.let { ByConsoleBlockFrames(it.historyViewer, blocks, this) }
    }

    /** Done once `by repl` first waits for an input; at once with a `by` that cannot say. */
    private val firstInput = java.util.concurrent.CompletableFuture<Unit>().also { if (events == null) it.complete(Unit) }

    /**
     * Runs [action] on the EDT once `by repl` first waits for an input, as the *Django Console*'s
     * `django.setup()` waits. Run before that, an input printed to the history reached the process
     * twice on one line, once as the console's user input and once framed (measured in 263.7307).
     */
    fun whenReady(action: () -> Unit) {
        firstInput.thenRun {
            ApplicationManager.getApplication().invokeLater({ if (isRunning) action() }, project.disposed)
        }
    }

    /** The console's input file, which completion is asked from. */
    val inputFile: VirtualFile get() = console.virtualFile

    val isRunning: Boolean get() = !handler.isProcessTerminated

    init {
        // a tab of the tool window is the session's, and goes with it; a run's tab is the run's, and the session goes with it
        if (ownsConsole) Disposer.register(this, console) else Disposer.register(console, this)
        handler.addProcessListener(object : ProcessListener {
            override fun processTerminated(event: ProcessEvent) {
                document.close()
            }
        })
        events?.listen { event ->
            if (event is ByReplEvents.Event.Finished) blocks.finished(event.number, event.ran)
            if (event is ByReplEvents.Event.Waiting) {
                if (event.reading == ByReplEvents.Reading.INPUT) firstInput.complete(Unit)
                reader.reading(event.reading)
                ApplicationManager.getApplication().invokeLater({ if (!console.consoleEditor.isDisposed) console.prompt = promptFor(event.reading) }, project.disposed)
            }
        }
        handler.startNotify()
    }

    /** The session's source as `by repl` keeps it: the inputs that ran, each ending in a newline. */
    fun sessionSource(): String =
        try {
            Files.readString(sessionFile)
        } catch (e: java.io.IOException) {
            LOG.debug("could not read the session file", e)
            ""
        }

    /**
     * Runs [text] as though it had been typed and run with Ctrl+Enter — for an editor sending a line or
     * a selection — and puts back what was being typed. On the EDT.
     *
     * Through the input rather than printed into the history as the console's *user input*: a console
     * attached to a process writes what is printed as user input to the process too, so the input
     * reached `by repl` twice, once unframed.
     */
    fun execute(text: String) {
        val editor = console.consoleEditor
        val typed = editor.document.text
        val caret = editor.caretModel.offset
        console.setInputText(text)
        executeHandler.runNow(console)
        console.setInputText(typed)
        editor.caretModel.moveToOffset(caret.coerceAtMost(editor.document.textLength))
    }

    /**
     * Sends [text], just printed to the history, to `by repl`: as one input when the session reads its
     * next input, remembered under the number `by repl` gives it, and as a line when the program reads
     * one. On the EDT, where the history is.
     */
    fun send(text: String) {
        reader.submit(ByReplInput.Submission(text, locate(text)))
    }

    private fun write(text: String) {
        if (handler.isProcessTerminated) return
        val stream = handler.processInput
        input.execute {
            try {
                stream.write(text.toByteArray(Charsets.UTF_8))
                stream.flush()
            } catch (e: java.io.IOException) {
                LOG.info("could not write to by repl", e)
            }
        }
    }

    /**
     * Where [text], which ends the history, is: the history's last lines, each the prompt the console
     * printed before it and then the text's own line.
     */
    private fun locate(text: String): SentInput? {
        val history = (console as? LanguageConsoleImpl)?.let { console ->
            // the input is still in the console's buffer; it is printed before anything printed after it
            console.flushDeferredText()
            console.historyViewer.document
        } ?: return null
        // one line of the history each, a last empty one included: the console prints the input and then a line break
        val lines = text.split('\n')
        val end = history.textLength
        if (end == 0 || history.charsSequence[end - 1] != '\n') return null
        val first = history.getLineNumber(end) - lines.size
        if (first < 0) return null
        val prefixes = lines.mapIndexed { index, line ->
            val historyLine = first + index
            (history.getLineEndOffset(historyLine) - history.getLineStartOffset(historyLine) - line.length).coerceAtLeast(0)
        }
        val marker = history.createRangeMarker(history.getLineStartOffset(first), history.getLineEndOffset(first + lines.size - 1))
        return SentInput(marker, prefixes)
    }

    /** Where `<by-input-[number]>`'s [line] and [column], 1-based, are in the history, if it is still there. */
    fun historyOffset(number: Int, line: Int, column: Int): Int? {
        val sent = inputs[number] ?: return null
        if (!sent.marker.isValid) return null
        val history = sent.marker.document
        val index = (line - 1).coerceIn(0, sent.prefixes.size - 1)
        val historyLine = history.getLineNumber(sent.marker.startOffset) + index
        if (historyLine >= history.lineCount) return null
        val start = history.getLineStartOffset(historyLine) + sent.prefixes[index]
        return (start + column - 1).coerceAtMost(history.getLineEndOffset(historyLine))
    }

    /** Links to [offset] in the history. */
    fun historyLink(offset: Int): HyperlinkInfo = HyperlinkInfo {
        val viewer = (console as? LanguageConsoleImpl)?.historyViewer ?: return@HyperlinkInfo
        if (offset > viewer.document.textLength) return@HyperlinkInfo
        viewer.caretModel.moveToOffset(offset)
        viewer.scrollingModel.scrollToCaret(com.intellij.openapi.editor.ScrollType.CENTER)
    }

    /** Whether [interrupt] can reach the input running: `SIGINT` is a Unix signal. */
    val canInterrupt: Boolean get() = SystemInfo.isUnix && isRunning

    /** Interrupts the input running with a `KeyboardInterrupt`; the session carries on. */
    fun interrupt() {
        if (!canInterrupt) return
        // `by repl` alone, which passes it on to the interpreter it runs the session in. Sent to every
        // process of the tree, as a terminal signals its whole process group, it reached the
        // interpreter twice: measured against `by` c71e71d65f07, an input that caught one
        // KeyboardInterrupt died of a second
        // SIGINT, on Unix
        OSProcessUtil.terminateProcessGracefully(handler.process.pid().toInt())
    }

    /**
     * Ends the session: a SIGTERM to `by repl`, which passes it on to the interpreter, and — for an
     * interpreter still running when Stop is pressed again — the whole tree killed, as the run
     * window's Stop does for a process that is slow to end.
     */
    fun stop() {
        if (handler.isProcessTerminating) handler.killProcess() else handler.destroyProcess()
    }

    /** Prints a line of the console's own, not the program's. */
    fun note(text: String) {
        console.print(text + "\n", ConsoleViewContentType.SYSTEM_OUTPUT)
    }

    /** The project's running `by`, or null; never starts one. */
    fun runningBy(): LspClient? =
        LspClientManager.getInstance(project).getClients(ByLspServerSupportProvider::class.java)
            .firstOrNull { it.state == LspServerState.Running }

    override fun dispose() {
        // nothing is left to show the session, or to Stop it again: the tree, not a signal it may ignore
        if (!handler.isProcessTerminated) handler.killProcess()
        events?.close()
        document.close()
        input.shutdown()
        try {
            Files.deleteIfExists(sessionFile)
        } catch (e: java.io.IOException) {
            LOG.debug("could not delete the session file", e)
        }
    }

    private class SentInput(val marker: RangeMarker, val prefixes: List<Int>)

    companion object {
        const val PROMPT = ">>> "

        /** What the console's prompt says while the program reads a line: nothing, as python's console shows `input()`'s own. */
        private const val PROGRAM_PROMPT = ""

        /** While an input sent unframed goes on. */
        private const val CONTINUATION_PROMPT = "... "

        private fun promptFor(reading: ByReplEvents.Reading): String = when (reading) {
            ByReplEvents.Reading.INPUT -> PROMPT
            ByReplEvents.Reading.CONTINUATION -> CONTINUATION_PROMPT
            ByReplEvents.Reading.PROGRAM -> PROGRAM_PROMPT
        }

        /** The console history's own kind, which the platform keeps the history under. */
        private const val HISTORY_TYPE = "basedpython"

        private val ids = AtomicInteger()

        /**
         * Starts `by repl` for [project] — in [module] first, as `by run` names one, when it is given.
         * Starts processes, so off the EDT; the console it returns is built on the EDT by [build].
         *
         * `--events` when this `by` takes it, as its language server says ([ByCommandFlags]): a `by`
         * that does not refuses the flag and starts no session, and is talked to as it was before,
         * every line an input. `--in-place` likewise ([ByCommandFlags.replsInPlace]): the session
         * imports the project's modules where they are, as a `by run` in place does, and a python it
         * starts imports them too; a `by` without it stages the project for the session, as before.
         * [waitForNewStart] is [awaitByServer]'s, for asking a `by` that is not running yet: false
         * under a modal progress, where a new start cannot finish.
         *
         * @throws com.intellij.execution.ExecutionException when no `by` can be found or started.
         */
        suspend fun startProcess(
            project: Project,
            module: String? = null,
            options: ByCommonOptions = ByCommonOptions(),
            fileEnvironment: Map<String, String> = emptyMap(),
            waitForNewStart: Boolean = true,
        ): Started {
            val flags = ByCommandFlags.of(project, waitForNewStart)
            // before the events' socket is opened, which a cancellation here would leave open
            val sessionFile = withContext(Dispatchers.IO) { Files.createTempFile("basedpython-console", ".by") }
            val events = if (flags.takes(ByCommandFlags.REPL, ByCommandFlags.REPL_EVENTS)) ByReplEvents.open() else null
            val commandLine = try {
                byCommandLine(
                    project = project,
                    options = options,
                    arguments = replArguments(sessionFile, flags, events?.port, module),
                    infrastructureEnv = events?.let { mapOf(ByReplEvents.ENV_TOKEN to it.token) }.orEmpty(),
                    // the session imports the project's modules as a program does
                    workingDirectoryOnPath = !flags.replsInPlace,
                    fileEnvironment = fileEnvironment,
                    flags = { flags },
                )
            } catch (e: com.intellij.execution.ExecutionException) {
                events?.close()
                throw e
            }
            // Stop as for `by run`: a SIGTERM to `by repl` alone, which passes it on to the
            // interpreter and exits with its status, and the tree killed by a second Stop. Before,
            // the tree was killed on the first: the session ended in 137
            val handler = ByProcessHandler(commandLine) { false }
            ProcessTerminatedListener.attach(handler)
            return Started(handler, sessionFile, events)
        }

        /**
         * `by repl`'s arguments for a session written to [sessionFile], with what this `by` takes of
         * them ([flags]): `--in-place` when its `by repl` takes it, `--events` on [eventsPort] when one
         * was opened, and [module] to start in.
         */
        internal fun replArguments(sessionFile: Path, flags: ByCommandFlags, eventsPort: Int?, module: String?): List<String> =
            buildList {
                addAll(listOf("repl", "--session-file", sessionFile.toString()))
                if (flags.replsInPlace) add(ByCommandFlags.IN_PLACE_FLAG)
                if (eventsPort != null) addAll(listOf("--events", eventsPort.toString()))
                if (module != null) addAll(listOf("--module", module))
            }

        /**
         * The console for a process [startProcess] started. On the EDT. [ownsConsole] when the console
         * is the session's own, as a tab of the tool window is, rather than a run's, which disposes it.
         */
        fun build(project: Project, started: Started, ownsConsole: Boolean = true): ByConsoleSession =
            ByConsoleSession(project, started.handler, started.sessionFile, started.events, ids.incrementAndGet(), ownsConsole)
    }

    /** A `by repl` [startProcess] started, and what the console talks to it through. */
    class Started(val handler: KillableColoredProcessHandler, val sessionFile: Path, val events: ByReplEvents?)
}
