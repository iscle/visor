package com.macedonga.visor.domain.model.assistant

import kotlinx.serialization.Serializable

/** How the assistant answers. The key stays in this app's private storage. */
// Saved under these names: a field renamed is a setting lost.
@Serializable
data class AssistantConfig(
    val enabled: Boolean = true,
    val provider: Provider = Provider.CLAUDE,
    val apiKey: String = "",
    val model: String = "",
    // The model that writes each day's lines in the diary; empty, the answers' model.
    val linesModel: String = "",
    val baseUrl: String = "https://api.openai.com/v1",
    val webSearch: Boolean = false,
    // Send the glasses' microphone audio straight to the model instead of a transcript.
    val audioInput: Boolean = false,
    // Let a visual question use the glasses' camera.
    val vision: Boolean = true,
    // Include a photo from the glasses' camera with every question while vision is on.
    val alwaysPhoto: Boolean = false,
    // Let a partner-language voice command take a photo; it turns on the glasses' Robusta switch, not Developer mode.
    val voicePhotos: Boolean = false,
    // Who says the answers: the glasses' own voice, the phone's engine streamed to them, or a cloud service.
    val tts: TtsPath = TtsPath.GLASSES,
    // The cloud speech service, OpenAI compatible; the key stays out of backups like the model's.
    val ttsBaseUrl: String = "https://api.openai.com/v1",
    val ttsApiKey: String = "",
    val ttsModel: String = "",
    val ttsVoice: String = "",
    // No spoken answer when every tool the model used did what was asked, such as music that now plays.
    val quietAfterActions: Boolean = false,
    // The language the wearer speaks, as a BCP 47 tag, when the glasses have no pack for it; empty, the glasses' own.
    // The phone then hears every question, the model answers in it, and the phone's voice speaks.
    val speechLanguage: String = "",
    val instructions: String = "",
    // How long a conversation is remembered after its last question.
    val memoryMinutes: Int = 10,
    // How long the glasses wait for an answer before they give up, written to them on connect.
    val answerWaitSeconds: Int = 45,
    // The ChatGPT account signed in for the ChatGPT provider, by its email; empty when signed out.
    val chatGpt: String = "",
    // Live AI: null answers with speech recognition and the model above; a live provider connects over audio.
    val liveProvider: Provider? = null,
    val liveApiKey: String = "",
    val liveBaseUrl: String = "https://api.openai.com/v1",
    val liveModel: String = "",
    val liveVoice: String = "",
    // Questions the wearer's own wake phrase starts go to this OpenAI-compatible server instead (#100); off while empty.
    val phraseBaseUrl: String = "",
    val phraseApiKey: String = "",
    val phraseModel: String = "",
) {
    /** The model for a question the custom wake phrase started, or null when that phrase uses the main one. */
    val phraseConfig: AssistantConfig? get() = if (phraseBaseUrl.isBlank()) null
        else copy(provider = Provider.OPENAI_COMPATIBLE, baseUrl = phraseBaseUrl, apiKey = phraseApiKey, model = phraseModel, linesModel = "")

    /** A model can answer: a service needs its key or sign-in, an OpenAI-compatible server may need neither. */
    val hasModel: Boolean get() = when (provider) {
        Provider.OPENAI_COMPATIBLE -> true
        Provider.CHATGPT -> chatGpt.isNotEmpty()
        else -> apiKey.isNotBlank()
    }

    /** The API address: the service's own, or the one typed in for an OpenAI-compatible server. */
    val api: String get() = if (provider == Provider.OPENAI_COMPATIBLE) baseUrl else provider.api

    /** The model asked: the one chosen, or the provider's own default. */
    val answerModel: String get() = model.ifBlank { provider.defaultModel }

    /** Live AI uses the same provider as the main model, so its key and server address are shared. */
    val liveSameProvider: Boolean get() = liveProvider != null && liveProvider == provider

    val effectiveLiveKey: String get() = if (liveSameProvider) apiKey else liveApiKey

    val effectiveLiveApi: String get() = when (val p = liveProvider) {
        null -> ""
        Provider.OPENAI_COMPATIBLE -> if (liveSameProvider) baseUrl else liveBaseUrl
        else -> p.api
    }

    val effectiveLiveModel: String get() = liveModel.ifBlank { liveProvider?.liveDefaultModel.orEmpty() }

    val effectiveLiveVoice: String get() = liveVoice.ifBlank { liveProvider?.liveDefaultVoice.orEmpty() }

    /** A live audio-to-audio model is chosen and ready to open a session. */
    val hasLiveModel: Boolean get() = when (liveProvider) {
        null -> false
        Provider.OPENAI_COMPATIBLE -> effectiveLiveApi.isNotBlank() && effectiveLiveModel.isNotBlank()
        else -> effectiveLiveKey.isNotBlank() && effectiveLiveModel.isNotBlank()
    }
}

/** Who says the answer out loud. */
enum class TtsPath { GLASSES, PHONE, CLOUD }

/** Languages the wearer can speak that the glasses have no pack for, heard and spoken by the phone. */
val SPEECH_LANGUAGES = listOf(
    "ru-RU", "uk-UA", "pl-PL", "cs-CZ", "ro-RO", "hu-HU", "el-GR", "sv-SE", "da-DK", "nb-NO", "fi-FI",
    "he-IL", "ar-SA", "vi-VN", "id-ID", "th-TH",
)

/** The waits offered: 20 is the glasses' own; their watchdog ends a turn still processing at 60. */
val ANSWER_WAITS = listOf(20, 30, 45, 55)
