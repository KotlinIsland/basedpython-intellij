package dev.basedpython.pycharm.run.test.tree

import com.intellij.execution.testframework.TestConsoleProperties
import com.intellij.execution.testframework.sm.ServiceMessageBuilder
import com.intellij.execution.testframework.sm.runner.GeneralTestEventsProcessor
import com.intellij.execution.testframework.sm.runner.OutputToGeneralTestEventsConverter
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage
import jetbrains.buildServer.messages.serviceMessages.ServiceMessageTypes
import jetbrains.buildServer.messages.serviceMessages.ServiceMessageVisitor
import java.nio.file.Path
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.test.report.ByTestReport
import dev.basedpython.pycharm.run.test.report.ByTestRunReports
import dev.basedpython.pycharm.run.test.report.ByTestSession
import dev.basedpython.pycharm.run.test.report.ByTestWorkers
import dev.basedpython.pycharm.util.BasedPythonBundle

/**
 * Bridges `by run pytest` output into the SMTRunner test tree.
 *
 * A `by` with a test reporter ([dev.basedpython.pycharm.run.test.ByPytest.REPORTER_VARIABLE]) writes
 * the run as TeamCity service messages itself, starting with `##teamcity[enteredTheMatrix]`. From that
 * message on, everything goes to the base converter untouched: the messages build the tree, with
 * pytest's report of each failure, a failed `==`'s expected and actual values, the `.by` line and
 * node id of each test, and its captured output, and pytest's own `-v` lines are just output.
 *
 * Until it arrives — plain pytest, or a `by` without the reporter — the base
 * [OutputToGeneralTestEventsConverter] hands us already-buffered, newline-consistent text via
 * [processConsistentText]. We run each line through the pure [ByTestOutputParser], turn the
 * resulting [ByTestEvent]s into TeamCity service messages (via the platform's
 * [ServiceMessageBuilder]), and re-feed those to the base converter so the standard
 * `GeneralTestEventsProcessor` builds the tree.
 *
 * The tree is built by node id, as a Django run's is, since under pytest-xdist several tests run at
 * once: a reporter's messages say which test each is of and which suite that is in. The messages made
 * here, and those of a `by` whose reporter gives no ids, tell of one test at a time, in order, so
 * [ByNodeIds] gives them theirs.
 *
 * Every test and suite is named by its key ([ByTestKeys], [ByTestKeyedMessages]): the project's file
 * and the test's `by/testItems` id, whichever run it was, which is what the platform keeps its last
 * result by and the editor looks it up by.
 *
 * A subtest is a test in its test, located by its test's key but with none of its own
 * ([ByTestKeys.subtestOf]); an xpass, which the tree would show as a pass, says so in its output, with
 * the reason `xfail` gave.
 *
 * What the reporter says beyond the standard messages is kept in [reports], and only there: each test's
 * `byTestReport`, and the run's `bySession` and `byWorkers`, which the platform would print, unconsumed, and warn of, and
 * each test's output taken apart, `by`'s report sections from what the test wrote to its standard error,
 * while every output message still reaches the console as it came.
 *
 * All recognized lines are consumed; unrecognized text still flows to the console
 * via the base implementation so nothing is lost.
 *
 * @param staged whether the run's node ids name a tree `by run` staged: false for a run in place or of
 *   plain pytest, null when that cannot be told; see [ByTestSources.sourceFile]
 * @param fromTarget the file of the project a run target's path is, for a run on one
 * @param reports where what the reporter says of each test beyond the standard messages is kept, null
 *   to keep none
 */
