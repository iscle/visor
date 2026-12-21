package com.macedonga.visor.data.assistant

import android.util.Base64
import com.macedonga.visor.data.assistant.api.FunctionTool
import com.macedonga.visor.data.assistant.api.TextMessage
import com.macedonga.visor.data.assistant.api.errorMessage
import com.macedonga.visor.data.assistant.api.toElement
import com.macedonga.visor.data.http.send
import com.macedonga.visor.data.http.text
import com.macedonga.visor.domain.model.assistant.ModelRefused
import io.ktor.client.HttpClient
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The one way a request goes to a model's server, for every provider's API. */
internal class ModelHttp(private val http: HttpClient) {
    /** The answer's text. */
    suspend fun post(url: String, headers: Map<String, String>, body: String): String {
        // A local model reading a picture can take a while; each turn still has its own budget above.
        val answer = http.send(url, 5_000, 45_000, mapOf("content-type" to "application/json") + headers, body.toByteArray())
        val code = answer.status.value
        val text = answer.text()
        if (code !in 200..299) throw ModelRefused(
            code,
            text.errorMessage() ?: text.take(200),
            code.refusal(text)
        )
        return text
    }

    companion object {
        // A tool often looks something up, acts, then answers: room for a few of those.
        const val MAX_TOOL_ROUNDS = 6
        const val THINKING_TOKENS = 4_000

        /** Thinking a server left inline in the answer. */
        val THINKING = Regex("(?s)<think>.*?</think>")
        val REASONING_REFUSED =
            Regex("reasoning|encrypted|include|thinking", RegexOption.IGNORE_CASE)

        /** The namespace the ChatGPT plan and Live AI may put Visor's tools in. */
        const val NAMESPACE = "visor"
    }
}

/** The conversation so far: each question and its answer. */
internal fun List<Exchange>.asMessages(): MutableList<JsonElement> =
    flatMapTo(ArrayList()) {
        listOf(
            (TextMessage("user", it.asked())).toElement(),
            (TextMessage("assistant", it.told())).toElement()
        )
    }

internal fun ByteArray.base64(): String = Base64.encodeToString(this, Base64.NO_WRAP)

internal fun ByteArray.jpegDataUrl() = "data:image/jpeg;base64," + base64()

internal fun ToolSpec.functionTool() = FunctionTool(name, help, schema.withoutDialect())

// Some servers refuse a schema that names its own dialect.
internal fun JsonObject.withoutDialect() = JsonObject(this - "\$schema")
