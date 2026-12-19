package com.macedonga.visor.domain.repository.apps

import com.macedonga.visor.domain.model.apps.NetworkClient
import com.macedonga.visor.kit.protocol.Scope
import kotlinx.coroutines.flow.StateFlow

/** The clients allowed over the network. */
interface NetworkClientRepository {
    val on: StateFlow<Boolean>

    /** True when other devices on the local network reach the door too, not only this phone. */
    val lan: StateFlow<Boolean>
    val all: StateFlow<List<NetworkClient>>
    fun setOn(on: Boolean)
    fun setLan(lan: Boolean)

    /**
     * Makes a client named [name], or replaces the one of that name, and returns its token. With a [webhook], Visor
     * posts the events of [topics] there.
     */
    fun add(name: String, scopes: Set<Scope>, webhook: String?, topics: List<String>): String
    fun remove(name: String)
}
