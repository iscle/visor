package com.macedonga.visor.domain.model.glasses

import kotlinx.serialization.Serializable

/** Where the phone was when it last had the glasses, and whether they were still with it then. */
// Saved under these names: a field renamed is a place lost.
@Serializable
data class GlassesPlace(
    val lat: Double,
    val lng: Double,
    val accuracyM: Float? = null,
    val at: Long,
    /** True when the link came up there, false when it was lost there. */
    val connected: Boolean,
)

/** Playing a sound on the glasses, so they can be found by ear. */
enum class RingPhase { IDLE, ASKING, RINGING, STOPPING, REFUSED, FAILED, UNSUPPORTED, NOT_CONNECTED, QUEUED }
