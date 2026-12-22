package dev.basedpython.pycharm.mcp

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.mcpserver.McpProjectPathCustomizer
import com.intellij.mcpserver.McpTool
import com.intellij.mcpserver.McpToolCallResult
import com.intellij.mcpserver.McpToolCallResultContent
import com.intellij.mcpserver.McpToolCategory
import com.intellij.mcpserver.McpToolDescriptor
import com.intellij.mcpserver.McpToolSchema
import com.intellij.mcpserver.McpToolsProvider
import com.intellij.mcpserver.mcpFail
import com.intellij.mcpserver.project
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.xdebugger.XDebuggerManager
import dev.basedpython.pycharm.debug.ByDapXDebugProcess
import dev.basedpython.pycharm.debug.bpd.ByBpdExecutable
import dev.basedpython.pycharm.debug.bpd.ByBpdMcp
import dev.basedpython.pycharm.debug.bpd.ByBpdRecord
import dev.basedpython.pycharm.run.runCapturing
import dev.basedpython.pycharm.util.BasedPythonBundle
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.buildJsonObject
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

private val LOG = logger<ByBpdToolsProvider>()

/** In front of every tool's name: `stack` and `wait` say nothing among the tools of a whole IDE. */
internal const val BPD_TOOL_PREFIX: String = "bpd_"

/** bpd's tool that lists its sessions, the one that takes no session. */
private const val SESSIONS = "sessions"

/** The argument every other tool names its session by. */
private const val SESSION = "session"

private val DESCRIBE_TIMEOUT = 20.seconds

/**
 * bpd's MCP tools through the IDE's MCP server, on the debug session the IDE is running: an agent
 * reads, steps and explains the program the user is looking at, and the user sees it move.
 *
 * bpd owns the tools and the plugin forwards: what there is to list comes from the binary
 * ([ByBpdToolList]) and what a call answers from the session's own bpd ([ByBpdMcp]).
 *
 * The server asks for the list once, before there is a project or a session, and keeps it. So it is
 * the bpd a session would fall back on that is asked, the bundled one, else the one on `PATH`; none
 * that knows the command means no tools.
 */
internal class ByBpdToolsProvider(
    private val candidates: () -> List<Path>,
) : McpToolsProvider {

    /** What the platform makes. */
    @Suppress("unused")
    constructor() : this({ ByBpdExecutable.find(launch = null).let { listOfNotNull(it.bundled, it.onPath) } })

    private val asking = Mutex()

    @Volatile
    private var known: List<McpTool>? = null

    override fun getTools(): List<McpTool> = known ?: runBlockingMaybeCancellable { getToolsAsync() }

    override suspend fun getToolsAsync(): List<McpTool> = known ?: asking.withLock {
        known ?: bpdTools(candidates().firstNotNullOfOrNull { describe(it) }).also { known = it }
    }

    private suspend fun describe(bpd: Path): ByBpdToolList? {
        val output = try {
            runCapturing(GeneralCommandLine(bpd.toString(), "mcp", "describe-joined").withCharset(Charsets.UTF_8), DESCRIBE_TIMEOUT)
        } catch (failed: ExecutionException) {
            LOG.info("$bpd could not be asked for its tools", failed)
            return null
        }
        val list = if (output.exitCode == 0 && !output.isTimeout) ByBpdToolList.parse(output.stdout) else null
        if (list == null) LOG.info("$bpd describes no tools for a joined session (exit ${output.exitCode}): ${output.stderr.take(200)}")
        return list
    }
}

/** The IDE's tools for what bpd describes in [list]: none without one. */
internal fun bpdTools(list: ByBpdToolList?): List<McpTool> {
    if (list == null) return emptyList()
    val category = McpToolCategory(
        shortName = "BpdToolset",
        fullyQualifiedName = ByBpdToolsProvider::class.java.name,
        displayName = BasedPythonBundle.message("mcp.bpd.category.name"),
        displayDescription = BasedPythonBundle.message("mcp.bpd.category.description"),
    )
    val customizer = McpProjectPathCustomizer.EP.extensionList.firstOrNull()
    val projectPath = customizer?.parameterName ?: "projectPath"
    val projectPathSchema = buildJsonObject {
        put("type", "string")
        put("description", customizer?.parameterDescription ?: BasedPythonBundle.message("mcp.bpd.projectPath"))
    }
    return list.tools.map { tool ->
        // a server's own instructions are not a plugin's to add to, so bpd's go where an agent starts
        val description = if (tool.name != SESSIONS) tool.description else {
            tool.description + "\n\n" +
                BasedPythonBundle.message("mcp.bpd.instructions", BPD_TOOL_PREFIX, list.instructions)
        }
        ByBpdTool(
            tool.name,
            projectPath,
            McpToolDescriptor(
                name = BPD_TOOL_PREFIX + tool.name,
                title = tool.title,
                description = description,
                category = category,
                fullyQualifiedName = "${ByBpdToolsProvider::class.java.name}.${tool.name}",
                inputSchema = McpToolSchema.ofPropertiesSchema(
                    properties = JsonObject(tool.properties + (projectPath to projectPathSchema)),
                    requiredProperties = tool.required,
                    definitions = emptyMap(),
                ),
            ),
        )
    }
}

