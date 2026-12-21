package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.ModelHttp.Companion.MAX_TOOL_ROUNDS
import com.macedonga.visor.data.assistant.ModelHttp.Companion.THINKING
import com.macedonga.visor.data.assistant.ModelHttp.Companion.THINKING_TOKENS
import com.macedonga.visor.data.assistant.TurnTools.Companion.PHOTO_TOOL
import com.macedonga.visor.data.assistant.api.ChatAnswer
import com.macedonga.visor.data.assistant.api.ChatImage
import com.macedonga.visor.data.assistant.api.ChatRequest
import com.macedonga.visor.data.assistant.api.ChatSaid
import com.macedonga.visor.data.assistant.api.ChatTool
import com.macedonga.visor.data.assistant.api.ChatToolResult
import com.macedonga.visor.data.assistant.api.InputAudio
import com.macedonga.visor.data.assistant.api.PartsMessage
import com.macedonga.visor.data.assistant.api.TextMessage
import com.macedonga.visor.data.assistant.api.TextPart
import com.macedonga.visor.data.assistant.api.Typed
import com.macedonga.visor.data.assistant.api.toArguments
import com.macedonga.visor.data.assistant.api.toElement
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * What an OpenAI-compatible server and model take: reasoning_effort none, max_completion_tokens for max_tokens. [thinks]:
 * the model thinks anyway, and its answer needs room for that.
 */
@Serializable
data class Fields(
    @SerialName("reasoning_off") val reasoningOff: Boolean,
    @SerialName("completion_tokens") val completionTokens: Boolean,
    val thinks: Boolean = false,
)

