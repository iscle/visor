package com.macedonga.visor.domain.model.display

import kotlinx.serialization.Serializable

/** Captions or translation, and the languages, as last chosen. */
// Saved under these names: a field renamed is a setting lost.
@Serializable
data class CaptionsChoice(val mode: CaptionsMode = CaptionsMode.CAPTIONS, val self: String = "en", val other: String = "es") {
    /** What the others speak; in captions, the wearer's own language. */
    val heard: String get() = if (mode == CaptionsMode.CAPTIONS) self else other
}

/** The pack feature a choice needs: one language for captions; for translation, theirs into the wearer's. */
fun packFeature(mode: CaptionsMode, self: String, other: String): String =
    if (mode == CaptionsMode.CAPTIONS) "live_captions_$self" else "translation_${other}_$self"
