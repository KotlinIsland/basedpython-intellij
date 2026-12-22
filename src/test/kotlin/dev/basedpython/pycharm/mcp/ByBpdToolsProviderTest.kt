package dev.basedpython.pycharm.mcp

import com.intellij.mcpserver.McpExpectedError
import com.intellij.mcpserver.McpToolsProvider
import com.intellij.testFramework.junit5.TestApplication
import dev.basedpython.pycharm.debug.bpd.ByBpdRecord
import dev.basedpython.pycharm.debug.bpd.FakeBpd
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** bpd's tools as the IDE's MCP server is given them, and where a call to one goes. */
@TestApplication
class ByBpdToolsProviderTest {

    /** What `bpd mcp describe-joined` prints, cut to three tools: a plain one, `sessions`, and a recursive schema. */
    private val described = """
        {"instructions":"start with `sessions`","withheld":[{"name":"launch","reason":"the editor's"}],"tools":[
          {"name":"sessions","title":"every session","description":"list them",
           "inputSchema":{"type":"object","properties":{},"required":[],"additionalProperties":false}},
          {"name":"stack","title":"the stack","description":"one thread's stack",
           "inputSchema":{"type":"object","properties":{"session":{"type":"string"},"top":{"type":"integer"}},"required":["session"]}},
          {"name":"run_script","description":"a script","inputSchema":{"type":"object","required":["session","steps"],
           "${'$'}defs":{"step":{"oneOf":[{"type":"object","properties":{"then":{"type":"array","items":{"${'$'}ref":"#/${'$'}defs/step"}}}}]}},
           "properties":{"session":{"type":"string"},
             "steps":{"type":"array","items":{"${'$'}ref":"#/${'$'}defs/step"}},
             "last":{"description":"the last","${'$'}ref":"#/${'$'}defs/step"}}}}]}
    """.trimIndent()

    private val tools = bpdTools(ByBpdToolList.parse(described)).associateBy { it.descriptor.name }

    private fun tool(name: String) = tools.getValue(name) as ByBpdTool

    private fun args(vararg pairs: Pair<String, String>) = JsonObject(pairs.associate { (key, value) -> key to JsonPrimitive(value) })

    /** A bpd holding [handle], whose every other tool says which it is and what it was called with. */
    private fun holding(handle: String) = FakeBpd { tool, arguments ->
        listOf(FakeBpd.said(if (tool == "sessions") """[{"session":"$handle","held":[]}]""" else "$handle $tool $arguments"))
    }

    @Test
    fun `the provider is registered where the MCP server looks for it, and can be made there`() {
        val xml = checkNotNull(javaClass.getResourceAsStream("/META-INF/basedpython-mcp.xml")).reader().readText()
        assertTrue("implementation=\"${ByBpdToolsProvider::class.java.name}\"" in xml, xml)
        assertTrue(McpToolsProvider.EP.extensionList.any { it is ByBpdToolsProvider })
    }

    @Test
    fun `the tools are bpd's, prefixed, with the IDE's project argument and bpd's instructions`() {
        assertEquals(setOf("bpd_sessions", "bpd_stack", "bpd_run_script"), tools.keys, "a withheld tool is not listed")
        val stack = tools.getValue("bpd_stack").descriptor
        assertEquals("one thread's stack", stack.description)
        assertEquals("the stack", stack.title)
        assertEquals(setOf("session", "top", "projectPath"), stack.inputSchema.propertiesSchema.keys)
        assertEquals(setOf("session"), stack.inputSchema.requiredProperties, "the project is needed only when several are open")
        val sessions = tools.getValue("bpd_sessions").descriptor.description
        assertTrue("start with `sessions`" in sessions && "call bpd_wait" in sessions, sessions)
    }

    /** The server sends a client `properties` and `required` alone, so every pointer has to land in them. */
    @Test
    fun `every reference of a schema resolves without its definitions`() {
        val properties = tools.getValue("bpd_run_script").descriptor.inputSchema.propertiesSchema
        val root = JsonObject(mapOf("properties" to properties))
        val references = mutableListOf<String>()
        fun visit(element: JsonElement) {
            when (element) {
                is JsonObject -> element.forEach { (key, value) ->
                    if (key == "\$ref") references += value.jsonPrimitive.content else visit(value)
                }
                is JsonArray -> element.forEach(::visit)
                is JsonPrimitive -> Unit
            }
        }
        visit(root)
        assertEquals(List(2) { "#/properties/steps/items" }, references, "the step in itself, and its second use")
        val target = references.first().removePrefix("#/").split("/").fold<String, JsonElement>(root) { at, step -> at.jsonObject.getValue(step) }
        assertTrue("oneOf" in target.jsonObject, "$target")
        assertEquals("the last", properties.getValue("last").jsonObject.getValue("description").jsonPrimitive.content)
    }

