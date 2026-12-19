package com.macedonga.visor.domain.model.apps

import com.macedonga.visor.kit.protocol.Scope

/** What the person let one app do, and the certificate the app was signed with then. */
data class KitGrant(val certificate: String, val scopes: Set<Scope>)
