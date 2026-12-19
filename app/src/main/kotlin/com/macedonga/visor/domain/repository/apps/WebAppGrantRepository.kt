package com.macedonga.visor.domain.repository.apps

import com.macedonga.visor.kit.protocol.Scope
import kotlinx.coroutines.flow.StateFlow

/** What each web app's origin may do through the VDK. */
interface WebAppGrantRepository {
    /** The scopes each web app's origin holds. */
    val grants: StateFlow<Map<String, Set<Scope>>>
    fun setScopes(origin: String, scopes: Set<Scope>)
}
