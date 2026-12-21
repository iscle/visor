package com.macedonga.visor.data.assistant

import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

/** A tool as a model is offered it: its name, what it is for, and the JSON Schema of its arguments. */
data class ToolSpec(val name: String, val help: String, val schema: JsonObject)

/** A tool run: what the model is told, and the diary's line for it; none for a lookup or a question back. */
data class ToolRun(val result: ToolResult, val action: ToolAction? = null)

/** The schema of one of Visor's own tools, whose arguments are plain values. */
@Serializable
internal class InputSchema private constructor(private val properties: Map<String, Property>, private val required: List<String>?) {
    private val type = "object"

    @Serializable
    class Property(val type: String, val description: String? = null, val enum: List<String>? = null)

    companion object {
        /** For a tool Visor knows no arguments of. */
        val ANY = JsonObject(mapOf("type" to JsonPrimitive("object")))

        fun of(vararg properties: Pair<String, Property>, required: List<String> = emptyList()): JsonObject =
            VisorJson.encodeToJsonElement(InputSchema(properties.toMap(), required.ifEmpty { null })).jsonObject

        fun text(help: String, vararg options: String) = Property("string", help, options.toList().ifEmpty { null })
    }
}
