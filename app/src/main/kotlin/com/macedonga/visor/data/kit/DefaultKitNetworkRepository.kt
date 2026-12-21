@file:OptIn(KitInternal::class)

package com.macedonga.visor.data.kit

import android.content.Context
import android.net.ConnectivityManager
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.model.apps.NetworkClient
import com.macedonga.visor.domain.repository.apps.KitNetworkRepository
import com.macedonga.visor.domain.repository.apps.NetworkClientRepository
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.kit.server.Dispatcher
import com.macedonga.visor.kit.server.JsonRpcSession
import com.macedonga.visor.kit.server.McpAdapter
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import java.net.Inet4Address
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** The network door's switches and clients. A client's token is shown once, when it is made, and kept only as a hash. */
@Singleton
class DefaultNetworkClientRepository @Inject constructor(stores: Stores) : NetworkClientRepository {
    private val saved = stores.part(Shelf.SECRETS, "kit_network", Door())
    override val on: StateFlow<Boolean> = saved.field { it.on }
    override val lan: StateFlow<Boolean> = saved.field { it.lan }
    override val all: StateFlow<List<NetworkClient>> =
        saved.field { door -> door.clients.map { it.client() } }

    override fun setOn(on: Boolean) = saved.update { it.copy(on = on) }

    override fun setLan(lan: Boolean) = saved.update { it.copy(lan = lan) }

    /**
     * Makes a client named [name], or replaces the one of that name, and returns its token. With a [webhook], Visor
     * posts the events of [topics] there.
     */
    override fun add(
        name: String,
        scopes: Set<Scope>,
        webhook: String?,
        topics: List<String>
    ): String {
        val token = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(TOKEN_BYTES).also(SecureRandom()::nextBytes))
        val client = NetworkClient(
            name,
            scopes,
            hash(token),
            webhook?.takeIf { it.isNotBlank() },
            if (webhook.isNullOrBlank()) emptyList() else topics
        )
        saved.update { door ->
            door.copy(clients = door.clients.filter { it.name != name } + Stored(
                client
            ))
        }
        return token
    }

    override fun remove(name: String) =
        saved.update { door -> door.copy(clients = door.clients.filter { it.name != name }) }

    /** Restores switches and merges [clients] by name from an encrypted backup. */
    fun restore(on: Boolean, lan: Boolean, clients: List<NetworkClient>) {
        val incoming = clients.map { it.name }.toSet()
        saved.update { door ->
            Door(
                on,
                lan,
                door.clients.filter { it.name !in incoming } + clients.map(::Stored))
        }
    }

    /** The client whose token is [token], or null. */
    fun byToken(token: String): NetworkClient? {
        val given = hash(token).toByteArray()
        return all.value.firstOrNull { MessageDigest.isEqual(it.tokenHash.toByteArray(), given) }
    }

    fun scopesOf(name: String): Set<Scope> =
        all.value.firstOrNull { it.name == name }?.scopes.orEmpty()

    private fun hash(token: String) =
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
            .joinToString("") { "%02x".format(it) }

    // A client that does not read gets in no more, and leaves the others.
    @Serializable
    private data class Door(
        val on: Boolean = false,
        val lan: Boolean = false,
        @Serializable(LooseList::class) val clients: List<Stored> = emptyList()
    )

    /** A client with its scopes by their ids. */
    @Serializable
    private class Stored(
        val name: String,
        val hash: String,
        val scopes: List<String>,
        val webhook: String? = null,
        val topics: List<String> = emptyList()
    ) {
        constructor(c: NetworkClient) : this(
            c.name,
            c.tokenHash,
            c.scopes.map { it.id },
            c.webhook,
            c.topics
        )

        fun client() =
            NetworkClient(name, scopes.mapTo(LinkedHashSet(), ::Scope), hash, webhook, topics)
    }

    private companion object {
        const val TOKEN_BYTES = 24
    }
}

/**
 * The kit's network door: JSON-RPC over a WebSocket at `/rpc`, and MCP over HTTP at `/mcp`, on [PORT]. Every request
 * carries a client's token, as `Authorization: Bearer` or, where a browser cannot set headers, on `/rpc` as the
 * WebSocket subprotocols `visor-kit, visor-token.<token>`, not in the URL, where it would end up in histories and logs.
 * `?token=` is still read for clients released before this.
 */
