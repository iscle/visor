package com.macedonga.visor.domain.model.settings

import kotlinx.serialization.Serializable

/** What a glasses config param does, from the notes shipped with the app. */
@Serializable
class FlagNote(val product: String, val does: String, val change: String? = null)
