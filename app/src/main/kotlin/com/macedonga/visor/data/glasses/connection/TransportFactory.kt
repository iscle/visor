package com.macedonga.visor.data.glasses.connection

import com.macedonga.visor.data.glasses.transport.Transport
import com.macedonga.visor.domain.model.glasses.GlassesLink

/** Builds the byte pipe for a link. */
fun interface TransportFactory {

    fun create(link: GlassesLink): Transport
}
