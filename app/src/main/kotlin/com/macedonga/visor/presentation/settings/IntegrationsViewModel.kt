package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.assistant.AuthKind
import com.macedonga.visor.domain.model.assistant.McpServer
import com.macedonga.visor.domain.model.assistant.McpStatus
import com.macedonga.visor.domain.model.assistant.SignIn
import com.macedonga.visor.domain.repository.assistant.McpRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the integrations screen and each integration's screen show. */
data class IntegrationsUiState(
    val servers: List<McpServer>,
    val statuses: Map<String, McpStatus>,
    val signIn: SignIn,
)

@HiltViewModel
class IntegrationsViewModel @Inject constructor(private val hub: McpRepository) : ViewModel() {
    val state: StateFlow<IntegrationsUiState> = uiState(hub.store.servers, hub.status, hub.signIn) {
        IntegrationsUiState(hub.store.servers.value, hub.status.value, hub.signIn.value)
    }

    fun check(id: String) = hub.check(id)

    fun add(server: McpServer) = hub.store.add(server)

    suspend fun probe(url: String, auth: AuthKind, secret: String, header: String) = hub.probe(url, auth, secret, header)

    fun update(id: String, change: (McpServer) -> McpServer) = hub.store.update(id, change)

    fun signIn(id: String) = hub.signIn(id)

    fun clearSignIn() = hub.clearSignIn()

    fun signOut(id: String) = hub.signOut(id)

    fun remove(id: String) = hub.store.remove(id)
}
