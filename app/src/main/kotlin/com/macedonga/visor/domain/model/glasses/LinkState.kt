package com.macedonga.visor.domain.model.glasses

/** Where the link is. */
enum class LinkState {
    DISCONNECTED,
    CONNECTING,
    LINK_SETUP,
    TRUST,
    READY,
    LOST;

    /** The link's values in plain words, for the event log. */
    fun words(): String = when (this) {
        DISCONNECTED -> "not connected"
        CONNECTING -> "reaching the glasses"
        LINK_SETUP -> "setting up the encrypted link"
        TRUST -> "proving this phone's key"
        READY -> "ready"
        LOST -> "lost them, trying again"
    }
}
