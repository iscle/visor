package com.macedonga.visor.data.assistant.api

import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseString
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** A Responses API request. Nothing is stored on the server. */
@Serializable
internal data class ResponsesRequest(
    val model: String,
    val instructions: String,
    val input: List<JsonElement>,
    val tools: List<JsonElement>? = null,
    val store: Boolean = false,
    val stream: Boolean? = null,
    @SerialName("max_output_tokens") val maxOutputTokens: Int? = null,
    val reasoning: Reasoning? = null,
    val include: List<String>? = null,
) {
    @Serializable
    data class Reasoning(val effort: String)
}

@Serializable
internal class FunctionTool(val name: String, val description: String, val parameters: JsonObject) {
    val type = "function"
}

@Serializable
internal class ToolNamespace(val name: String, val description: String, val tools: List<FunctionTool>) {
    val type = "namespace"
}

@Serializable
internal class InputText(val text: String) {
    val type = "input_text"
}

/** [imageUrl]: an address, or the image itself as a data URL. */
@Serializable
internal class InputImage(@SerialName("image_url") val imageUrl: String) {
    val type = "input_image"
}

@Serializable
internal class FunctionOutput(@SerialName("call_id") val callId: String, val output: String) {
    val type = "function_call_output"
}

/** [output] goes back as it came in the next round; [ResponseItem] is what Visor reads of it. */
@Serializable
internal data class ResponsesAnswer(
    @Serializable(LooseList::class) val output: List<JsonObject> = emptyList(),
    @Serializable(LooseString::class) val status: String = "",
)

/** One item of an answer: a message, or a function to call. */
@Serializable
internal class ResponseItem(
    @Serializable(LooseString::class) val type: String = "",
    @Serializable(LooseList::class) val content: List<Part> = emptyList(),
    @Serializable(LooseString::class) val id: String = "",
    @SerialName("call_id") @Serializable(LooseString::class) val callId: String = "",
    @Serializable(LooseString::class) val name: String = "",
    @Serializable(LooseString::class) val arguments: String = "",
) {
    @Serializable
    class Part(@Serializable(LooseString::class) val type: String = "", @Serializable(LooseString::class) val text: String = "")
}
