package com.macedonga.visor.data.assistant.api

import com.macedonga.visor.domain.util.LooseString
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Serializable
internal class ClaudeRequest(
    val model: String,
    @SerialName("max_tokens") val maxTokens: Int,
    val system: String,
    val messages: List<JsonElement>,
    val tools: List<JsonElement>?,
)

@Serializable
internal class ClaudeTool(val name: String, val description: String, @SerialName("input_schema") val inputSchema: JsonObject)

@Serializable
internal class ClaudeSearch(@SerialName("max_uses") val maxUses: Int) {
    val type = "web_search_20250305"
    val name = "web_search"
}

/** A JPEG, as base64. */
@Serializable
internal class ClaudeImage(val source: Source) {
    val type = "image"

    constructor(data: String) : this(Source(data))

    @Serializable
    class Source(val data: String) {
        val type = "base64"
        @SerialName("media_type") val mediaType = "image/jpeg"
    }
}

/** [content] is text, or a list of parts. */
@Serializable
internal class ClaudeToolResult(
    @SerialName("tool_use_id") val toolUseId: String, val content: JsonElement, @SerialName("is_error") val isError: Boolean?,
) {
    val type = "tool_result"
}

@Serializable
internal class ClaudeAnswer(
    val content: List<JsonObject>,
    @SerialName("stop_reason") @Serializable(LooseString::class) val stopReason: String = "",
)

/** One block of an answer: text, or a tool to run. */
@Serializable
internal class ClaudeBlock(
    @Serializable(LooseString::class) val type: String = "",
    @Serializable(LooseString::class) val text: String = "",
    @Serializable(LooseString::class) val id: String = "",
    @Serializable(LooseString::class) val name: String = "",
    val input: JsonElement? = null,
)
