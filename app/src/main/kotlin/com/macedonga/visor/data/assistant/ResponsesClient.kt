package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.ModelHttp.Companion.MAX_TOOL_ROUNDS
import com.macedonga.visor.data.assistant.ModelHttp.Companion.NAMESPACE
import com.macedonga.visor.data.assistant.ModelHttp.Companion.REASONING_REFUSED
import com.macedonga.visor.data.assistant.ModelHttp.Companion.THINKING
import com.macedonga.visor.data.assistant.ModelHttp.Companion.THINKING_TOKENS
import com.macedonga.visor.data.assistant.TurnTools.Companion.PHOTO_TOOL
import com.macedonga.visor.data.assistant.api.FunctionOutput
import com.macedonga.visor.data.assistant.api.InputAudio
import com.macedonga.visor.data.assistant.api.InputImage
import com.macedonga.visor.data.assistant.api.InputText
import com.macedonga.visor.data.assistant.api.PartsMessage
import com.macedonga.visor.data.assistant.api.ResponseItem
import com.macedonga.visor.data.assistant.api.ResponsesAnswer
import com.macedonga.visor.data.assistant.api.ResponsesRequest
import com.macedonga.visor.data.assistant.api.ToolNamespace
import com.macedonga.visor.data.assistant.api.Typed
import com.macedonga.visor.data.assistant.api.toArguments
import com.macedonga.visor.data.assistant.api.toElement
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * The Responses API: OpenAI's and Grok's way to search the web, and the only way to the ChatGPT plan, through
 * [chatGpt]. Nothing is stored on the server, so each round carries the whole exchange, the model's own output items
 * included. What a server refused goes in [refused].
 */
internal class ResponsesClient(
    private val chatGpt: DefaultChatGptRepository,
    private val http: ModelHttp,
    private val tools: TurnTools,
    private val refused: MutableSet<String>,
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
        search: Boolean,
        turn: Turn?,
    ): String {
        val input = past.asMessages()
        input += (PartsMessage("user", inputContent(question, image, audio))).toElement()
        val functions = turn?.let { tools.specs(c, it) }.orEmpty().map(ToolSpec::functionTool)
        // The plan takes functions grouped in a namespace; should it refuse that, they go as a plain list.
        val plan = c.provider == Provider.CHATGPT
        fun offered() = buildList {
            if (search) add(Typed("web_search").toElement())
            if (functions.isEmpty()) return@buildList
            if (plan && PLAN_FLAT !in refused) add(
                ToolNamespace(
                        NAMESPACE,
                        "Visor's tools on the glasses and the phone.",
                        functions
                    ).toElement()
            )
            else functions.mapTo(this) { it.toElement() }
        }

        fun body() = ResponsesRequest(model, system, input, offered().ifEmpty { null })
        var said = ""
        repeat(MAX_TOOL_ROUNDS) {
            val answer = try {
                respond(c, body(), tokens)
            } catch (error: IllegalStateException) {
                if (!plan || PLAN_FLAT in refused || functions.isEmpty() || !NAMESPACE_REFUSED.containsMatchIn(
                        error.message.orEmpty()
                    )
                ) throw error
                refused += PLAN_FLAT
                respond(c, body(), tokens)
            }
            val items = answer.output.map { VisorJson.decodeFromJsonElement<ResponseItem>(it) }
            val text = items.filter { it.type == "message" }.flatMap { it.content }
                .filter { it.type == "output_text" }
                .joinToString("") { it.text }.replace(THINKING, "")
            if (text.isNotBlank()) said = text
            val calls = items.filter { it.type == "function_call" }
            check(said.isNotBlank() || calls.isNotEmpty() || answer.status != "incomplete") { "the model used its whole answer thinking" }
            if (calls.isEmpty() || turn == null) return said
            input += answer.output
            var photo: ByteArray? = null
            for (call in calls) {
                // A function from the namespace may come back named with it.
                val name = call.name.removePrefix("$NAMESPACE.").removePrefix("${NAMESPACE}__")
                val out = tools.run(name, call.arguments.toArguments(), turn)
                input += FunctionOutput(call.callId, out.text).toElement()
                if (name == PHOTO_TOOL && !out.isError) photo = turn.photo
            }
            photo?.let {
                input += (PartsMessage(
                        "user",
                        inputContent("The current view from the glasses.", it)
                    )).toElement()
            }
        }
        return said
    }

    /**
     * One Responses API call, with a key or paid by the ChatGPT plan. A short think keeps a spoken answer quick, and
     * its encrypted reasoning comes back for the next round; a model that does not reason refuses both, and is then
     * asked without them.
     */
    private suspend fun respond(
        c: AssistantConfig,
        body: ResponsesRequest,
        tokens: Int
    ): ResponsesAnswer {
        val plan = c.provider == Provider.CHATGPT
        val url = c.api.trimEnd('/') + "/responses"
        val key = (if (plan) "plan " else "$url ") + body.model
        val call: suspend (ResponsesRequest) -> ResponsesAnswer =
            if (plan) chatGpt::respond else { b ->
                VisorJson.decodeFromString(
                    http.post(
                        url,
                        c.apiKey.bearerHeaders(),
                        VisorJson.encodeToString(b)
                    )
                )
            }
        // The plan takes no length limit; it sets its own.
        val plain = if (plan) body else body.copy(maxOutputTokens = tokens + THINKING_TOKENS)
        if (key in refused) return call(plain)
        return try {
            call(
                plain.copy(
                    reasoning = ResponsesRequest.Reasoning("low"),
                    include = listOf("reasoning.encrypted_content")
                )
            )
        } catch (error: IllegalStateException) {
            if (!REASONING_REFUSED.containsMatchIn(error.message.orEmpty())) throw error
            refused += key
            call(plain)
        }
    }

    /** Responses API content: the text, and the glasses' audio and photo when there are any. */
    private fun inputContent(
        text: String,
        image: ByteArray?,
        audio: ByteArray? = null
    ): List<JsonElement> = listOfNotNull(
        InputText(text).toElement(),
        audio?.let { (InputAudio(it.base64())).toElement() },
        image?.let { (InputImage(it.jpegDataUrl())).toElement() },
    )

    private companion object {
        val NAMESPACE_REFUSED = Regex("namespace", RegexOption.IGNORE_CASE)
        const val PLAN_FLAT = "plan flat tools"
    }
}