    @Test
    fun `what is not a description is no tools`() {
        assertNull(ByBpdToolList.parse("error: unrecognized subcommand 'describe-joined'"))
        assertNull(ByBpdToolList.parse("{}"))
        assertTrue(bpdTools(null).isEmpty())
    }

    @Test
    @DisabledOnOs(OS.WINDOWS, disabledReason = "the stand-in bpd is a shell script")
    fun `the first bpd that can describe its tools is the one that does, and is asked once`(@TempDir dir: Path) {
        fun script(name: String, body: String) = dir.resolve(name).also {
            Files.writeString(it, "#!/bin/sh\n$body\n")
            it.toFile().setExecutable(true)
        }
        Files.writeString(dir.resolve("described.json"), described)
        val old = script("old", "echo \"error: unexpected argument 'describe-joined'\" >&2; exit 2")
        val new = script("new", "echo \"\$@\" >> '$dir/asked'; cat '$dir/described.json'")
        val provider = ByBpdToolsProvider { listOf(dir.resolve("missing"), old, new) }

        val first = runBlocking { provider.getToolsAsync() }
        assertEquals(3, first.size)
        assertTrue(first === provider.getTools(), "the server's statistics ask again")
        assertEquals("mcp describe-joined\n", Files.readString(dir.resolve("asked")))
    }

    @Test
    fun `a call goes to bpd by bpd's name for the tool, without the IDE's own argument`() = runBlocking {
        holding("a-1").use { bpd ->
            val result = tool("bpd_stack").call(args("session" to "a-1", "projectPath" to "/p"), listOf(bpd.ready))
            assertFalse(result.isError)
            assertEquals("""a-1 stack {"session":"a-1"}""", result.content.single().toString())
            assertEquals(1, bpd.received.size, "with one bpd there is nothing to look up")
        }
    }

    @Test
    fun `with several bpds a call goes to the one that lists its session, and sessions lists them all`() = runBlocking {
        holding("a-1").use { a ->
            holding("b-1").use { b ->
                val both = listOf(a.ready, b.ready)
                assertEquals("""b-1 stack {"session":"b-1"}""", tool("bpd_stack").call(args("session" to "b-1"), both).content.single().toString())
                val listed = tool("bpd_sessions").call(args(), both)
                assertEquals(
                    listOf("a-1", "b-1"),
                    listed.content.map { Json.parseToJsonElement(it.toString()).jsonArray.single().jsonObject.getValue("session").jsonPrimitive.content },
                )
                val unknown = assertThrows(McpExpectedError::class.java) {
                    runBlocking { tool("bpd_stack").call(args("session" to "c-1"), both) }
                }
                assertTrue("c-1" in unknown.mcpErrorText && "bpd_sessions" in unknown.mcpErrorText, unknown.mcpErrorText)
            }
        }
    }

    @Test
    fun `a bpd that has just ended does not hide the sessions of another`() = runBlocking {
        val ended = holding("a-1").also { it.close() }
        holding("b-1").use { b ->
            val listed = tool("bpd_sessions").call(args(), listOf(ended.ready, b.ready))
            assertFalse(listed.isError)
            assertTrue("b-1" in listed.content.single().toString())
        }
        assertTrue(tool("bpd_sessions").call(args(), listOf(ended.ready)).isError)
    }

    @Test
    fun `each reason there is nothing to join is its own sentence`() {
        val ready = ByBpdRecord.Ready("/p", "/c", listOf("r.py"), "127.0.0.1", 5, "x-bpd-token", "abc", "x-bpd-protocol", listOf("dap", "mcp"))
        fun why(vararg records: ByBpdRecord.Ready?) =
            assertThrows(McpExpectedError::class.java) { ByBpdTool.joinable(records.toList()) }.mcpErrorText

        assertTrue("No basedpython debug session" in why())
        assertTrue("debugpy" in why(null))
        assertTrue("Update bpd" in why(ready.copy(protocolHeader = null, protocols = emptyList())))
        assertEquals(listOf(ready), ByBpdTool.joinable(listOf(null, ready, ready)), "a child's session is on its parent's bpd")
    }
}
