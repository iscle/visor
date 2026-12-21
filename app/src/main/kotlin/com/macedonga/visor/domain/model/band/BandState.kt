package com.macedonga.visor.domain.model.band

import com.macedonga.visor.domain.model.glasses.LinkState

/** The band as last heard from. */
data class BandState(
    val serial: String? = null,
    val link: LinkState = LinkState.DISCONNECTED,
    val battery: Int? = null,
    val charging: Boolean? = null,
    val leftHanded: Boolean? = null,
    // The band's RPC protocol, from its device info: 2 and up turn streams on by a map.
    val protocol: Int? = null,
    // A lesson has the band's gestures coming to the phone.
    val gestures: Boolean = false,
    // The firmware's version, from the band's OTA device info.
    val firmware: Long? = null,
)

/** How sharing the band goes, for the band settings. */
sealed interface ShareState {
    data object Off : ShareState

    /** Reaching the band, or the Display and the band starting their link through the phone. */
    data object Connecting : ShareState

    /** Shared, with the glasses away: the Display reaches the band once they are back. */
    data object Waiting : ShareState

    /** The Display and the band talk through the phone. */
    data object On : ShareState

    /** Sharing turned itself off, and the band went back to the Display. */
    data class Stopped(val problem: ShareFailure) : ShareState
}

enum class ShareFailure { BAND_UNREACHABLE, DISPLAY_SILENT, KEPT_DROPPING }

/** How an errand on the band ended. */
enum class BandOutcome { DONE, NO_ANSWER, NOT_CHANGED, REFUSED }

/** What a band did with a manifest: holds [Held.version], took it without saying, or has no manifest service. */
sealed interface ManifestInstall {
    data class Held(val version: Long) : ManifestInstall
    data object Unconfirmed : ManifestInstall
    data object NoService : ManifestInstall
}
