package com.macedonga.visor.domain.model.assistant

import kotlinx.serialization.Serializable

/** What a server is doing, for the settings and for the assistant. */
data class McpStatus(
    val phase: Phase = Phase.IDLE,
    val tools: List<McpTool> = emptyList(),
    val info: ServerInfo? = null,
    val error: String = "",
    val checkedAt: Long = 0,
    val latencyMs: Long = 0,
    // A check is running; the rest still says how the last one went.
    val busy: Boolean = false,
    // The server's icon, as image bytes, when one was found.
    val icon: ByteArray? = null,
) {
    enum class Phase { IDLE, OFF, READY, SIGN_IN, NEEDS_KEY, REFUSED, LOCAL_NETWORK, UNREACHABLE, NOT_MCP, FAILED }

    val isProblem: Boolean get() = phase != Phase.READY && phase != Phase.IDLE && phase != Phase.OFF
}

/** Something the assistant did through a tool, for the diary. [kind] and [subject] name Visor's own tools for the app to word; empty for a server's. */
@Serializable
data class ToolAction(val server: String = "", val what: String = "", val ok: Boolean = true, val kind: ActionKind = ActionKind.Server, val subject: String = "")

/** A sign-in in progress. */
sealed interface SignIn {
    val id: String

    data object Idle : SignIn {
        override val id = ""
    }

    data class Preparing(override val id: String) : SignIn
    data class InBrowser(override val id: String, val url: String) : SignIn
    data class Finishing(override val id: String) : SignIn
    data class Done(override val id: String) : SignIn

    // needsClient: the server registers no apps by itself, so a client ID has to be typed in.
    data class Failed(override val id: String, val why: String, val needsClient: Boolean = false) : SignIn
}

/** What trying an address found, before it is saved. */
sealed interface Probe {
    data object Works : Probe
    data object SignIn : Probe
    data object NeedsKey : Probe
    data class Failed(val phase: McpStatus.Phase) : Probe
}
