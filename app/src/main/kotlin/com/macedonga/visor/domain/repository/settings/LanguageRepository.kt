package com.macedonga.visor.domain.repository.settings

import com.macedonga.visor.domain.model.settings.GlassesLanguage
import com.macedonga.visor.domain.model.settings.GlassesVoice
import com.macedonga.visor.domain.model.settings.LanguageWork
import com.macedonga.visor.domain.model.settings.PackOffer
import kotlinx.coroutines.flow.StateFlow

/** The languages on the glasses. */
interface LanguageRepository {
    val work: StateFlow<LanguageWork>
    val installed: StateFlow<Set<String>>
    val offers: StateFlow<Map<String, PackOffer>>
    val offersProblem: StateFlow<String>

    /** Ask Meta for every language's pack, for the sizes. */
    fun refreshOffers()
    fun install(language: GlassesLanguage)
    fun cancel()
    fun dismiss()

    /** Switch to [voice]; a phone language is checked on the phone first, then confirmed by the glasses. */
    fun use(voice: GlassesVoice)
}
