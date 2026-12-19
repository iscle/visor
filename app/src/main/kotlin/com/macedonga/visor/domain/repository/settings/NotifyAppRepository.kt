package com.macedonga.visor.domain.repository.settings

import kotlinx.coroutines.flow.StateFlow

/** The apps whose notifications reach the glasses. */
interface NotifyAppRepository {
    val muted: StateFlow<Set<String>>
    val seen: StateFlow<Map<String, Long>>
    fun set(pkg: String, on: Boolean)
    fun setAll(pkgs: Collection<String>, on: Boolean)
}
