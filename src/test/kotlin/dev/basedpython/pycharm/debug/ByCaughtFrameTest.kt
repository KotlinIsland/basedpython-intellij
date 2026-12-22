package dev.basedpython.pycharm.debug

import com.intellij.platform.dap.DapEvaluationContext
import com.intellij.platform.dap.DapEvaluationResult
import com.intellij.platform.dap.DapScope
import com.intellij.platform.dap.DapSessionContext
import com.intellij.platform.dap.DapSessionExecutor
import com.intellij.platform.dap.DapStackFrame
import com.intellij.platform.dap.DapStopDetails
import com.intellij.platform.dap.DapThread
import com.intellij.platform.dap.DapThreadState
import com.intellij.platform.dap.StackFrameType
import com.intellij.platform.dap.TextPosition
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.xdebugger.frame.XCompositeNode
import com.jetbrains.dap.protocol.FrameId
import com.jetbrains.dap.protocol.StopReason
import com.jetbrains.dap.protocol.StoppedEventArguments
import com.jetbrains.dap.protocol.ThreadId
import dev.basedpython.pycharm.debug.bpd.ByDebugBackend
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/**
 * The frames of a thread a catchpoint or a data breakpoint stopped say, at the top of the Variables
 * view, what was caught — the place the platform puts an exception's message — and a stop of any
 * other kind adds nothing.
 */
@TestFixtures
class ByCaughtFrameTest {

    private val fixture by codeInsightFixture()

    private inline fun <reified T> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not called to show a frame's children")
        } as T

    /** Where the frame's own children would be fetched: not run, since only the message is in question. */
    private val executor = Proxy.newProxyInstance(DapSessionExecutor::class.java.classLoader, arrayOf(DapSessionExecutor::class.java)) { _, method, _ ->
        if (method.name == "post") null else error("${method.name} is not called")
    } as DapSessionExecutor

    private fun stoppedThread(reason: String, description: String) = object : DapThread by unused<DapThread>() {
        override val state: DapThreadState = DapThreadState.Paused(
            DapStopDetails(
                emptyList(),
                null,
                StoppedEventArguments(reason = StopReason(reason), description = description, threadId = ThreadId(1)),
            ),
        )
    }

    private val frame = object : DapStackFrame {
        override val id: FrameId get() = FrameId(7)
        override val name: String = "main"
        override val type: StackFrameType = StackFrameType.Normal
        override val thread: DapThread get() = unused()
        override val source = null
        override val startPosition: TextPosition = TextPosition(12, 1)
        override val endPosition: TextPosition = startPosition
        override suspend fun DapSessionContext.scopes(): List<DapScope> = emptyList()
        override suspend fun DapSessionContext.evaluate(expression: String): DapEvaluationResult = error("not evaluated")
        override suspend fun DapSessionContext.evaluate(expression: String, context: DapEvaluationContext): DapEvaluationResult =
            error("not evaluated")
    }

    private fun messages(thread: DapThread): List<String> {
        val said = mutableListOf<String>()
        val node = Proxy.newProxyInstance(XCompositeNode::class.java.classLoader, arrayOf(XCompositeNode::class.java)) { _, method, args ->
            if (method.name == "setMessage") said += args[0] as String
            null
        } as XCompositeNode
        val factory = ByPresentationSupport(fixture.project) { ByDebugBackend.BPD }.createPresentationFactory(null)
        factory.createStackFrame(executor, thread, frame).computeChildren(node)
        return said
    }

    @Test
    fun `a catchpoint's stop says what it caught`() = onEdt {
        assertEquals(
            listOf("catchpoint [1] caught 'open(\"data.json\")' at prog.py:12, before it happened"),
            messages(stoppedThread("catchpoint", "catchpoint [1] caught `open(\"data.json\")` at prog.py:12, before it happened")),
        )
    }

    @Test
    fun `a data breakpoint's stop says what was written`() = onEdt {
        assertEquals(
            listOf("'timeout' in the 'dict' changed by 'bump' at prog.py:7: 1 before, 5 after"),
            messages(stoppedThread("data breakpoint", "`timeout` in the `dict` changed by `bump` at prog.py:7: 1 before, 5 after")),
        )
    }

    @Test
    fun `a breakpoint's stop adds nothing`() = onEdt {
        assertEquals(emptyList<String>(), messages(stoppedThread("breakpoint", "hit")))
    }
}
