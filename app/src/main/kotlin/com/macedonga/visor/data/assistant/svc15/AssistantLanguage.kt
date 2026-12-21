package com.macedonga.visor.data.assistant.svc15

import android.content.Context
import android.content.res.Resources
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.SpeechModels
import com.macedonga.visor.data.assistant.speechTag
import com.macedonga.visor.data.storage.Part
import java.util.Locale

/** The languages the glasses, the wearer and the phone speak, and the phone's speech model for the one heard. */
internal class AssistantLanguage(
    private val context: Context,
    private val store: DefaultAssistantConfigRepository,
    private val models: SpeechModels,
    /** The glasses' last language, kept so the speech model can be fetched at launch, before they connect. */
    val glassesLanguage: Part<String>,
    private val glassesVoice: () -> String?,
    /** The svc15 link now, if any. */
    private val link: () -> Svc15Link?,
    private val say: (String) -> Unit,
) {
    private var lastSpeech = ""

    fun spoken(l: Svc15Link): Locale =
        chosenLocale() ?: store.config.value.speechLanguage.takeIf { it.isNotEmpty() }
            ?.let(Locale::forLanguageTag) ?: l.locale

    /** The language of the confirmed glasses voice, else the glasses' from their 1026. */
    val locale: Locale get() = link()?.locale ?: chosenLocale() ?: phoneLocale

    /** The phone's own language (not Visor's), for speech before the glasses say theirs. */
    val phoneLocale: Locale
        get() = Resources.getSystem().configuration.locales[0]?.takeIf { it.language.isNotEmpty() }
            ?: Locale.US

    fun chosenLocale(): Locale? =
        glassesVoice()?.takeIf { it.startsWith("3p_") }?.removePrefix("3p_")?.substringBefore('.')
            ?.replace('_', '-')?.let(Locale::forLanguageTag)?.takeIf { it.language.isNotEmpty() }

    /** The app's language: what the phone's own words are in. */
    fun appLocale(): Locale = context.resources.configuration.locales[0]

    /** The phone's speech model for [locale], asked for once per language. */
    fun prepareSpeech(locale: Locale) {
        if (locale.speechTag() == lastSpeech) return
        lastSpeech = locale.speechTag()
        models.prepare(context, locale, say)
    }
}
