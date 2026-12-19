package com.macedonga.visor.data.assistant

import android.content.Context
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.TtsPath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

class AssistantConfigStore(context: Context) {

    private val prefs = context.getSharedPreferences("assistant", Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(load())
    val config: StateFlow<AssistantConfig> = _config.asStateFlow()

    private val _sessionVoices = MutableStateFlow(prefs.getStringSet(SESSION_VOICES, null).orEmpty().toSet())
    /** Voices the glasses spoke session turns in, where the phone speaks. */
    val sessionVoices: StateFlow<Set<String>> = _sessionVoices.asStateFlow()

    fun markSessionVoice(voice: String) = setSessionVoices { it + voice }

    /** A plain turn in [voice]: the glasses speak it again, as after Visor turned their session path off. */
    fun forgetSessionVoice(voice: String) = setSessionVoices { it - voice }

    private fun setSessionVoices(change: (Set<String>) -> Set<String>) {
        _sessionVoices.update(change)
        prefs.edit().putStringSet(SESSION_VOICES, _sessionVoices.value).apply()
    }

    /** The [Fields] found for an address and model, kept until either changes. */
    fun fields(key: String): Fields? = runCatching {
        JSONObject(prefs.getString(FIELDS, null) ?: return null).optJSONObject(key)
            ?.let { Fields(it.getBoolean("reasoning_off"), it.getBoolean("completion_tokens"), it.optBoolean("thinks")) }
    }.getOrNull()

    fun keep(key: String, fields: Fields) {
        val all = runCatching { JSONObject(prefs.getString(FIELDS, null) ?: "{}") }.getOrDefault(JSONObject())
        all.put(key, JSONObject().put("reasoning_off", fields.reasoningOff).put("completion_tokens", fields.completionTokens).put("thinks", fields.thinks))
        prefs.edit().putString(FIELDS, all.toString()).apply()
    }

    private val _noSearch = MutableStateFlow(prefs.getStringSet(NO_SEARCH, null).orEmpty().toSet())
    /** The provider and model pairs that refused a web search, so their answers go without it. */
    val noSearch: StateFlow<Set<String>> = _noSearch.asStateFlow()

    fun cannotSearch(c: AssistantConfig): Boolean = modelKey(c) in _noSearch.value

    fun markCannotSearch(c: AssistantConfig) = setNoSearch(_noSearch.value + modelKey(c))

    private fun setNoSearch(keys: Set<String>) {
        _noSearch.value = keys
        prefs.edit().putStringSet(NO_SEARCH, keys).apply()
    }

    private val _noAudio = MutableStateFlow(prefs.getStringSet(NO_AUDIO, null).orEmpty().toSet())
    /** The provider and model pairs that refused audio input, so their answers go from the transcript. */
    val noAudio: StateFlow<Set<String>> = _noAudio.asStateFlow()

    fun cannotHear(c: AssistantConfig): Boolean = modelKey(c) in _noAudio.value

    fun markCannotHear(c: AssistantConfig) = setNoAudio(_noAudio.value + modelKey(c))

    private fun setNoAudio(keys: Set<String>) {
        _noAudio.value = keys
        prefs.edit().putStringSet(NO_AUDIO, keys).apply()
    }

    /**
     * Another provider, with the key and models it had last time; the ones left keep theirs for the way back. A
     * ChatGPT sign-in stays with ChatGPT.
     */
    fun switchProvider(to: Provider) {
        val c = _config.value
        if (c.provider == to) return
        val slots = runCatching { JSONObject(prefs.getString(SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        slots.put(c.provider.name, JSONObject().put("key", c.apiKey).put("model", c.model).put("lines", c.linesModel))
        prefs.edit().putString(SLOTS, slots.toString()).apply()
        val slot = slots.optJSONObject(to.name)
        // If Live AI was sharing the old provider's key, keep that key on Live AI now that the main provider moved.
        val carriedLiveKey = if (c.liveProvider == c.provider && c.liveApiKey.isBlank()) c.apiKey else c.liveApiKey
        val carriedLiveUrl = if (c.liveProvider == Provider.OPENAI_COMPATIBLE && c.provider == Provider.OPENAI_COMPATIBLE) c.baseUrl else c.liveBaseUrl
        update {
            it.copy(
                provider = to,
                apiKey = slot?.optString("key").orEmpty(),
                model = slot?.optString("model").orEmpty(),
                linesModel = slot?.optString("lines").orEmpty(),
                liveApiKey = carriedLiveKey,
                liveBaseUrl = carriedLiveUrl,
            )
        }
    }

    /** Another Live AI provider (or null for the main text model), keeping each provider's key, model and voice. */
    fun switchLiveProvider(to: Provider?) {
        val c = _config.value
        if (c.liveProvider == to) return
        val liveSlots = runCatching { JSONObject(prefs.getString(LIVE_SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        c.liveProvider?.let { prev ->
            liveSlots.put(
                prev.name,
                JSONObject().put("key", c.effectiveLiveKey).put("model", c.liveModel).put("voice", c.liveVoice).put("url", c.effectiveLiveApi),
            )
            prefs.edit().putString(LIVE_SLOTS, liveSlots.toString()).apply()
        }
        if (to == null) {
            update { it.copy(liveProvider = null) }
            return
        }
        val slot = liveSlots.optJSONObject(to.name)
        val mainSlots = runCatching { JSONObject(prefs.getString(SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        val key = slot?.optString("key").orEmpty().ifBlank { mainSlots.optJSONObject(to.name)?.optString("key").orEmpty() }
        update {
            it.copy(
                liveProvider = to,
                liveApiKey = key,
                liveModel = slot?.optString("model").orEmpty(),
                liveVoice = slot?.optString("voice").orEmpty(),
                liveBaseUrl = if (to == Provider.OPENAI_COMPATIBLE) slot?.optString("url")?.takeIf { u -> u.isNotBlank() } ?: it.liveBaseUrl else it.liveBaseUrl,
            )
        }
    }

    /** Every provider's saved key and models, including the active one, for an encrypted backup. */
    fun exportSlots(): JSONObject {
        val slots = runCatching { JSONObject(prefs.getString(SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        val c = _config.value
        slots.put(c.provider.name, JSONObject().put("key", c.apiKey).put("model", c.model).put("lines", c.linesModel))
        return slots
    }

    /** Merges saved provider slots from an encrypted backup. */
    fun importSlots(incoming: JSONObject) {
        val slots = runCatching { JSONObject(prefs.getString(SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        for (name in incoming.keys()) {
            val o = incoming.optJSONObject(name) ?: continue
            if (Provider.entries.none { it.name == name }) continue
            slots.put(
                name,
                JSONObject()
                    .put("key", o.optString("key"))
                    .put("model", o.optString("model"))
                    .put("lines", o.optString("lines")),
            )
        }
        prefs.edit().putString(SLOTS, slots.toString()).apply()
    }

    /** Every Live AI provider's saved key, model, voice and URL, including the active one, for an encrypted backup. */
    fun exportLiveSlots(): JSONObject {
        val slots = runCatching { JSONObject(prefs.getString(LIVE_SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        val c = _config.value
        c.liveProvider?.let { p ->
            slots.put(
                p.name,
                JSONObject().put("key", c.effectiveLiveKey).put("model", c.liveModel).put("voice", c.liveVoice).put("url", c.effectiveLiveApi),
            )
        }
        return slots
    }

    /** Merges saved Live AI provider slots from an encrypted backup. */
    fun importLiveSlots(incoming: JSONObject) {
        val slots = runCatching { JSONObject(prefs.getString(LIVE_SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        for (name in incoming.keys()) {
            val o = incoming.optJSONObject(name) ?: continue
            if (Provider.entries.none { it.name == name && it.live }) continue
            slots.put(
                name,
                JSONObject()
                    .put("key", o.optString("key"))
                    .put("model", o.optString("model"))
                    .put("voice", o.optString("voice"))
                    .put("url", o.optString("url")),
            )
        }
        prefs.edit().putString(LIVE_SLOTS, slots.toString()).apply()
    }

    fun update(change: (AssistantConfig) -> AssistantConfig) {
        val before = _config.value
        val next = change(before)
        // Turned on again, search and audio are tried again with every model.
        if (next.webSearch && !before.webSearch && _noSearch.value.isNotEmpty()) setNoSearch(emptySet())
        if (next.audioInput && !before.audioInput && _noAudio.value.isNotEmpty()) setNoAudio(emptySet())
        // What a server took holds for the address and models it was found with.
        val moved = next.provider != before.provider || next.baseUrl != before.baseUrl || next.model != before.model ||
            next.linesModel != before.linesModel
        prefs.edit()
            .apply { if (moved) remove(FIELDS) }
            .putBoolean("enabled", next.enabled)
            .putString("provider", next.provider.name)
            .putString("api_key", next.apiKey)
            .putString("model", next.model)
            .putString("lines_model", next.linesModel)
            .putString("base_url", next.baseUrl)
            .putBoolean("web_search", next.webSearch)
            .putBoolean("audio_input", next.audioInput)
            .putBoolean("vision", next.vision)
            .putBoolean("always_photo", next.alwaysPhoto)
            .putBoolean("voice_photos", next.voicePhotos)
            .putString("tts", next.tts.name)
            .putString("tts_base_url", next.ttsBaseUrl)
            .putString("tts_api_key", next.ttsApiKey)
            .putString("tts_model", next.ttsModel)
            .putString("tts_voice", next.ttsVoice)
            .putString("phrase_base_url", next.phraseBaseUrl)
            .putString("phrase_api_key", next.phraseApiKey)
            .putString("phrase_model", next.phraseModel)
            .putBoolean("quiet_after_actions", next.quietAfterActions)
            .putString("speech_language", next.speechLanguage)
            .putString("instructions", next.instructions)
            .putInt("memory_minutes", next.memoryMinutes)
            .putInt("answer_wait_s", next.answerWaitSeconds)
            .putString("chatgpt", next.chatGpt)
            .putString("live_provider", next.liveProvider?.name.orEmpty())
            .putString("live_api_key", next.liveApiKey)
            .putString("live_base_url", next.liveBaseUrl)
            .putString("live_model", next.liveModel)
            .putString("live_voice", next.liveVoice)
            .apply()
        _config.value = next
    }

    private fun load(): AssistantConfig {
        val d = AssistantConfig()
        val baseUrl = prefs.getString("base_url", d.baseUrl).orEmpty()
        val provider = runCatching { Provider.valueOf(prefs.getString("provider", null).orEmpty()) }.getOrDefault(d.provider)
        val liveBaseUrl = prefs.getString("live_base_url", d.liveBaseUrl).orEmpty()
        val rawLiveProvider = prefs.getString("live_provider", "").orEmpty()
            .takeIf { it.isNotEmpty() }
            ?.let { runCatching { Provider.valueOf(it) }.getOrNull() }
            ?.takeIf { it.live }
        val liveProvider = if (rawLiveProvider == Provider.OPENAI_COMPATIBLE) Provider.at(liveBaseUrl)?.takeIf { it.live } ?: rawLiveProvider else rawLiveProvider
        return AssistantConfig(
            enabled = prefs.getBoolean("enabled", d.enabled),
            // A known service's address typed in by hand is that service's preset.
            provider = if (provider == Provider.OPENAI_COMPATIBLE) Provider.at(baseUrl) ?: provider else provider,
            apiKey = prefs.getString("api_key", d.apiKey).orEmpty(),
            model = prefs.getString("model", d.model).orEmpty(),
            linesModel = prefs.getString("lines_model", d.linesModel).orEmpty(),
            baseUrl = baseUrl,
            webSearch = prefs.getBoolean("web_search", d.webSearch),
            audioInput = prefs.getBoolean("audio_input", d.audioInput),
            vision = prefs.getBoolean("vision", d.vision),
            alwaysPhoto = prefs.getBoolean("always_photo", d.alwaysPhoto),
            voicePhotos = prefs.getBoolean("voice_photos", d.voicePhotos),
            // Before "tts", a boolean chose the glasses' voice or the phone's.
            tts = prefs.getString("tts", null)?.let { runCatching { TtsPath.valueOf(it) }.getOrNull() }
                ?: if (prefs.getBoolean("glasses_voice", true)) TtsPath.GLASSES else TtsPath.PHONE,
            ttsBaseUrl = prefs.getString("tts_base_url", d.ttsBaseUrl).orEmpty(),
            ttsApiKey = prefs.getString("tts_api_key", d.ttsApiKey).orEmpty(),
            ttsModel = prefs.getString("tts_model", d.ttsModel).orEmpty(),
            ttsVoice = prefs.getString("tts_voice", d.ttsVoice).orEmpty(),
            phraseBaseUrl = prefs.getString("phrase_base_url", d.phraseBaseUrl).orEmpty(),
            phraseApiKey = prefs.getString("phrase_api_key", d.phraseApiKey).orEmpty(),
            phraseModel = prefs.getString("phrase_model", d.phraseModel).orEmpty(),
            quietAfterActions = prefs.getBoolean("quiet_after_actions", d.quietAfterActions),
            speechLanguage = prefs.getString("speech_language", d.speechLanguage).orEmpty(),
            instructions = prefs.getString("instructions", d.instructions).orEmpty(),
            memoryMinutes = prefs.getInt("memory_minutes", d.memoryMinutes),
            answerWaitSeconds = prefs.getInt("answer_wait_s", d.answerWaitSeconds),
            chatGpt = prefs.getString("chatgpt", d.chatGpt).orEmpty(),
            liveProvider = liveProvider,
            liveApiKey = prefs.getString("live_api_key", d.liveApiKey).orEmpty(),
            liveBaseUrl = liveBaseUrl,
            liveModel = prefs.getString("live_model", d.liveModel).orEmpty(),
            liveVoice = prefs.getString("live_voice", d.liveVoice).orEmpty(),
        )
    }

    private companion object {
        const val FIELDS = "server_fields"
        const val SESSION_VOICES = "session_voices"
        const val NO_SEARCH = "no_search"
        const val NO_AUDIO = "no_audio"
        const val SLOTS = "provider_slots"
        const val LIVE_SLOTS = "live_provider_slots"

        fun modelKey(c: AssistantConfig) = "${c.provider.name} ${c.answerModel}"
    }
}
