package com.macedonga.visor.presentation.kit

import com.macedonga.visor.R
import com.macedonga.visor.kit.protocol.Scope

/** The scopes this Visor grants, in the order the screen lists them. */
val Scope.Companion.known: List<Scope> get() = KNOWN

/** The scope's name in words, or null for one this Visor does not know. */
val Scope.nameRes: Int? get() = NAMES[this]

/** What the scope lets an app do, in words. */
val Scope.textRes: Int get() = TEXTS.getValue(this)

private val KNOWN = listOf(Scope.STATE, Scope.PAIRS, Scope.INPUTS, Scope.MOTION, Scope.MICROPHONE, Scope.CAMERA, Scope.BAND, Scope.DISPLAY, Scope.VOICE, Scope.ASSISTANT, Scope.NOTIFY, Scope.SETTINGS, Scope.CONVERSATIONS, Scope.RAW)

private val NAMES = mapOf(
    Scope.STATE to R.string.kit_scope_name_state,
    Scope.PAIRS to R.string.kit_scope_name_pairs,
    Scope.INPUTS to R.string.kit_scope_name_inputs,
    Scope.MOTION to R.string.kit_scope_name_motion,
    Scope.MICROPHONE to R.string.kit_scope_name_microphone,
    Scope.CAMERA to R.string.kit_scope_name_camera,
    Scope.BAND to R.string.kit_scope_name_band,
    Scope.DISPLAY to R.string.kit_scope_name_display,
    Scope.VOICE to R.string.kit_scope_name_voice,
    Scope.ASSISTANT to R.string.kit_scope_name_assistant,
    Scope.NOTIFY to R.string.kit_scope_name_notify,
    Scope.SETTINGS to R.string.kit_scope_name_settings,
    Scope.CONVERSATIONS to R.string.kit_scope_name_conversations,
    Scope.RAW to R.string.kit_scope_name_raw,
)

private val TEXTS = mapOf(
    Scope.STATE to R.string.kit_scope_state,
    Scope.PAIRS to R.string.kit_scope_pairs,
    Scope.INPUTS to R.string.kit_scope_inputs,
    Scope.MOTION to R.string.kit_scope_motion,
    Scope.MICROPHONE to R.string.kit_scope_microphone,
    Scope.CAMERA to R.string.kit_scope_camera,
    Scope.BAND to R.string.kit_scope_band,
    Scope.DISPLAY to R.string.kit_scope_display,
    Scope.VOICE to R.string.kit_scope_voice,
    Scope.ASSISTANT to R.string.kit_scope_assistant,
    Scope.NOTIFY to R.string.kit_scope_notify,
    Scope.SETTINGS to R.string.kit_scope_settings,
    Scope.CONVERSATIONS to R.string.kit_scope_conversations,
    Scope.RAW to R.string.kit_scope_raw,
)
