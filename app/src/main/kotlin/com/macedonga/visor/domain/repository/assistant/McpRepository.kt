package com.macedonga.visor.domain.repository.assistant

import com.macedonga.visor.domain.model.assistant.AuthKind
import com.macedonga.visor.domain.model.assistant.McpStatus
import com.macedonga.visor.domain.model.assistant.Probe
import com.macedonga.visor.domain.model.assistant.SignIn
import kotlinx.coroutines.flow.StateFlow

/** The MCP servers as the assistant reaches them. */
interface McpRepository {
    val status: StateFlow<Map<String, McpStatus>>
    val signIn: StateFlow<SignIn>

    /** Lists [id]'s tools again; a check already running is not doubled. */
    fun check(id: String)

    /** Tries an address before it is saved: whether it answers, and what it needs to. */
    suspend fun probe(url: String, auth: AuthKind, secret: String, header: String): Probe

    /** Signs [id] in; [signIn] carries the page to open, then how it went. Runs on even if the screen goes. */
    fun signIn(id: String)

    /** Back to no sign-in in progress, once the screen has shown how it went. */
    fun clearSignIn()

    /** Forgets the tokens; the client registration stays for the next sign-in. */
    fun signOut(id: String)
    val store: McpServerRepository
}
