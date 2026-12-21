package com.macedonga.visor.domain.model.settings

/** A change to the glasses' configuration: sent, or why not. */
sealed interface ConfigWrite {
    data object Sent : ConfigWrite
    data class Failed(val why: String) : ConfigWrite
}
