package com.macedonga.visor.data.assistant.api

import com.macedonga.visor.domain.util.LooseBoolean
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseString
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The words of an [error] object from a live service, or [raw] when it has none. */
internal fun liveError(error: JsonElement?, raw: String): String =
    ((error as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull.orEmpty().ifEmpty { raw }

// --- Gemini Live: what is sent, one of these at a time ------------------------

@Serializable
internal class GeminiLiveMessage(val setup: Setup? = null, val realtimeInput: Input? = null, val toolResponse: ToolResponse? = null) {
    @Serializable
    class Setup(
        val model: String,
        val generationConfig: Config,
        val systemInstruction: GeminiTurn,
        val sessionResumption: Resumption,
        val tools: List<GeminiTool>?,
    ) {
        val inputAudioTranscription = Empty()
        val outputAudioTranscription = Empty()
        val contextWindowCompression = Compression()
    }

    @Serializable
    class Config(val speechConfig: Speech?, val thinkingConfig: GeminiThinking?) {
        val responseModalities = listOf("AUDIO")
    }

    @Serializable
    class Speech(val voiceConfig: Voice) {
        constructor(voice: String) : this(Voice(Prebuilt(voice)))
    }

    @Serializable
    class Voice(val prebuiltVoiceConfig: Prebuilt)

    @Serializable
    class Prebuilt(val voiceName: String)

    @Serializable
    class Compression {
        val slidingWindow = Empty()
    }

    /** [handle] continues an earlier session. */
    @Serializable
    class Resumption(val handle: String?)

    @Serializable
    class Input(val audio: GeminiData? = null, val video: GeminiData? = null)

    @Serializable
    class ToolResponse(val functionResponses: List<GeminiResult>)
}

/** What Gemini Live says: any of these. */
@Serializable
internal class GeminiLiveEvent(
    val setupComplete: JsonElement? = null,
    val error: JsonElement? = null,
    val sessionResumptionUpdate: Update? = null,
    val goAway: JsonElement? = null,
    val serverContent: Content? = null,
    val toolCall: ToolCall? = null,
) {
    @Serializable
    class Update(@Serializable(LooseString::class) val newHandle: String = "")

    @Serializable
    class Content(
        @Serializable(LooseBoolean::class) val interrupted: Boolean = false,
        val inputTranscription: Words? = null,
        val outputTranscription: Words? = null,
        val modelTurn: GeminiSaid? = null,
        @Serializable(LooseBoolean::class) val turnComplete: Boolean = false,
    )

    @Serializable
    class Words(@Serializable(LooseString::class) val text: String = "")

    @Serializable
    class ToolCall(@Serializable(LooseList::class) val functionCalls: List<GeminiCall> = emptyList())
}

// --- OpenAI's GPT Live and Realtime, and Grok's: what is sent -----------------

@Serializable
internal class AudioAppend(val type: String, val audio: String)

@Serializable
internal class ItemCreate(val type: String, val item: JsonElement)

/** Text and pictures put into the conversation as the wearer's. */
@Serializable
internal class MessageItem(val content: List<JsonElement>) {
    val type = "message"
    val role = "user"
}

@Serializable
internal class SessionMessage<T>(val type: String, val session: T)

@Serializable
internal class PcmFormat {
    val type = "audio/pcm"
    val rate = 24_000
}

@Serializable
internal class AudioSide(
    val format: PcmFormat? = null,
    val voice: String? = null,
    @SerialName("turn_detection") val turnDetection: Typed? = null,
    val transcription: Transcription? = null,
) {
    @Serializable
    class Transcription(val model: String)
}

@Serializable
internal class AudioSetup(val input: AudioSide? = null, val output: AudioSide? = null, val format: PcmFormat? = null)

/** GPT Live: a voice model, which hands what needs tools to [delegation]'s model. */
@Serializable
internal class GptLiveSession(val model: String, val instructions: String, val audio: AudioSetup, val delegation: Delegation) {
    @Serializable
    class Delegation(val responses: Backend) {
        val type = "responses"
    }

    @Serializable
    class Backend(
        val model: String, val instructions: String, val tools: List<JsonElement>?, @SerialName("tool_choice") val toolChoice: String?,
    )
}

/** A Realtime session as OpenAI, Grok and older servers each take it: see LiveModelSession.sendRealtimeUpdate. */
@Serializable
internal class RealtimeSession(
    val instructions: String,
    val type: String? = null,
    val modalities: List<String>? = null,
    @SerialName("output_modalities") val outputModalities: List<String>? = null,
    @SerialName("input_audio_format") val inputAudioFormat: String? = null,
    @SerialName("output_audio_format") val outputAudioFormat: String? = null,
    @SerialName("turn_detection") val turnDetection: Typed? = null,
    val audio: AudioSetup? = null,
    val voice: String? = null,
    val tools: List<JsonElement>? = null,
    @SerialName("tool_choice") val toolChoice: String? = null,
)

/** One event of either; [type] says which of the rest it has. */
@Serializable
internal class RealtimeEvent(
    @Serializable(LooseString::class) val type: String = "",
    @Serializable(LooseString::class) val delta: String = "",
    @Serializable(LooseString::class) val audio: String = "",
    @Serializable(LooseString::class) val transcript: String = "",
    @SerialName("item_id") @Serializable(LooseString::class) val itemId: String = "",
    @SerialName("call_id") @Serializable(LooseString::class) val callId: String = "",
    @Serializable(LooseString::class) val name: String = "",
    @Serializable(LooseString::class) val arguments: String = "",
    val event: RealtimeEvent? = null,
    val item: ResponseItem? = null,
    val response: Response? = null,
    val error: JsonElement? = null,
) {
    @Serializable
    class Response(@Serializable(LooseList::class) val output: List<ResponseItem> = emptyList())
}
