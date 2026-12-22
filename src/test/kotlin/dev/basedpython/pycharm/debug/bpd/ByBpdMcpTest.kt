package dev.basedpython.pycharm.debug.bpd

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/**
 * What the plugin writes to a bpd it joins as an agent, and what it makes of each way bpd ends the
 * exchange. The real bpd is [ByBpdLiveSessionTest]'s.
 */
class ByBpdMcpTest {

    private val arguments = JsonObject(mapOf("session" to JsonPrimitive("3f9a0c12-1"), "expression" to JsonPrimitive("\"é\\n\"")))

    @Test
    fun `a call presents the token and the protocol, then one line naming its revision`() = runBlocking {
        FakeBpd { _, _ -> listOf(FakeBpd.said("42")) }.use { bpd ->
            val answer = ByBpdMcp.call(bpd.ready, "evaluate", arguments)

            assertEquals(ByBpdMcp.Answer.Said(listOf("42"), null, isError = false), answer)
            val (headers, line) = bpd.received.single()
            assertEquals(listOf("x-bpd-token: abc", "x-bpd-protocol: mcp"), headers)
            val request = Json.parseToJsonElement(line).jsonObject
            assertEquals("tools/call", request.getValue("method").jsonPrimitive.content)
            val params = request.getValue("params").jsonObject
            assertEquals("evaluate", params.getValue("name").jsonPrimitive.content)
            assertEquals(arguments, params["arguments"], "the arguments go as the agent gave them")
            val meta = params.getValue("_meta").jsonObject
            assertEquals("2026-07-28", meta.getValue("io.modelcontextprotocol/protocolVersion").jsonPrimitive.content)
            assertEquals(JsonObject(emptyMap()), meta["io.modelcontextprotocol/clientCapabilities"])
        }
    }

    @Test
    fun `a notification before the answer is passed over`() = runBlocking {
        val notification = """{"jsonrpc":"2.0","method":"notifications/progress","params":{}}"""
        FakeBpd { _, _ -> listOf(notification, FakeBpd.said("done")) }.use { bpd ->
            assertEquals(ByBpdMcp.Answer.Said(listOf("done"), null, false), ByBpdMcp.call(bpd.ready, "wait", arguments))
        }
    }

    @Test
    fun `a tool that failed and a call bpd refused are both sentences for the agent`() {
        val failed = ByBpdMcp.read(FakeBpd.said("no such stop", isError = true))
        assertEquals(ByBpdMcp.Answer.Said(listOf("no such stop"), null, isError = true), failed)
        val refused = ByBpdMcp.read("""{"jsonrpc":"2.0","id":1,"error":{"code":-32602,"message":"no tool `x`"}}""")
        assertEquals(ByBpdMcp.Answer.Said(listOf("no tool `x`"), null, isError = true), refused)
    }

    @Test
    fun `a refused connection, a hang up and nobody listening are the session being over`() = runBlocking {
        val refusal = """{"jsonrpc":"2.0","id":null,"error":{"code":-32600,"message":"wrong token"}}"""
        FakeBpd { _, _ -> listOf(refusal) }.use {
            assertEquals(ByBpdMcp.Answer.Gone("wrong token"), ByBpdMcp.call(it.ready, "stack", arguments))
        }
        val bpd = FakeBpd { _, _ -> emptyList() }
        bpd.use { assertEquals(ByBpdMcp.Answer.Gone(null), ByBpdMcp.call(it.ready, "stack", arguments)) }
        assertInstanceOf(ByBpdMcp.Answer.Gone::class.java, ByBpdMcp.call(bpd.ready, "stack", arguments))
        Unit
    }

    @Test
    fun `a cancelled call hangs up, which is how bpd is told to abandon it`() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        FakeBpd(holds = true) { _, _ -> asked.complete(Unit); emptyList() }.use { bpd ->
            val call = async(Dispatchers.Default) { ByBpdMcp.call(bpd.ready, "wait", arguments) }
            withTimeout(10.seconds) { asked.await() }
            assertFalse(bpd.hungUp.isCompleted, "a call that is waiting keeps its connection open both ways")
            withTimeout(10.seconds) { call.cancelAndJoin() }
            withTimeout(10.seconds) { bpd.hungUp.await() }
        }
    }

    @Test
    fun `only a bpd that announces MCP is one to join`() {
        fun announced(more: String) = assertInstanceOf(
            ByBpdRecord.Ready::class.java,
            ByBpdRecord.parse(
                "python /p\ncwd /c\narg r.py\n" +
                    """{"listening":{"host":"127.0.0.1","port":5,"header":"x-bpd-token","token":"abc"$more}}""",
            ),
        )
        val old = announced("")
        assertNull(old.protocolHeader)
        assertFalse(ByBpdMcp.isServedBy(old))
        assertFalse(ByBpdMcp.isServedBy(announced(""","protocol_header":"x-bpd-protocol","protocols":["dap"]""")))
        val new = announced(""","protocol_header":"x-bpd-protocol","protocols":["dap","mcp"]""")
        assertEquals("x-bpd-protocol", new.protocolHeader)
        assertTrue(ByBpdMcp.isServedBy(new))
    }
}
