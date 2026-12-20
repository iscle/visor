package com.macedonga.visor.data.assistant.api

import com.macedonga.visor.domain.model.assistant.IconRef
import com.macedonga.visor.domain.util.LooseBoolean
import com.macedonga.visor.domain.util.LooseInt
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseObject
import com.macedonga.visor.domain.util.LooseString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer

/** A JSON-RPC message: a request has a [method] and an [id], a notification no id, a response a [result] or an [error]. */
@Serializable
internal class RpcMessage(
    // The other side's own, echoed as it came.
    val id: JsonElement? = null,
    @Serializable(LooseString::class) val method: String? = null,
    val params: JsonElement? = null,
    val result: JsonElement? = null,
    @Serializable(RpcError.Loose::class) val error: RpcError? = null,
) {
    val jsonrpc = "2.0"

    constructor(method: String, params: JsonElement? = null, id: Long? = null) : this(id?.let(::JsonPrimitive), method, params)

    /** [id] by its text, whether the other side writes it as a number or a string. */
    val idText: String? get() = (id as? JsonPrimitive)?.content

    fun isResponseTo(id: Long): Boolean = method == null && idText == id.toString()
}

@Serializable
internal class RpcError(@Serializable(LooseInt::class) val code: Int = 0, @Serializable(LooseString::class) val message: String = "") {
    /** Some servers put only the words there. */
    object Loose : JsonTransformingSerializer<RpcError>(serializer()) {
        override fun transformDeserialize(element: JsonElement) = element as? JsonObject ?: JsonObject(mapOf("message" to element))
    }
}

@Serializable
internal class CancelledParams(val requestId: Long, val reason: String)

@Serializable
internal class InitializeParams(val protocolVersion: String, val clientInfo: Client) {
    val capabilities = Empty()

    @Serializable
    class Client(val name: String, val title: String, val version: String)
}

@Serializable
internal class InitializeResult(
    @Serializable(LooseString::class) val protocolVersion: String = "",
    @Serializable(LooseString::class) val instructions: String = "",
    @Serializable(LooseServer::class) val serverInfo: Server = Server(),
) {
    @Serializable
    class Server(
        @Serializable(LooseString::class) val name: String = "",
        @Serializable(LooseString::class) val title: String = "",
        @Serializable(LooseString::class) val version: String = "",
        @Serializable(LooseString::class) val websiteUrl: String = "",
        @Serializable(LooseList::class) val icons: List<IconRef> = emptyList(),
    )

    private object LooseServer : LooseObject<Server>(Server.serializer())
}

@Serializable
internal class ListToolsParams(val cursor: String)

@Serializable
internal class ListToolsResult(
    @Serializable(LooseList::class) val tools: List<Tool> = emptyList(), @Serializable(LooseString::class) val nextCursor: String = "",
) {
    @Serializable
    class Tool(
        @Serializable(LooseString::class) val name: String = "",
        @Serializable(LooseString::class) val title: String = "",
        @Serializable(LooseString::class) val description: String = "",
        val inputSchema: JsonElement? = null,
        @Serializable(LooseAnnotations::class) val annotations: Annotations = Annotations(),
    ) {
        /** The tool's own schema; a tool without one takes an object. */
        val schema: JsonObject get() = inputSchema as? JsonObject ?: JsonObject(mapOf("type" to JsonPrimitive("object")))
    }

    @Serializable
    class Annotations(
        @Serializable(LooseString::class) val title: String = "", @Serializable(LooseBoolean::class) val readOnlyHint: Boolean = false,
    )

    private object LooseAnnotations : LooseObject<Annotations>(Annotations.serializer())
}

@Serializable
internal class CallToolParams(val name: String, val arguments: JsonObject)

@Serializable
internal class CallToolResult(
    @Serializable(LooseList::class) val content: List<Content> = emptyList(),
    @Serializable(LooseBoolean::class) val isError: Boolean = false,
    val structuredContent: JsonElement? = null,
) {
    @Serializable
    class Content(
        @Serializable(LooseString::class) val type: String = "",
        @Serializable(LooseString::class) val text: String = "",
        @Serializable(LooseString::class) val mimeType: String = "",
        @Serializable(LooseString::class) val name: String = "",
        @Serializable(LooseString::class) val uri: String = "",
        val resource: Resource? = null,
    )

    @Serializable
    class Resource(@Serializable(LooseString::class) val uri: String = "", @Serializable(LooseString::class) val text: String = "")
}
