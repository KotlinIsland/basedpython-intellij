package dev.basedpython.pycharm.debug.bpd

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/**
 * bpd's own MCP tools, called on the debug session the IDE is running.
 *
 * `bpd dap --listen` serves MCP on the port it serves DAP on, to the same session: a connection that
 * presents the session's token and names the protocol speaks one JSON-RPC message per line
 * (bpd's docs/development/mcp.md, *joined to the session an editor is running*).
 *
 * One connection per call. bpd keeps nothing on a connection, answers calls on several at once —
 * so an agent can read the program while another call waits for it to stop — and takes a closed one
 * as the call being abandoned, which is what makes a cancelled call here end there.
 */
internal object ByBpdMcp {

    /** What bpd calls MCP in its announcement and in the protocol header. */
    const val PROTOCOL: String = "mcp"

    /** The revision spoken: each request names it, so there is no handshake and no state. */
    private const val REVISION = "2026-07-28"
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val ID = 1

    /** What came of a call. */
    sealed interface Answer {
        /** bpd's answer, a tool's failure included: each is a sentence for the agent, [isError] says which. */
        data class Said(val texts: List<String>, val structured: JsonObject?, val isError: Boolean) : Answer

        /** Nothing answered: the session is over. [why] is null when bpd hung up without a word. */
        data class Gone(val why: String?) : Answer
    }

    /** Whether the bpd that wrote [ready] serves MCP beside DAP. */
    fun isServedBy(ready: ByBpdRecord.Ready): Boolean = ready.protocolHeader != null && PROTOCOL in ready.protocols

    /**
     * Call [tool] with [arguments] on the session [ready] announces, waiting for as long as bpd
     * takes: a tool that runs the program carries its own deadline, which bpd keeps.
     */
    suspend fun call(ready: ByBpdRecord.Ready, tool: String, arguments: JsonObject): Answer = coroutineScope {
        val socket = Socket()
        // a blocked read is ended by nothing but its socket closing, so that is what a cancellation does
        val closer = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                runCatching { socket.close() }
            }
        }
        try {
            withContext(Dispatchers.IO) { exchange(socket, ready, tool, arguments) }
        } catch (failed: IOException) {
            // the read of a call that was cancelled fails too, and that is not the session's end
            ensureActive()
            Answer.Gone(failed.message ?: failed.toString())
        } finally {
            closer.cancel()
        }
    }

    private fun exchange(socket: Socket, ready: ByBpdRecord.Ready, tool: String, arguments: JsonObject): Answer {
        socket.connect(InetSocketAddress(ready.host, ready.port), CONNECT_TIMEOUT_MS)
        val header = "${ready.tokenHeader}: ${ready.token}\r\n${ready.protocolHeader}: $PROTOCOL\r\n\r\n"
        socket.getOutputStream().apply {
            write((header + request(tool, arguments) + "\n").toByteArray())
            // and the writing half stays open: closing it is how a caller hangs up
            flush()
        }
        val lines = socket.getInputStream().bufferedReader()
        while (true) {
            val line = lines.readLine() ?: return Answer.Gone(null)
            if (line.isNotBlank()) read(line)?.let { return it }
        }
    }

    /** The `tools/call` line, whole: what it says of its revision and client is all bpd is told. */
    internal fun request(tool: String, arguments: JsonObject): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", ID)
        put("method", "tools/call")
        putJsonObject("params") {
            put("name", tool)
            put("arguments", arguments)
            putJsonObject("_meta") {
                put("io.modelcontextprotocol/protocolVersion", REVISION)
                putJsonObject("io.modelcontextprotocol/clientCapabilities") {}
            }
        }
    }.toString()

    /** [line] as the call's answer, or null for a message that is not one, such as a notification. */
    internal fun read(line: String): Answer? {
        val message = try {
            Json.parseToJsonElement(line) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return Answer.Gone(line)
        (message["error"] as? JsonObject)?.let { error ->
            val why = (error["message"] as? JsonPrimitive)?.contentOrNull ?: error.toString()
            // with no id it is the connection bpd refused, and not the call
            val id = (message["id"] as? JsonPrimitive)?.contentOrNull
            return if (id == null) Answer.Gone(why) else Answer.Said(listOf(why), null, isError = true)
        }
        val result = message["result"] as? JsonObject ?: return null
        return Answer.Said(
            texts = (result["content"] as? JsonArray).orEmpty()
                .mapNotNull { ((it as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull },
            structured = result["structuredContent"] as? JsonObject,
            isError = (result["isError"] as? JsonPrimitive)?.booleanOrNull == true,
        )
    }
}
