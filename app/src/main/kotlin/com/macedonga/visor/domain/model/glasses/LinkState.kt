package com.macedonga.visor.domain.model.glasses

/** Where the link is. */
enum class LinkState {
    DISCONNECTED,
    CONNECTING,
    LINK_SETUP,
    TRUST,
    READY,
    LOST,
}
