package dev.basedpython.pycharm.mcp

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The tools bpd offers an agent joined to a debug session, as `bpd mcp describe-joined` prints them
 * with no session running.
 *
 * bpd's names, descriptions and schemas, and nothing written here: a second description of a
 * debugger's tools would be a second debugger to keep in step.
 */
internal data class ByBpdToolList(val tools: List<Tool>, val instructions: String) {

    data class Tool(
        /** bpd's own name for it, which a call is made by. */
        val name: String,
        val title: String?,
        val description: String,
        val properties: JsonObject,
        val required: Set<String>,
    )

    companion object {
        /** Read what bpd printed; null for anything else, as a bpd without the command prints. */
        fun parse(printed: String): ByBpdToolList? {
            val root = try {
                Json.parseToJsonElement(printed) as? JsonObject
            } catch (_: SerializationException) {
                null
            } ?: return null
            val tools = (root["tools"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::tool) } ?: return null
            return ByBpdToolList(tools, root.text("instructions").orEmpty())
        }

        private fun tool(json: JsonObject): Tool? {
            val name = json.text("name") ?: return null
            val schema = json["inputSchema"] as? JsonObject ?: return null
            return Tool(
                name = name,
                title = json.text("title"),
                description = json.text("description").orEmpty(),
                properties = withDefinitionsInPlace(schema),
                required = (schema["required"] as? JsonArray).orEmpty()
                    .mapNotNullTo(LinkedHashSet()) { (it as? JsonPrimitive)?.contentOrNull },
            )
        }

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

        private const val REF = "\$ref"
        private const val DEFINITIONS = "\$defs"
        private const val DEFINITION = "#/$DEFINITIONS/"

        /**
         * [schema]'s properties, with each definition it refers to written out where it is first
         * used and every other use pointing there.
         *
         * The IDE's MCP server hands a client a tool's `properties` and `required` and drops its
         * definitions (`McpSessionHandler.toSdkTool`), so a `$ref` into `$defs` would point at
         * nothing. A pointer into `properties` says the same thing and survives, and unlike writing
         * the definition out everywhere it can say a recursive one: a step of `run_script` holds steps.
         */
        internal fun withDefinitionsInPlace(schema: JsonObject): JsonObject {
            val definitions = schema[DEFINITIONS] as? JsonObject ?: JsonObject(emptyMap())
            val placed = HashMap<String, String>()

            fun visit(element: JsonElement, at: String): JsonElement = when (element) {
                is JsonArray -> JsonArray(element.mapIndexed { index, item -> visit(item, "$at/$index") })
                is JsonObject -> {
                    val name = (element[REF] as? JsonPrimitive)?.contentOrNull
                        ?.takeIf { it.startsWith(DEFINITION) }?.removePrefix(DEFINITION)
                    val definition = name?.let { definitions[it] as? JsonObject }
                    val earlier = placed[name]
                    when {
                        definition == null -> JsonObject(element.mapValues { (key, value) -> visit(value, "$at/${escaped(key)}") })
                        earlier != null -> JsonObject(element + (REF to JsonPrimitive(earlier)))
                        else -> {
                            // before the definition is walked, so that a use of it inside itself points here
                            placed[name] = at
                            visit(JsonObject(definition + (element - REF)), at)
                        }
                    }
                }
                is JsonPrimitive -> element
            }

            val properties = schema["properties"] as? JsonObject ?: return JsonObject(emptyMap())
            return visit(properties, "#/properties") as JsonObject
        }

        /** A key as a step of a JSON Pointer (RFC 6901). */
        private fun escaped(key: String): String = key.replace("~", "~0").replace("/", "~1")
    }
}
