package com.macedonga.visor.data.assistant

import android.util.Base64
import com.macedonga.visor.data.assistant.api.TextMessage
import com.macedonga.visor.data.assistant.api.errorMessage
import com.macedonga.visor.data.http.call
import com.macedonga.visor.data.http.read
import com.macedonga.visor.data.http.text
import com.macedonga.visor.data.http.within
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.OkHttpClient

/** Why a cloud speech service gave no audio, in its own words where it gave any. */
class SpeechError(message: String) : Exception(message)

// The path is not on this service; the other request shape may be.
private class NotHere : Exception()

// "OpenAI compatible" speech has two shapes: POST audio/speech answers with the audio; some services (MiMo)
// only have chat completions with an audio object, answered base64 in the message.
private enum class SpeechShape { AUDIO_SPEECH, CHAT_AUDIO }

/** Speech from the cloud service the wearer set: what it says, and which voices it has. */
@Singleton
class CloudSpeech @Inject constructor(private val http: OkHttpClient, @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher) {
    // Which shape each address answers, found on its first call.
    private val shapes = ConcurrentHashMap<String, SpeechShape>()

    /** [text] spoken by the cloud speech service. The first call to an address finds out which shape it answers. */
    suspend fun speak(config: AssistantConfig, text: String): SpeechPcm =
        withContext(ioDispatcher) {
            val base = config.ttsBaseUrl.trim().trimEnd('/')
            if (base.isEmpty()) throw SpeechError("no speech service is set")
            if (config.ttsModel.isBlank()) throw SpeechError("no speech model is chosen")
            val known = shapes[base]
            for (shape in known?.let(::listOf) ?: SpeechShape.entries) {
                try {
                    val wav = request(config, base, text, shape)
                    shapes[base] = shape
                    return@withContext parseWav(wav)
                } catch (_: NotHere) {
                }
            }
            throw SpeechError(if (known != null) "the service answered 404" else "the service has neither audio/speech nor audio in chat completions")
        }

    /**
     * The voices the speech service lists for its model on GET audio/voices, an extension some services have (#154):
     * `{"voices": ["alba", ...]}`, or LocalAI's `{"data": [{"model": ..., "voices": [...]}]}` (from #155). Empty when it
     * has no list, and the voice is then typed in.
     */
    suspend fun voices(config: AssistantConfig): List<String> = withContext(ioDispatcher) {
        val base = config.ttsBaseUrl.trim().trimEnd('/')
        if (base.isEmpty()) return@withContext emptyList()
        val model = config.ttsModel.takeIf { it.isNotBlank() }
            ?.let { "?model=" + URLEncoder.encode(it, "UTF-8") }.orEmpty()
        // The key goes to the service the wearer typed, never where a redirect points.
        val unredirected = http.within(8_000, 10_000).newBuilder().followRedirects(false).build()
        try {
            val (code, text) = unredirected.call(
                    "$base/audio/voices$model",
                    bearerHeaders(config.ttsApiKey.trim())
                ).read { it.code to it.text() }
            if (code !in 200..299) return@withContext emptyList()
            val answer = VisorJson.decodeFromString<VoiceList>(text)
            val data = answer.data as? JsonArray
            val groups = data.orEmpty().filter { it is JsonObject && "voices" in it }
                .map { VisorJson.decodeFromJsonElement<VoiceList>(it) }
            val list = answer.voices as? JsonArray
                ?: (groups.firstOrNull { it.model == config.ttsModel.trim() }
                    ?: groups.singleOrNull())?.let { it.voices as? JsonArray }
                ?: data?.takeIf { groups.isEmpty() }
                ?: return@withContext emptyList()
            list.mapNotNull { v ->
                when (v) {
                    is JsonPrimitive -> v.content.takeIf { v.isString }
                    is JsonObject -> VisorJson.decodeFromJsonElement<NamedVoice>(v)
                        .run { id.ifBlank { voiceId }.ifBlank { name } }

                    else -> null
                }?.takeIf { it.isNotBlank() }
            }.distinct()
        } catch (_: IOException) {
            emptyList()
        } catch (_: SerializationException) {
            emptyList()
        }
    }

    /** Says [line] in the cloud voice on this phone's speaker: no model and no glasses. */
    suspend fun preview(config: AssistantConfig, line: String) =
        playAloud(speak(config, line))

    // WAV, not raw PCM: its header carries the rate, whatever the service samples at.
    private fun body(config: AssistantConfig, text: String, shape: SpeechShape): String = when (shape) {
        SpeechShape.AUDIO_SPEECH ->
            VisorJson.encodeToString(
                SpeechRequest(
                    config.ttsModel,
                    text,
                    config.ttsVoice.ifBlank { "alloy" },
                    "wav"
                )
            )
        // The text to say goes in the assistant's message; the user's would be a style instruction.
        SpeechShape.CHAT_AUDIO -> VisorJson.encodeToString(
            ChatSpeechRequest(
                config.ttsModel,
                listOf(TextMessage("assistant", text)),
                ChatSpeechRequest.Audio("wav", config.ttsVoice.ifBlank { null })
            ),
        )
    }

    private suspend fun request(
        config: AssistantConfig,
        base: String,
        text: String,
        shape: SpeechShape
    ): ByteArray {
        val chat = shape == SpeechShape.CHAT_AUDIO
        val answer = http.within(8_000, 20_000).call(
            if (chat) "$base/chat/completions" else "$base/audio/speech",
            bearerHeaders(config.ttsApiKey.trim()) + ("Content-Type" to "application/json"),
            body(config, text, shape).toByteArray(),
        ).read {
            if (it.code in 200..299) return@read it.body.bytes()
            val words = it.text()
            val message = errorMessage(words)
            // A 404 with the API's own error is an answer (an unknown model); a bare one is a missing path.
            if (it.code == 404 && message == null) throw NotHere()
            throw SpeechError(message ?: words.take(200).ifBlank { "HTTP ${it.code}" })
        }
        if (!chat) return answer
        val data = runCatching {
            VisorJson.decodeFromString<ChatSpeechAnswer>(answer.decodeToString()).choices.first().message.audio.data
        }.getOrElse { throw SpeechError("the service sent no audio in its answer") }
        return Base64.decode(data, Base64.DEFAULT)
    }
}

/** The services' lists differ: names or objects, in "voices" or "data", or there by model. */
@Serializable
private class VoiceList(
    val voices: JsonElement? = null,
    val data: JsonElement? = null,
    @Serializable(LooseString::class) val model: String = "",
)

@Serializable
private class NamedVoice(
    @Serializable(LooseString::class) val id: String = "",
    @SerialName("voice_id") @Serializable(LooseString::class) val voiceId: String = "",
    @Serializable(LooseString::class) val name: String = "",
)

@Serializable
private class SpeechRequest(
    val model: String,
    val input: String,
    val voice: String,
    @SerialName("response_format") val format: String,
)

@Serializable
private class ChatSpeechRequest(
    val model: String,
    val messages: List<TextMessage>,
    val audio: Audio
) {
    @Serializable
    class Audio(val format: String, val voice: String?)
}

@Serializable
private class ChatSpeechAnswer(val choices: List<Choice>) {
    @Serializable
    class Choice(val message: Message)

    @Serializable
    class Message(val audio: Audio)

    // Base64.
    @Serializable
    class Audio(val data: String)
}
