package com.macedonga.visor.presentation.language

import com.macedonga.visor.domain.model.settings.PHONE_PREFIX
import com.macedonga.visor.domain.model.settings.isPhoneVoice
import com.macedonga.visor.domain.model.settings.ownName
import java.util.Locale

/** The own name of a voice's language, for a voice outside these tables; the id when its locale has no name. */
fun voiceLanguageName(voiceId: String): String =
    Locale.forLanguageTag(voiceId.removePrefix(PHONE_PREFIX).substringBefore('.').replace('_', '-')).ownName().ifEmpty { voiceId }

fun unavailableLanguageSettings(voiceId: String?): Set<String> =
    if (isPhoneVoice(voiceId)) setOf("tts_speak_speed") else emptySet()