/** The Chat Completions API of OpenAI and the servers that speak it, local ones included; [store] keeps their [Fields]. */
internal class ChatCompletionsClient(
    private val store: DefaultAssistantConfigRepository,
    private val http: ModelHttp,
    private val tools: TurnTools,
) {
    suspend fun ask(
        c: AssistantConfig,
        model: String,
        system: String,
        past: List<Exchange>,
        question: String,
        image: ByteArray?,
        audio: ByteArray?,
        tokens: Int,
        turn: Turn?,
        searchTool: String? = null,
    ): String {
        val messages = past.asMessages().apply { add(0, TextMessage("system", system).toElement()) }
        messages += if (image == null && audio == null) TextMessage(
                "user",
                question
            ).toElement() else (PartsMessage(
                "user",
                listOfNotNull(
                    TextPart(question).toElement(),
                    audio?.let { InputAudio(it.base64()).toElement() },
                    image?.let { ChatImage(it.jpegDataUrl()).toElement() })
            )).toElement()
        val headers =
            if (c.apiKey.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer ${c.apiKey}")
        val url = c.api.trimEnd('/') + "/chat/completions"
        var offered: List<JsonElement>? = buildList {
            searchTool?.let { add(Typed(it).toElement()) }
            turn?.let { tools.specs(c, it) }.orEmpty().mapTo(this) {
                (ChatTool(
                        ChatTool.Function(
                            it.name,
                            it.help,
                            it.schema.withoutDialect()
                        )
                    )).toElement()
            }
        }.ifEmpty { null }
        var said = ""
        repeat(MAX_TOOL_ROUNDS) {
            val answer = try {
                send(url, headers, ChatRequest(model, messages, offered, tokens))
            } catch (error: IllegalStateException) {
                // A server without tools refuses the field; then the conversation goes on without memory. The person's
                // own tools are never dropped unseen: their refusal is the answer's error.
                // With search on, a refusal may be the search's own: answer() asks again without it.
                if (searchTool != null || offered == null || turn?.box?.tools.orEmpty()
                        .isNotEmpty() || !TOOLS_REFUSED.containsMatchIn(error.message.orEmpty())
                ) throw error
                offered = null
                if (turn?.capturePhoto != null) messages += TextMessage("system", NO_PHOTO).toElement()
                if (turn?.cameraAction != null) messages += TextMessage(
                        "system",
                        "Camera commands are unavailable for this answer. If the wearer asked for a camera action, explain " +
                                "that this model cannot use camera tools. Otherwise answer normally. Do not claim a camera action succeeded."
                    ).toElement()
                send(url, headers, ChatRequest(model, messages, null, tokens))
            }
            val choice = answer.choices.first()
            val message = requireNotNull(choice.message) { "the model answered without a message" }
            val reply = VisorJson.decodeFromJsonElement<ChatSaid>(message)
            val text =
                reply.content.ifBlank { reply.audio?.transcript.orEmpty() }.replace(THINKING, "")
            check(text.isNotBlank() || choice.finishReason != "length") { "the model used its whole answer thinking" }
            if (text.isNotBlank()) said = text
            if (reply.toolCalls.isNullOrEmpty() || turn == null) return said
            check(offered != null) { "the model requested a tool after tools were disabled" }
            messages += message
            var photo: ByteArray? = null
            for (call in reply.toolCalls) {
                val out = tools.run(call.function.name, call.function.arguments.toArguments(), turn)
                messages += ChatToolResult(call.id, out.text).toElement()
                if (call.function.name == PHOTO_TOOL && !out.isError) photo = turn.photo
            }
            photo?.let {
                messages += (PartsMessage(
                        "user",
                        listOf(
                            TextPart("The current view from the glasses.").toElement(),
                            ChatImage(it.jpegDataUrl()).toElement()
                        )
                    )).toElement()
            }
        }
        return said
    }

    /**
     * A reasoning model otherwise spends the whole answer thinking (LM Studio, llama.cpp), or refuses tools on this API
     * (OpenAI's GPT-6), so reasoning_effort goes out as none; a model without reasoning refuses the field. OpenAI's newer
     * models, and servers relaying them (Azure, a proxy), want max_completion_tokens. The first answer finds out which,
     * and that is kept for the address and model.
     */
    private suspend fun send(
        url: String,
        headers: Map<String, String>,
        body: ChatRequest
    ): ChatAnswer {
        val key = url + " " + body.model
        val known = store.fields(key)
        // Every OpenAI model takes max_completion_tokens.
        var f = known ?: Fields(reasoningOff = true, completionTokens = "api.openai.com" in url)
        while (true) {
            try {
                val answer = VisorJson.decodeFromString<ChatAnswer>(
                    http.post(
                        url,
                        headers,
                        VisorJson.encodeToString(shaped(body, f))
                    )
                )
                // A model that cannot stop thinking (Gemini's Pro models) spends a spoken answer's tokens on it.
                if (known == null && !f.reasoningOff && !f.thinks && thoughtOnly(answer)) {
                    f = f.copy(thinks = true)
                    continue
                }
                return answer.also { if (f != known) store.keep(key, f) }
            } catch (error: IllegalStateException) {
                val why = error.message.orEmpty()
                f = when {
                    // Not every server names the field: Google answers "Request contains an invalid argument".
                    known == null && f.reasoningOff && ("reasoning" in why || "answered 400:" in why) -> f.copy(
                        reasoningOff = false
                    )

                    known == null && !f.completionTokens && "max_completion_tokens" in why -> f.copy(
                        completionTokens = true
                    )

                    else -> throw error
                }
            }
        }
    }

    private fun thoughtOnly(answer: ChatAnswer): Boolean {
        val choice = answer.choices.firstOrNull() ?: return false
        val said = VisorJson.decodeFromJsonElement<ChatSaid>(choice.message ?: return false)
        return choice.finishReason == "length" && said.content.replace(THINKING, "")
            .isBlank() && said.toolCalls == null
    }

    private fun shaped(body: ChatRequest, f: Fields): ChatRequest {
        val room = if (f.thinks) (body.maxTokens ?: 0) + THINKING_TOKENS else body.maxTokens
        return body.copy(
            maxTokens = if (f.completionTokens) null else room,
            maxCompletionTokens = if (f.completionTokens) room else null,
            reasoningEffort = if (f.reasoningOff) "none" else null,
        )
    }

    private companion object {
        val TOOLS_REFUSED = Regex("tool|function", RegexOption.IGNORE_CASE)
        const val NO_PHOTO =
            "This model cannot see what the wearer sees. If the question needs it, say so briefly."
    }
}