@Singleton
class DefaultKitNetworkRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clients: DefaultNetworkClientRepository,
    private val log: DefaultEventLogRepository,
) : KitNetworkRepository {
    private var server: EmbeddedServer<*, *>? = null

    /** Serves [dispatcher] on this phone only, or with [lan] on the local network too, until [stop]. */
    @Synchronized
    fun start(dispatcher: Dispatcher, mcp: McpAdapter, lan: Boolean) {
        stop()
        val host = if (lan) "0.0.0.0" else "127.0.0.1"
        server = embeddedServer(CIO, port = PORT, host = host) {
            install(WebSockets)
            routing {
                route("/rpc") {
                    // Turned away before the upgrade, so a client with a wrong token sees 401, not a socket that closes.
                    intercept(ApplicationCallPipeline.Plugins) {
                        if (clientOf(call) == null) {
                            call.respond(HttpStatusCode.Unauthorized)
                            finish()
                        }
                    }
                    val serve: suspend DefaultWebSocketServerSession.() -> Unit = serve@{
                        val client = clientOf(call) ?: return@serve close(
                            CloseReason(
                                CloseReason.Codes.VIOLATED_POLICY,
                                "No valid token."
                            )
                        )
                        // Messages wait in order here, so a slow reader never makes the kit think the client went away.
                        val out = Channel<String>(Channel.UNLIMITED)
                        val writer =
                            launch { for (message in out) outgoing.send(Frame.Text(message)) }
                        // Scopes go by the client's name: a token replaced or removed ends its sockets.
                        val revoked = launch {
                            clients.all.first { list -> list.none { it.tokenHash == client.tokenHash } }
                            close(
                                CloseReason(
                                    CloseReason.Codes.VIOLATED_POLICY,
                                    "The token was replaced or removed."
                                )
                            )
                        }
                        val session = JsonRpcSession(
                            dispatcher, Caller(NETWORK_UID, client.name, network = true),
                            send = { out.trySend(it).isSuccess },
                            close = { out.close() },
                        )
                        try {
                            for (frame in incoming) if (frame is Frame.Text) session.receive(frame.readText())
                        } finally {
                            revoked.cancel()
                            session.end()
                            out.close()
                            writer.join()
                        }
                    }
                    // A browser names the protocol beside its token, and closes a socket whose answer names none.
                    webSocket(protocol = SUBPROTOCOL, handler = serve)
                    webSocket(handler = serve)
                }
                post("/mcp") {
                    val client =
                        clientOf(call) ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    val answer = mcp.answer(
                        Caller(NETWORK_UID, client.name, network = true),
                        call.receiveText()
                    )
                    if (answer == null) call.respond(HttpStatusCode.Accepted) else call.respondText(
                        answer,
                        ContentType.Application.Json
                    )
                }
            }
        }.also { it.start(wait = false) }
        log.add("Kit: the network door is open on ${address(lan)}")
    }

    @Synchronized
    fun stop() {
        server?.stop(GRACE_MS, STOP_MS)
        server = null
    }

    override fun address(lan: Boolean): String {
        if (!lan) return "127.0.0.1:$PORT"
        val links = context.getSystemService(ConnectivityManager::class.java)
            ?.let { it.getLinkProperties(it.activeNetwork) }
        val ip = links?.linkAddresses?.map { it.address }
            ?.firstOrNull { it is Inet4Address }?.hostAddress ?: "0.0.0.0"
        return "$ip:$PORT"
    }

    private fun clientOf(call: ApplicationCall): NetworkClient? {
        val token = call.request.headers["Authorization"]?.removePrefix("Bearer ")?.trim()
            ?: call.request.headers.getAll(HttpHeaders.SecWebSocketProtocol).orEmpty()
                .flatMap { it.split(',') }.map { it.trim() }
                .firstOrNull { it.startsWith(TOKEN_PROTOCOL) }?.removePrefix(TOKEN_PROTOCOL)
            // The TypeScript client 0.1.0 still sends ?token=: kept so apps built on it keep working.
            ?: call.request.queryParameters["token"]
            ?: return null
        return clients.byToken(token)
    }

    companion object {
        const val PORT = 7333

        /** The subprotocol a browser asks for, and the one beside it that carries its token. */
        const val SUBPROTOCOL = "visor-kit"
        private const val TOKEN_PROTOCOL = "visor-token."

        // No Android uid stands behind a network client.
        private const val NETWORK_UID = -1
        private const val GRACE_MS = 500L
        private const val STOP_MS = 2_000L
    }
}
