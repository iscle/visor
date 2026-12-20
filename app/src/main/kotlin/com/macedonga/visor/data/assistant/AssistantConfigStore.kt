package com.macedonga.visor.data.assistant

import android.content.Context
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.TtsPath
import com.macedonga.visor.domain.repository.assistant.AssistantConfigRepository
import com.macedonga.visor.domain.util.LooseMap
import com.macedonga.visor.domain.util.VisorJson
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer

@Singleton
class AssistantConfigStore @Inject constructor(@ApplicationContext context: Context) : AssistantConfigRepository {

    private val prefs = context.getSharedPreferences("assistant", Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(load())
    override val config: StateFlow<AssistantConfig> = _config.asStateFlow()

    private val _sessionVoices = MutableStateFlow(prefs.getStringSet(SESSION_VOICES, null).orEmpty().toSet())
    override val sessionVoices: StateFlow<Set<String>> = _sessionVoices.asStateFlow()

    fun markSessionVoice(voice: String) = setSessionVoices { it + voice }

    /** A plain turn in [voice]: the glasses speak it again, as after Visor turned their session path off. */
    fun forgetSessionVoice(voice: String) = setSessionVoices { it - voice }

    private fun setSessionVoices(change: (Set<String>) -> Set<String>) {
        _sessionVoices.update(change)
        prefs.edit().putStringSet(SESSION_VOICES, _sessionVoices.value).apply()
    }

    /** The [Fields] found for an address and model, kept until either changes. */
    fun fields(key: String): Fields? = runCatching {
        VisorJson.decodeFromString<Map<String, Fields>>(prefs.getString(FIELDS, null) ?: return null)[key]
    }.getOrNull()

    fun keep(key: String, fields: Fields) {
        prefs.edit().putString(FIELDS, VisorJson.encodeToString(kept<Fields>(FIELDS) + (key to fields))).apply()
    }

    private val _noSearch = MutableStateFlow(prefs.getStringSet(NO_SEARCH, null).orEmpty().toSet())
    override val noSearch: StateFlow<Set<String>> = _noSearch.asStateFlow()

    fun cannotSearch(c: AssistantConfig): Boolean = modelKey(c) in _noSearch.value

    fun markCannotSearch(c: AssistantConfig) = setNoSearch(_noSearch.value + modelKey(c))

    private fun setNoSearch(keys: Set<String>) {
        _noSearch.value = keys
        prefs.edit().putStringSet(NO_SEARCH, keys).apply()
    }

    private val _noAudio = MutableStateFlow(prefs.getStringSet(NO_AUDIO, null).orEmpty().toSet())
    override val noAudio: StateFlow<Set<String>> = _noAudio.asStateFlow()

    fun cannotHear(c: AssistantConfig): Boolean = modelKey(c) in _noAudio.value

    fun markCannotHear(c: AssistantConfig) = setNoAudio(_noAudio.value + modelKey(c))

    private fun setNoAudio(keys: Set<String>) {
        _noAudio.value = keys
        prefs.edit().putStringSet(NO_AUDIO, keys).apply()
    }

    override fun switchProvider(to: Provider) {
        val c = _config.value
        if (c.provider == to) return
        val slots = exportSlots()
        prefs.edit().putString(SLOTS, VisorJson.encodeToString(slots)).apply()
        val slot = slots[to.name]
        // If Live AI was sharing the old provider's key, keep that key on Live AI now that the main provider moved.
        val carriedLiveKey = if (c.liveProvider == c.provider && c.liveApiKey.isBlank()) c.apiKey else c.liveApiKey
        val carriedLiveUrl = if (c.liveProvider == Provider.OPENAI_COMPATIBLE && c.provider == Provider.OPENAI_COMPATIBLE) c.baseUrl else c.liveBaseUrl
        update {
            it.copy(
                provider = to,
                apiKey = slot?.key.orEmpty(),
                model = slot?.model.orEmpty(),
                linesModel = slot?.lines.orEmpty(),
                liveApiKey = carriedLiveKey,
                liveBaseUrl = carriedLiveUrl,
            )
        }
    }

    override fun switchLiveProvider(to: Provider?) {
        val c = _config.value
        if (c.liveProvider == to) return
        val liveSlots = exportLiveSlots()
        if (c.liveProvider != null) prefs.edit().putString(LIVE_SLOTS, VisorJson.encodeToString(liveSlots)).apply()
        if (to == null) {
            update { it.copy(liveProvider = null) }
            return
        }
        val slot = liveSlots[to.name]
        val key = slot?.key.orEmpty().ifBlank { kept<ProviderSlot>(SLOTS)[to.name]?.key.orEmpty() }
        update {
            it.copy(
                liveProvider = to,
                liveApiKey = key,
                liveModel = slot?.model.orEmpty(),
                liveVoice = slot?.voice.orEmpty(),
                liveBaseUrl = if (to == Provider.OPENAI_COMPATIBLE) slot?.url?.takeIf { u -> u.isNotBlank() } ?: it.liveBaseUrl else it.liveBaseUrl,
            )
        }
    }

    private inline fun <reified T> kept(key: String): Map<String, T> =
        runCatching { VisorJson.decodeFromString(LooseMap(serializer(), serializer<T>()), prefs.getString(key, null) ?: "{}") }.getOrDefault(emptyMap())

    /** Every provider's saved key and models by its name, including the active one, for an encrypted backup. */
    fun exportSlots(): Map<String, ProviderSlot> {
        val c = _config.value
        return kept<ProviderSlot>(SLOTS) + (c.provider.name to ProviderSlot(c.apiKey, c.model, c.linesModel))
    }

    /** Merges saved provider slots from an encrypted backup. */
    fun importSlots(incoming: Map<String, ProviderSlot>) {
        val known = incoming.filterKeys { name -> Provider.entries.any { it.name == name } }
        prefs.edit().putString(SLOTS, VisorJson.encodeToString(kept<ProviderSlot>(SLOTS) + known)).apply()
    }

    /** Every Live AI provider's saved key, model, voice and URL by its name, including the active one, for an encrypted backup. */
    fun exportLiveSlots(): Map<String, LiveSlot> {
        val c = _config.value
        val active = c.liveProvider?.let { mapOf(it.name to LiveSlot(c.effectiveLiveKey, c.liveModel, c.liveVoice, c.effectiveLiveApi)) }
        return kept<LiveSlot>(LIVE_SLOTS) + active.orEmpty()
    }

    /** Merges saved Live AI provider slots from an encrypted backup. */
    fun importLiveSlots(incoming: Map<String, LiveSlot>) {
        val known = incoming.filterKeys { name -> Provider.entries.any { it.name == name && it.live } }
        prefs.edit().putString(LIVE_SLOTS, VisorJson.encodeToString(kept<LiveSlot>(LIVE_SLOTS) + known)).apply()
    }

    override fun update(change: (AssistantConfig) -> AssistantConfig) {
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

/** What is kept of a provider while another is chosen. Backups hold these names. */
@Serializable
data class ProviderSlot(val key: String = "", val model: String = "", val lines: String = "")

/** The same for Live AI. */
@Serializable
data class LiveSlot(val key: String = "", val model: String = "", val voice: String = "", val url: String = "")
