package com.macedonga.visor.domain.repository.assistant

import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.Provider
import kotlinx.coroutines.flow.StateFlow

/** How the assistant is set up. */
interface AssistantConfigRepository {
    val config: StateFlow<AssistantConfig>

    /** Voices the glasses spoke session turns in, where the phone speaks. */
    val sessionVoices: StateFlow<Set<String>>

    /** The provider and model pairs that refused a web search, so their answers go without it. */
    val noSearch: StateFlow<Set<String>>

    /** The provider and model pairs that refused audio input, so their answers go from the transcript. */
    val noAudio: StateFlow<Set<String>>

    /**
     * Another provider, with the key and models it had last time; the ones left keep theirs for the way back. A
     * ChatGPT sign-in stays with ChatGPT.
     */
    fun switchProvider(to: Provider)

    /** Another Live AI provider (or null for the main text model), keeping each provider's key, model and voice. */
    fun switchLiveProvider(to: Provider?)
    fun update(change: (AssistantConfig) -> AssistantConfig)
}
