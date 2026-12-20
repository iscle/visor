package com.macedonga.visor.data.assistant.api

import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseString
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** A Chat Completions request. Which of the last three a server takes is found by asking: see Brain.send. */
@Serializable
internal data class ChatRequest(
    val model: String,
    val messages: List<JsonElement>,
    val tools: List<JsonElement>?,
    @SerialName("max_tokens") val maxTokens: Int?,
    @SerialName("max_completion_tokens") val maxCompletionTokens: Int? = null,
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
)

@Serializable
internal class ChatTool(val function: Function) {
    val type = "function"

    @Serializable
    class Function(val name: String, val description: String, val parameters: JsonObject)
}

@Serializable
internal class ChatImage(@SerialName("image_url") val imageUrl: Address) {
    val type = "image_url"

    constructor(url: String) : this(Address(url))

    @Serializable
    class Address(val url: String)
}

/** A WAV recording, as base64. */
@Serializable
internal class InputAudio(@SerialName("input_audio") val inputAudio: Data) {
    val type = "input_audio"

    constructor(data: String) : this(Data(data))

    @Serializable
    class Data(val data: String) {
        val format = "wav"
    }
}

@Serializable
internal class ChatToolResult(@SerialName("tool_call_id") val toolCallId: String, val content: String) {
    val role = "tool"
}

@Serializable
internal class ChatAnswer(@Serializable(LooseList::class) val choices: List<Choice> = emptyList()) {
    /** [message] goes back as it came when tools were asked for; [ChatSaid] is what Visor reads of it. */
    @Serializable
    class Choice(val message: JsonObject? = null, @SerialName("finish_reason") @Serializable(LooseString::class) val finishReason: String = "")
}

@Serializable
internal class ChatSaid(
    // Some servers send a list of parts: read as its text.
    @Serializable(LooseString::class) val content: String = "",
    val audio: Audio? = null,
    @SerialName("tool_calls") @Serializable(LooseList::class) val toolCalls: List<Call>? = null,
) {
    @Serializable
    class Audio(@Serializable(LooseString::class) val transcript: String = "")

    @Serializable
    class Call(@Serializable(LooseString::class) val id: String = "", val function: Function)

    /** [arguments] are JSON in a string; some servers send the object itself. */
    @Serializable
    class Function(val name: String, @Serializable(LooseString::class) val arguments: String = "")
}
