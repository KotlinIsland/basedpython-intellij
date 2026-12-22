package dev.basedpython.pycharm.debug.bpd

import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A listener that answers as `bpd dap --listen` does to a connection naming MCP: a header block, one
 * request line, then the lines [answer] gives for the tool and its arguments, and the connection's end.
 *
 * @param holds keep the connection open after answering, until the caller hangs up ([hungUp])
 */
internal class FakeBpd(
    private val holds: Boolean = false,
    private val answer: (tool: String, arguments: JsonObject) -> List<String>,
) : AutoCloseable {

    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())

    /** Each connection's header lines and its request line. */
    val received = CopyOnWriteArrayList<Pair<List<String>, String>>()

    /** Completed once a caller has closed a connection this one was holding. */
    val hungUp = CompletableDeferred<Unit>()

    val ready = ByBpdRecord.Ready(
        python = "/p",
        cwd = "/c",
        argv = listOf("r.py"),
        host = server.inetAddress.hostAddress,
        port = server.localPort,
        tokenHeader = "x-bpd-token",
        token = "abc",
        protocolHeader = "x-bpd-protocol",
        protocols = listOf("dap", "mcp"),
    )

    init {
        thread(isDaemon = true, name = "fake bpd") {
            while (true) {
                val socket = try {
                    server.accept()
                } catch (_: IOException) {
                    return@thread
                }
                thread(isDaemon = true, name = "fake bpd connection") { socket.use(::serve) }
            }
        }
    }

    private fun serve(socket: Socket) {
        val lines = socket.getInputStream().bufferedReader()
        val headers = generateSequence { lines.readLine() }.takeWhile { it.isNotEmpty() }.toList()
        val request = lines.readLine() ?: return
        received += headers to request
        val params = Json.parseToJsonElement(request).jsonObject.getValue("params").jsonObject
        val said = answer(params.getValue("name").jsonPrimitive.content, params.getValue("arguments").jsonObject)
        socket.getOutputStream().apply {
            write(said.joinToString("") { it + "\n" }.toByteArray())
            flush()
        }
        if (holds) {
            try {
                lines.readText()
            } catch (_: IOException) {
                // a reset is a hang up too
            }
            hungUp.complete(Unit)
        }
    }

    override fun close() = server.close()

    companion object {
        /** bpd's answer to a tool call that said [text]. */
        fun said(text: String, isError: Boolean = false): String = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 1)
            putJsonObject("result") {
                putJsonArray("content") {
                    addJsonObject {
                        put("type", "text")
                        put("text", text)
                    }
                }
                put("isError", isError)
            }
        }.toString()
    }
}
