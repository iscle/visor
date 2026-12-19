package com.macedonga.visor.domain.model.assistant

import com.macedonga.visor.domain.util.strings
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Where a sign-in sends the browser back. */
object OAuthRedirects {
    /** The app's own redirect, a private-use scheme (RFC 8252). */
    const val APP = "com.macedonga.visor:/oauth"

    /** For servers that only take loopback redirects; the port is fixed so a client registered by hand keeps working. */
    const val LOOPBACK_PORT = 47219
    const val LOOPBACK = "http://127.0.0.1:$LOOPBACK_PORT/callback"
}

/** How Visor proves itself to a server. */
enum class AuthKind { NONE, TOKEN, HEADER, OAUTH }

/** How the messages travel: Streamable HTTP, or the older HTTP with Server-Sent Events. Learned at the first connection. */
enum class Transport { AUTO, STREAMABLE, SSE }

/**
 * An OAuth client and what it holds: the server's endpoints, the client this app registered (or was given), and the
 * tokens. Tokens are refreshed in place.
 */
data class OAuthGrant(
    val issuer: String,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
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

    fun toJson(): JSONObject = JSONObject()
        .put("issuer", issuer).put("authorizationEndpoint", authorizationEndpoint).put("tokenEndpoint", tokenEndpoint)
        .put("registrationEndpoint", registrationEndpoint).put("clientId", clientId).put("clientSecret", clientSecret)
        .put("tokenAuth", tokenAuth).put("redirectUri", redirectUri).put("scope", scope).put("resource", resource)
        .put("manualClient", manualClient).put("accessToken", accessToken).put("refreshToken", refreshToken).put("expiresAt", expiresAt).put("lifeMs", lifeMs)

    companion object {
        fun from(o: JSONObject) = OAuthGrant(
            issuer = o.optString("issuer"), authorizationEndpoint = o.optString("authorizationEndpoint"),
            tokenEndpoint = o.optString("tokenEndpoint"), registrationEndpoint = o.optString("registrationEndpoint"),
            clientId = o.optString("clientId"), clientSecret = o.optString("clientSecret"), tokenAuth = o.optString("tokenAuth", "none"),
            redirectUri = o.optString("redirectUri"), scope = o.optString("scope"), resource = o.optString("resource"),
            manualClient = o.optBoolean("manualClient"), accessToken = o.optString("accessToken"),
            refreshToken = o.optString("refreshToken"), expiresAt = o.optLong("expiresAt"), lifeMs = o.optLong("lifeMs"),
        )
    }
}

/** A Model Context Protocol server whose tools the assistant can use. */
data class McpServer(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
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

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("url", url).put("enabled", enabled).put("auth", auth.name)
        .put("secret", secret).put("header", header).put("off", JSONArray(off.sorted())).put("transport", transport.name)
        .put("clientId", clientId).put("clientSecret", clientSecret).put("redirect", redirect)
        .apply { oauth?.let { put("oauth", it.toJson()) } }

    companion object {
        fun from(o: JSONObject) = McpServer(
            id = o.getString("id"), name = o.optString("name"), url = o.getString("url"), enabled = o.optBoolean("enabled", true),
            auth = runCatching { AuthKind.valueOf(o.optString("auth")) }.getOrDefault(AuthKind.NONE),
            secret = o.optString("secret"), header = o.optString("header"),
            off = o.optJSONArray("off")?.strings()?.toSet().orEmpty(),
            transport = runCatching { Transport.valueOf(o.optString("transport")) }.getOrDefault(Transport.AUTO),
            clientId = o.optString("clientId"), clientSecret = o.optString("clientSecret"), redirect = o.optString("redirect"),
            oauth = o.optJSONObject("oauth")?.let(OAuthGrant::from),
        )
    }
}
