package com.macedonga.visor.domain.model.display

/** Captions or translation, and the languages, as last chosen. */
data class CaptionsChoice(val mode: CaptionsMode = CaptionsMode.CAPTIONS, val self: String = "en", val other: String = "es") {
    /** What the others speak; in captions, the wearer's own language. */
    val heard: String get() = if (mode == CaptionsMode.CAPTIONS) self else other
}
