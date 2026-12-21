package com.macedonga.visor.data.webapps

import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.model.settings.ConfigBusy
import com.macedonga.visor.domain.model.settings.McValue
import com.macedonga.visor.domain.repository.apps.WebAppBluetoothRepository
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.util.webOrigin
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Which web apps may scan for Bluetooth devices near the wearer. The Display's browser lets a page scan only when its
 * origin is in MobileConfig web_on_hn.webapp_ble_scan_allowed_origins (a JSON array of origins, matched exactly), so
 * the person's choice goes to the glasses as that value; the scans themselves run on the phone ([WebBleScans]).
 */
@Singleton
class DefaultWebAppBluetoothRepository @Inject constructor(
    stores: Stores,
    private val config: DefaultGlassesConfigRepository,
    private val log: DefaultEventLogRepository,
) : WebAppBluetoothRepository {
    private val saved = stores.part(Shelf.SETTINGS, "web_app_bluetooth", emptySet<String>())
    override val allowed: StateFlow<Set<String>> get() = saved.state

    override val configBusy: Flow<ConfigBusy?> = config.state.map { it.busy }.distinctUntilChanged()

    override suspend fun allow(url: String, on: Boolean): String? {
        val origin = url.webOrigin() ?: return "not a web address"
        if ((origin in saved.value) == on) return null
        val next = if (on) saved.value + origin else saved.value - origin
        if (!config.readOnce(READ_MS) {}) return "the glasses' configuration could not be read"
        if (PARAM !in config.state.value.params) return "these glasses' software does not let web apps scan"
        val why = config.send(mapOf(PARAM to McValue.Text(VisorJson.encodeToString(next.sorted()))))
        if (why == null) {
            saved.update { next }
            log.add("Web apps: Bluetooth ${if (on) "allowed for" else "taken from"} $origin")
        }
        return why
    }

    fun isAllowed(url: String): Boolean = url.webOrigin() in saved.value

    companion object {
        const val PARAM = "web_on_hn.webapp_ble_scan_allowed_origins"
        private const val READ_MS = 5 * 60_000L
    }
}