class ByTestEventsConverter internal constructor(
    testFrameworkName: String,
    consoleProperties: TestConsoleProperties,
    staged: Boolean? = null,
    fromTarget: ((String) -> Path?)? = null,
    private val reports: ByTestRunReports? = null,
) : OutputToGeneralTestEventsConverter(testFrameworkName, consoleProperties) {

    /**
     * A test file's suite is named after the `.by` file `by` staged it from ([ByProgramModel.stagedFile],
     * `by`'s answer), relative to the project, as the `.py` it ran as means nothing in a `.by` project;
     * a file `by` has not placed — a plain `.py` test, or before the answer — keeps pytest's path.
     */
    private val parser = ByTestOutputParser { staged ->
        val project = consoleProperties.project
        val source = ByProgramModel.getInstance(project).stagedFile(staged)
        val base = project.basePath?.let { LocalFileSystem.getInstance().findFileByPath(it) }
        source?.let { file -> base?.let { VfsUtilCore.getRelativePath(file, it) } } ?: staged
    }
    private val ids = ByNodeIds()
    private val keys = ByTestKeyedMessages(consoleProperties.project, staged, fromTarget)
    private var finished = false

    /** Whether the run's own reporter has said it speaks for the run; see the class comment. */
    private var reported = false

    /** Whether the reporter has started a suite or a test, after which pytest's header is over. */
    private var tested = false

    override fun processConsistentText(text: String, outputType: Key<*>) {
        if (!reported && text.trimStart().startsWith(ENTERED_THE_MATRIX)) {
            reported = true
            // nothing the parser opened can be closed by the reporter, which knows nothing of it
            for (event in parser.finish()) emit(event, outputType)
        }
        if (reported) {
            // pytest's header, before the first test: the root's summary shows it
            if (!tested && !text.startsWith(SERVICE_MESSAGE)) reports?.header(text)
            super.processConsistentText(text, outputType)
            return
        }
        var handledAny = false
        for (rawLine in text.split('\n')) {
            if (rawLine.isEmpty()) continue
            ROOTDIR.matchEntire(rawLine.trimEnd())?.let { keys.rootdir(it.groupValues[1]) }
            val events = parser.parseLine(rawLine)
            if (events.isEmpty()) continue
            handledAny = true
            for (event in events) emit(event, outputType)
        }
        if (!handledAny) {
            // Pass through plain output (e.g. compiler errors, banners) unchanged.
            super.processConsistentText(text, outputType)
        }
    }

    override fun flushBufferOnProcessTermination(exitCode: Int) {
        if (!finished) {
            finished = true
            for (event in parser.finish()) emit(event, KEY)
        }
        super.flushBufferOnProcessTermination(exitCode)
    }

    override fun setProcessor(processor: GeneralTestEventsProcessor?) {
        super.setProcessor(processor)
        if (processor != null) reports?.watch(processor)
    }

    override fun processServiceMessage(message: ServiceMessage, visitor: ServiceMessageVisitor) {
        if (message.messageName == ByTestReport.MESSAGE) {
            // the card's alone: the platform knows no such message, and would print it
            val nodeId = message.attributes[NODE_ID] ?: return
            val data = message.attributes[DATA] ?: return
            reports?.reported(nodeId, ByTestReport.parse(data))
            return
        }
        if (message.messageName == ByTestSession.MESSAGE) {
            // the summary's alone: the platform knows no such message, and would print it and log a warning
            val data = message.attributes[DATA] ?: return
            reports?.session = ByTestSession.parse(data)
            return
        }
        if (message.messageName == ByTestWorkers.MESSAGE) {
            // the summary's alone, as bySession is
            val data = message.attributes[DATA] ?: return
            reports?.workers = ByTestWorkers.parse(data)
            return
        }
        val keyed = keys.keyed(ids.identified(message))
        record(keyed)
        xpassed(keyed)?.let { super.processServiceMessage(it, visitor) }
        super.processServiceMessage(keyed, visitor)
    }

    /** Keeps what [message] says of its test's output and failure in [reports], for the card. */
    private fun record(message: ServiceMessage) {
        val reports = reports ?: return
        val attributes = message.attributes
        if (message.messageName == ServiceMessageTypes.TEST_SUITE_STARTED || message.messageName == ServiceMessageTypes.TEST_STARTED) tested = true
        val nodeId = attributes[NODE_ID] ?: return
        when (message.messageName) {
            ServiceMessageTypes.TEST_STARTED -> if (attributes[SUBTEST] == "true") reports.recorder(nodeId).subtest = true
            ServiceMessageTypes.TEST_STD_OUT -> attributes[OUT]?.let { reports.recorder(nodeId).stdout(it) }
            ServiceMessageTypes.TEST_STD_ERR -> {
                val text = attributes[OUT] ?: return
                val section = attributes[BY_SECTION]
                if (section == null) reports.recorder(nodeId).stderr(text) else reports.recorder(nodeId).section(section, attributes[PHASE], text)
            }
            ServiceMessageTypes.TEST_FAILED -> attributes[DETAILS]?.let { reports.recorder(nodeId).details = it }
        }
    }

    /**
     * What says a test passed where `xfail` expected it to fail, in its output, before [finished] says it
     * finished, `outcome='xpassed'`, with the reason `xfail` gave, its `message`: its row is a pass, and
     * nothing else tells it from one. An xfail's row is a skip's, and its output says `expected failure:`
     * and the reason, the message `by` gives it.
     */
    private fun xpassed(finished: ServiceMessage): ServiceMessage? {
        if (finished.messageName != ServiceMessageTypes.TEST_FINISHED || finished.attributes[OUTCOME] != XPASSED) return null
        val name = finished.attributes[NAME] ?: return null
        val reason = finished.attributes[MESSAGE]?.takeIf { it.isNotBlank() }
        val said = reason?.let { BasedPythonBundle.message("testOutcome.xpassed.reason", it) } ?: BasedPythonBundle.message("testOutcome.xpassed")
        val builder = ServiceMessageBuilder.testStdOut(name).addAttribute(OUT, said + "\n")
        finished.attributes[NODE_ID]?.let { builder.addAttribute(NODE_ID, it) }
        return ServiceMessage.parse(builder.toString())
    }

    /** Translate one [ByTestEvent] to a [ServiceMessageBuilder] and feed it back. */
    private fun emit(event: ByTestEvent, outputType: Key<*>) {
        val builder: ServiceMessageBuilder = when (event) {
            is ByTestEvent.TestSuiteStarted ->
                ServiceMessageBuilder.testSuiteStarted(event.name)
                    .also { b -> event.locationHint?.let { b.addAttribute("locationHint", it) } }

            is ByTestEvent.SuiteFinished ->
                ServiceMessageBuilder.testSuiteFinished(event.name)

            is ByTestEvent.TestStarted ->
                ServiceMessageBuilder.testStarted(event.name)
                    .also { b -> event.locationHint?.let { b.addAttribute("locationHint", it) } }
                    .addAttribute("captureStandardOutput", "true")

            // a test that finished without failing passed, and the parser says next that it finished
            is ByTestEvent.TestPassed -> return

            is ByTestEvent.TestFailed ->
                ServiceMessageBuilder.testFailed(event.name)
                    .addAttribute("message", event.message)
                    .also { if (event.details.isNotEmpty()) it.addAttribute("details", event.details) }

            is ByTestEvent.TestIgnored ->
                ServiceMessageBuilder.testIgnored(event.name)
                    .also { if (event.message.isNotEmpty()) it.addAttribute("message", event.message) }

            is ByTestEvent.TestFinished ->
                ServiceMessageBuilder.testFinished(event.name)
        }
        super.processConsistentText(builder.toString() + "\n", outputType)
    }

    private companion object {
        val KEY: Key<*> = Key.create<Any>("by.test.flush")

        /** The message a TeamCity reporter starts with, before its first test. */
        const val ENTERED_THE_MATRIX = "##teamcity[enteredTheMatrix"

        /** What a line of a service message starts with. */
        const val SERVICE_MESSAGE = "##teamcity["

        const val NAME = "name"
        const val NODE_ID = "nodeId"
        const val OUT = "out"
        const val OUTCOME = "outcome"
        const val MESSAGE = "message"
        const val DETAILS = "details"
        const val DATA = "data"

        /** What marks a `testStdErr` as a section of pytest's report `by` sends, and which: `log`, `warnings`, `live log`. */
        const val BY_SECTION = "bySection"

        /** What marks a `testStarted` as a subtest's, `subtest='true'`. */
        const val SUBTEST = "subtest"

        /** The phase a section is of: `setup`, `call` or `teardown`. */
        const val PHASE = "phase"

        /** The `outcome` of a test that passed where `xfail` expected it to fail. */
        const val XPASSED = "xpassed"

        /**
         * pytest's header line naming the directory its node ids are from: `rootdir: /p`, and before
         * pytest 6 `rootdir: /p, inifile: setup.cfg`.
         */
        val ROOTDIR = Regex("""^rootdir: (.+?)(?:, inifile:.*)?$""")
    }
}
