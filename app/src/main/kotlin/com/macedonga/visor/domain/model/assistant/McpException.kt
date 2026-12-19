package com.macedonga.visor.domain.model.assistant

import java.io.IOException

/** Why a server could not be used, sorted by what the person can do about it. */
class McpException(
    val kind: Kind,
    message: String,
    // WWW-Authenticate, for UNAUTHORIZED.
    val challenge: String? = null,
    cause: Throwable? = null,
) : IOException(message, cause) {
    enum class Kind {
        // No connection: off the network it lives on, a wrong address, or down.
        UNREACHABLE,
        // Android refused the local network to this app.
        LOCAL_NETWORK,
        UNAUTHORIZED,
        FORBIDDEN,
        // Something answered, but not as an MCP endpoint.
        NOT_MCP,
        // The server forgot the session: initialize again.
        SESSION_GONE,
        TIMEOUT,
        PROTOCOL,
        // The server answered the request with a JSON-RPC error.
        ERROR,
    }
}
