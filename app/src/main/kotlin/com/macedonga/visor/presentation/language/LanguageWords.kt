package com.macedonga.visor.presentation.language

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.settings.GlassesVoice
import com.macedonga.visor.domain.model.settings.PHONE_PREFIX
import com.macedonga.visor.domain.model.settings.isPhoneVoice
import com.macedonga.visor.domain.model.settings.ownName
import java.util.Locale

/** The own name of a voice's language, for a voice outside these tables; the id when its locale has no name. */
fun String.voiceLanguageName(): String =
    Locale.forLanguageTag(this.removePrefix(PHONE_PREFIX).substringBefore('.').replace('_', '-')).ownName().ifEmpty { this@voiceLanguageName }

fun String?.unavailableLanguageSettings(): Set<String> =
    if (this.isPhoneVoice()) setOf("tts_speak_speed") else emptySet()

@Composable
fun GlassesVoice.tone(): String = stringResource(toneId)

@Composable
fun GlassesVoice.label(): String = name?.let { if (ai) stringResource(R.string.voice_ai_named, it) else it } ?: tone()