/** One of bpd's tools: a call goes to the bpd that holds the session it names, and its answer comes back as it is. */
internal class ByBpdTool(
    private val name: String,
    /** The IDE's own argument, which says whose session is meant and is not bpd's to be sent. */
    private val projectPath: String,
    override val descriptor: McpToolDescriptor,
) : McpTool {

    override suspend fun call(args: JsonObject): McpToolCallResult =
        call(args, joinable(currentCoroutineContext().project))

    internal suspend fun call(args: JsonObject, listeners: List<ByBpdRecord.Ready>): McpToolCallResult {
        val arguments = JsonObject(args - projectPath)
        if (name == SESSIONS) return together(asked(listeners, arguments).map { it.second })
        return result(ByBpdMcp.call(holding(listeners, arguments), name, arguments))
    }

    /**
     * The bpd to send [arguments] to. With one there is nothing to choose, and it says itself what
     * is wrong with a handle; with several, the one that lists the handle. Asked rather than read
     * off the handle, whose form is bpd's own.
     */
    private suspend fun holding(listeners: List<ByBpdRecord.Ready>, arguments: JsonObject): ByBpdRecord.Ready {
        listeners.singleOrNull()?.let { return it }
        val handle = (arguments[SESSION] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return asked(listeners, JsonObject(emptyMap()))
            .firstOrNull { (_, answer) -> answer is ByBpdMcp.Answer.Said && answer.texts.any { handle in handles(it) } }
            ?.first
            ?: mcpFail(BasedPythonBundle.message("mcp.bpd.unknownSession", handle, BPD_TOOL_PREFIX + SESSIONS))
    }

    /** `sessions` of every one of [listeners], at once. */
    private suspend fun asked(listeners: List<ByBpdRecord.Ready>, arguments: JsonObject) = coroutineScope {
        listeners.map { async { it to ByBpdMcp.call(it, SESSIONS, arguments) } }.awaitAll()
    }

    companion object {

        /** The bpds [project]'s debug sessions run on that an agent can join, or the failure saying why there is none. */
        private fun joinable(project: Project): List<ByBpdRecord.Ready> {
            val sessions = XDebuggerManager.getInstance(project).debugSessions
                .filterNot { it.isStopped }
                .mapNotNull { it.debugProcess as? ByDapXDebugProcess }
            return joinable(sessions.map { it.listener() })
        }

        /** One of [records] per bpd: a child's session is on its parent's. */
        internal fun joinable(records: List<ByBpdRecord.Ready?>): List<ByBpdRecord.Ready> {
            if (records.isEmpty()) mcpFail(BasedPythonBundle.message("mcp.bpd.noSession", BPD_TOOL_PREFIX + SESSIONS))
            val listening = records.filterNotNull().distinctBy { it.host to it.port }
            if (listening.isEmpty()) mcpFail(BasedPythonBundle.message("mcp.bpd.notJoinable"))
            return listening.filter(ByBpdMcp::isServedBy)
                .ifEmpty { mcpFail(BasedPythonBundle.message("mcp.bpd.tooOld")) }
        }

        /** Every session handle in a `sessions` answer. */
        internal fun handles(answer: String): Set<String> {
            val found = HashSet<String>()
            fun visit(element: JsonElement) {
                when (element) {
                    is JsonArray -> element.forEach(::visit)
                    is JsonObject -> {
                        (element[SESSION] as? JsonPrimitive)?.contentOrNull?.let(found::add)
                        element.values.forEach(::visit)
                    }
                    is JsonPrimitive -> Unit
                }
            }
            try {
                visit(Json.parseToJsonElement(answer))
            } catch (_: SerializationException) {
                return emptySet()
            }
            return found
        }

        /** The answers of several bpds as one: a block each, and a failure only when none answered. */
        private fun together(answers: List<ByBpdMcp.Answer>): McpToolCallResult {
            answers.singleOrNull()?.let { return result(it) }
            val said = answers.map(::result)
            val answered = said.filterNot { it.isError }.ifEmpty { said }
            return McpToolCallResult(
                content = answered.flatMap { it.content.asList() }.toTypedArray(),
                isError = answered.all { it.isError },
            )
        }

        private fun result(answer: ByBpdMcp.Answer): McpToolCallResult = when (answer) {
            is ByBpdMcp.Answer.Said -> McpToolCallResult(
                content = Array(answer.texts.size) { McpToolCallResultContent.Text(answer.texts[it]) },
                structuredContent = answer.structured,
                isError = answer.isError,
            )
            is ByBpdMcp.Answer.Gone -> McpToolCallResult.error(
                answer.why?.let { BasedPythonBundle.message("mcp.bpd.ended", it) }
                    ?: BasedPythonBundle.message("mcp.bpd.noAnswer"),
            )
        }
    }
}
