@file:OptIn(KitInternal::class)

package com.macedonga.visor.domain.model.apps

import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Scope

/** A client of the kit's network door: the name the person gave it, its scopes, and the hash of its token. */
data class NetworkClient(
    val name: String,
    val scopes: Set<Scope>,
    val tokenHash: String,
    /** Where Visor posts the events of [topics], or null for a client that connects itself. */
    val webhook: String? = null,
    val topics: List<String> = emptyList(),
)
