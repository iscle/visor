package com.macedonga.visor.domain.model.assistant

import kotlinx.serialization.Serializable

/** What stands between a server and the assistant. */
enum class McpProblem { SIGN_IN, NEEDS_KEY, REFUSED, LOCAL_NETWORK, UNREACHABLE, NOT_MCP, FAILED }

/** How the last check of a server went. [at] is when it ended, by the wall clock. */
sealed interface McpCheck {
    data object Idle : McpCheck
    data object Off : McpCheck
    data class Ready(val tools: List<McpTool>, val info: ServerInfo?, val latencyMs: Long, val at: Long) : McpCheck
    data class Problem(val kind: McpProblem, val error: String, val at: Long) : McpCheck
}

/** What a server is doing, for the settings and for the assistant. */
data class McpStatus(
    val check: McpCheck = McpCheck.Idle,
    // A check is running; [check] still says how the last one went.
    val busy: Boolean = false,
    // The server's icon, as image bytes, when one was found.
    val icon: ByteArray? = null,
) {
    val ready: McpCheck.Ready? get() = check as? McpCheck.Ready
    val isProblem: Boolean get() = check is McpCheck.Problem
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
    data class Failed(val problem: McpProblem) : Probe
}
