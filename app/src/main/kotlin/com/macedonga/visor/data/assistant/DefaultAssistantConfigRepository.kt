package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.repository.assistant.AssistantConfigRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

@Singleton
class DefaultAssistantConfigRepository @Inject constructor(stores: Stores) : AssistantConfigRepository {
    private val saved = stores.part(Shelf.SECRETS, "assistant", Saved())
    override val config: StateFlow<AssistantConfig> = saved.field { it.config }
    override val sessionVoices: StateFlow<Set<String>> = saved.field { it.sessionVoices }

    init {
        // A known service's address typed in by hand is that service's preset.
        val c = config.value
        val provider = if (c.provider == Provider.OPENAI_COMPATIBLE) Provider.at(c.baseUrl) ?: c.provider else c.provider
        val live = if (c.liveProvider == Provider.OPENAI_COMPATIBLE) Provider.at(c.liveBaseUrl)?.takeIf { it.live } ?: c.liveProvider else c.liveProvider?.takeIf { it.live }
        if (provider != c.provider || live != c.liveProvider) saved.update { it.copy(config = it.config.copy(provider = provider, liveProvider = live)) }
    }

    fun markSessionVoice(voice: String) = saved.update { it.copy(sessionVoices = it.sessionVoices + voice) }

    /** A plain turn in [voice]: the glasses speak it again, as after Visor turned their session path off. */
    fun forgetSessionVoice(voice: String) = saved.update { it.copy(sessionVoices = it.sessionVoices - voice) }

    /** The [Fields] found for an address and model, kept until either changes. */
    fun fields(key: String): Fields? = saved.value.fields[key]

    fun keep(key: String, fields: Fields) = saved.update { it.copy(fields = it.fields + (key to fields)) }

    override val noSearch: StateFlow<Set<String>> = saved.field { it.noSearch }
    fun cannotSearch(c: AssistantConfig): Boolean = modelKey(c) in noSearch.value
    fun markCannotSearch(c: AssistantConfig) = saved.update { it.copy(noSearch = it.noSearch + modelKey(c)) }

    override val noAudio: StateFlow<Set<String>> = saved.field { it.noAudio }
    fun cannotHear(c: AssistantConfig): Boolean = modelKey(c) in noAudio.value
    fun markCannotHear(c: AssistantConfig) = saved.update { it.copy(noAudio = it.noAudio + modelKey(c)) }

    override fun switchProvider(to: Provider) = saved.update { s ->
        val c = s.config
        if (c.provider == to) return@update s
        val slot = s.slots[to.name]
        // If Live AI was sharing the old provider's key, keep that key on Live AI now that the main provider moved.
        val carriedLiveKey = if (c.liveProvider == c.provider && c.liveApiKey.isBlank()) c.apiKey else c.liveApiKey
        val carriedLiveUrl = if (c.liveProvider == Provider.OPENAI_COMPATIBLE && c.provider == Provider.OPENAI_COMPATIBLE) c.baseUrl else c.liveBaseUrl
        s.copy(slots = slotsWithActive(s)).with(
            c.copy(
                provider = to,
                apiKey = slot?.key.orEmpty(),
                model = slot?.model.orEmpty(),
                linesModel = slot?.lines.orEmpty(),
                liveApiKey = carriedLiveKey,
                liveBaseUrl = carriedLiveUrl,
            ),
        )
    }

    override fun switchLiveProvider(to: Provider?) = saved.update { s ->
        val c = s.config
        if (c.liveProvider == to) return@update s
        val kept = s.copy(liveSlots = liveSlotsWithActive(s))
        if (to == null) return@update kept.with(c.copy(liveProvider = null))
        val slot = kept.liveSlots[to.name]
        kept.with(
            c.copy(
                liveProvider = to,
                liveApiKey = slot?.key.orEmpty().ifBlank { s.slots[to.name]?.key.orEmpty() },
                liveModel = slot?.model.orEmpty(),
                liveVoice = slot?.voice.orEmpty(),
                liveBaseUrl = if (to == Provider.OPENAI_COMPATIBLE) slot?.url?.takeIf { it.isNotBlank() } ?: c.liveBaseUrl else c.liveBaseUrl,
            ),
        )
    }

    /** Every provider's saved key and models by its name, including the active one, for an encrypted backup. */
    fun exportSlots(): Map<String, ProviderSlot> = slotsWithActive(saved.value)

    private fun slotsWithActive(s: Saved) = s.config.let { c -> s.slots + (c.provider.name to ProviderSlot(c.apiKey, c.model, c.linesModel)) }

    /** Merges saved provider slots from an encrypted backup. */
    fun importSlots(incoming: Map<String, ProviderSlot>) =
        saved.update { s -> s.copy(slots = s.slots + incoming.filterKeys { name -> Provider.entries.any { it.name == name } }) }

    /** Every Live AI provider's saved key, model, voice and URL by its name, including the active one, for an encrypted backup. */
    fun exportLiveSlots(): Map<String, LiveSlot> = liveSlotsWithActive(saved.value)

    private fun liveSlotsWithActive(s: Saved): Map<String, LiveSlot> {
        val c = s.config
        val active = c.liveProvider ?: return s.liveSlots
        return s.liveSlots + (active.name to LiveSlot(c.effectiveLiveKey, c.liveModel, c.liveVoice, c.effectiveLiveApi))
    }

    /** Merges saved Live AI provider slots from an encrypted backup. */
    fun importLiveSlots(incoming: Map<String, LiveSlot>) =
        saved.update { s -> s.copy(liveSlots = s.liveSlots + incoming.filterKeys { name -> Provider.entries.any { it.name == name && it.live } }) }

    override fun update(change: (AssistantConfig) -> AssistantConfig) = saved.update { it.with(change(it.config)) }

    /** The [config], each provider's slot while another is chosen, and what was learnt about servers, models and voices. */
    @Serializable
    private data class Saved(
        val config: AssistantConfig = AssistantConfig(),
        val slots: Map<String, ProviderSlot> = emptyMap(),
        val liveSlots: Map<String, LiveSlot> = emptyMap(),
        val fields: Map<String, Fields> = emptyMap(),
        val sessionVoices: Set<String> = emptySet(),
        val noSearch: Set<String> = emptySet(),
        val noAudio: Set<String> = emptySet(),
    ) {
        fun with(next: AssistantConfig) = copy(
            config = next,
            // What a server took holds for the address and models it was found with.
            fields = if (next.provider == config.provider && next.baseUrl == config.baseUrl && next.model == config.model && next.linesModel == config.linesModel) fields else emptyMap(),
            // Turned on again, search and audio are tried again with every model.
            noSearch = if (next.webSearch && !config.webSearch) emptySet() else noSearch,
            noAudio = if (next.audioInput && !config.audioInput) emptySet() else noAudio,
        )
    }

    private companion object {
        fun modelKey(c: AssistantConfig) = "${c.provider.name} ${c.answerModel}"
    }
}

/** What is kept of a provider while another is chosen. Backups hold these names. */
@Serializable
data class ProviderSlot(val key: String = "", val model: String = "", val lines: String = "")

/** The same for Live AI. */
@Serializable
data class LiveSlot(val key: String = "", val model: String = "", val voice: String = "", val url: String = "")
