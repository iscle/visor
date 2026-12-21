package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.apps.KitGrant
import com.macedonga.visor.domain.model.apps.NetworkClient
import com.macedonga.visor.domain.repository.apps.DeveloperRepository
import com.macedonga.visor.domain.repository.apps.KitGrantRepository
import com.macedonga.visor.domain.repository.apps.KitNetworkRepository
import com.macedonga.visor.domain.repository.apps.NetworkClientRepository
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the apps screen shows. */
data class AppsUiState(
    val grants: Map<String, KitGrant>,
    val product: Int?,
)

@HiltViewModel
class AppsViewModel @Inject constructor(
    private val settings: GlassesSettingsRepository,
    private val lastSeen: LastSeenRepository,
    private val kitGrants: KitGrantRepository,
    private val networkClients: NetworkClientRepository,
    private val kitNetwork: KitNetworkRepository,
    private val developer: DeveloperRepository,
) : ViewModel(), AppsActions {
    private val grants: StateFlow<Map<String, KitGrant>> = kitGrants.all
    val networkOn: StateFlow<Boolean> = networkClients.on
    val lan: StateFlow<Boolean> = networkClients.lan
    val programs: StateFlow<List<NetworkClient>> = networkClients.all
    val developerOn: StateFlow<Boolean> = developer.on
    val tokenRequired: StateFlow<Boolean> = developer.tokenRequired
    val token: StateFlow<String> = developer.token

    val product: StateFlow<Int?> = selectedProduct(settings, lastSeen)

    val state: StateFlow<AppsUiState> = uiState(kitGrants.all, product) {
        AppsUiState(kitGrants.all.value, product.value)
    }

    override fun labelOf(app: String) = kitGrants.labelOf(app)

    override fun setScopes(app: String, scopes: Set<Scope>) = kitGrants.set(app, scopes)

    override fun setNetworkOn(on: Boolean) = networkClients.setOn(on)

    override fun address(lan: Boolean) = kitNetwork.address(lan)

    override fun setLan(lan: Boolean) = networkClients.setLan(lan)

    override fun removeProgram(name: String) = networkClients.remove(name)

    override fun addProgram(name: String, scopes: Set<Scope>, webhook: String?, topics: List<String>) = networkClients.add(name, scopes, webhook, topics)

    override fun setDeveloper(on: Boolean) = developer.set(on)

    override fun requireToken(required: Boolean) = developer.requireToken(required)

    override fun renewToken() = developer.renewToken()
}

/** What the parts of the apps screen can do. */
interface AppsActions {
    fun labelOf(app: String): String
    fun setScopes(app: String, scopes: Set<Scope>): Boolean
    fun setNetworkOn(on: Boolean)
    fun address(lan: Boolean): String
    fun setLan(lan: Boolean)
    fun removeProgram(name: String)
    fun addProgram(name: String, scopes: Set<Scope>, webhook: String?, topics: List<String>): String
    fun setDeveloper(on: Boolean)
    fun requireToken(required: Boolean)
    fun renewToken()
}
