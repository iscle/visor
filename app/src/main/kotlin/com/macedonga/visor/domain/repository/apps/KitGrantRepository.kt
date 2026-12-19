package com.macedonga.visor.domain.repository.apps

import com.macedonga.visor.domain.model.apps.KitGrant
import com.macedonga.visor.kit.protocol.Scope
import kotlinx.coroutines.flow.StateFlow

/** What each app may do through the VDK. */
interface KitGrantRepository {
    val all: StateFlow<Map<String, KitGrant>>

    /** Sets the scopes of [app]. False when it gets scopes but Visor cannot see it; taking all of them always works. */
    fun set(app: String, scopes: Set<Scope>): Boolean

    /** The app's name, as the launcher shows it. */
    fun labelOf(app: String): String
}
