package com.macedonga.visor.domain.model.assistant

import java.util.UUID
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

/** How Visor proves itself to a server. */
enum class AuthKind { NONE, TOKEN, HEADER, OAUTH }

/** How the messages travel: Streamable HTTP, or the older HTTP with Server-Sent Events. Learned at the first connection. */
enum class Transport { AUTO, STREAMABLE, SSE }

/**
 * An OAuth client and what it holds: the server's endpoints, the client this app registered (or was given), and the
 * tokens. Tokens are refreshed in place.
 */
@Serializable
data class OAuthGrant(
    val issuer: String = "",
    val authorizationEndpoint: String = "",
    val tokenEndpoint: String = "",
    val registrationEndpoint: String = "",
    val clientId: String = "",
    val clientSecret: String = "",
    // none, client_secret_basic or client_secret_post.
    val tokenAuth: String = "none",
    val redirectUri: String = "",
    val scope: String = "",
    val resource: String = "",
    // Typed in by the person, because the server registers no clients by itself.
    val manualClient: Boolean = false,
    val accessToken: String = "",
    val refreshToken: String = "",
    // Epoch milliseconds; 0 when the server did not say.
    val expiresAt: Long = 0,
    // How long the server gave the token, so a short-lived one is not refreshed at every request.
    val lifeMs: Long = 0,
) {
    val signedIn: Boolean get() = accessToken.isNotEmpty()
}

/** A Model Context Protocol server whose tools the assistant can use. Stored and backed up by these names. */
@Serializable
data class McpServer(
    // A stored server without one is damaged.
    @Required val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val url: String,
    val enabled: Boolean = true,
    val auth: AuthKind = AuthKind.NONE,
    // The token for TOKEN, the header's value for HEADER.
    val secret: String = "",
    // The header's name for HEADER.
    val header: String = "",
    // Tools the person turned off, by name.
    val off: Set<String> = emptySet(),
    val transport: Transport = Transport.AUTO,
    // A client ID typed in by the person, used instead of registering Visor.
    val clientId: String = "",
    val clientSecret: String = "",
    // Where the typed-in client sends the browser back: the app, or a loopback address.
    val redirect: String = "",
    val oauth: OAuthGrant? = null,
) {
    /** What a connection depends on: when it changes, an open session is let go. Tokens refresh without counting. */
    val connectionKey: String get() = listOf(url, auth, secret, header, oauth?.clientId, oauth?.signedIn).joinToString("|")

    // Where a sign-in sends the browser back.
    companion object {
        /** The app's own redirect, a private-use scheme (RFC 8252). */
        const val REDIRECT = "com.macedonga.visor:/oauth"

        /** For servers that only take loopback redirects; the port is fixed so a client registered by hand keeps working. */
        const val LOOPBACK_PORT = 47219
        const val LOOPBACK_REDIRECT = "http://127.0.0.1:$LOOPBACK_PORT/callback"
    }
}
