package com.macedonga.visor.data.webapps

import android.content.Context
import com.macedonga.visor.data.log.EventLog
import com.macedonga.visor.data.media.GlassesConfig
import com.macedonga.visor.domain.model.settings.ConfigBusy
import com.macedonga.visor.domain.repository.apps.WebAppBluetoothRepository
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.util.webOriginOf
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Which web apps may scan for Bluetooth devices near the wearer. The Display's browser lets a page scan only when its
 * origin is in MobileConfig web_on_hn.webapp_ble_scan_allowed_origins (a JSON array of origins, matched exactly), so
 * the person's choice goes to the glasses as that value; the scans themselves run on the phone ([WebBleScans]).
 */
@Singleton
class WebAppBluetooth @Inject constructor(
    @ApplicationContext context: Context,
    private val config: GlassesConfig,
    private val log: EventLog,
) : WebAppBluetoothRepository {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _allowed = MutableStateFlow(prefs.getStringSet(KEY, emptySet()).orEmpty().toSet())

    override val allowed: StateFlow<Set<String>> = _allowed.asStateFlow()

    override val configBusy: Flow<ConfigBusy?> = config.state.map { it.busy }.distinctUntilChanged()

    override suspend fun allow(url: String, on: Boolean): String? {
        val origin = webOriginOf(url) ?: return "not a web address"
        if ((origin in _allowed.value) == on) return null
        val next = if (on) _allowed.value + origin else _allowed.value - origin
        if (!config.readOnce(READ_MS) {}) return "the glasses' configuration could not be read"
        if (PARAM !in config.state.value.params) return "these glasses' software does not let web apps scan"
        val why = config.send(mapOf(PARAM to VisorJson.encodeToString(next.sorted())))
        if (why == null) {
            prefs.edit().putStringSet(KEY, next).apply()
            _allowed.value = next
            log.add("Web apps: Bluetooth ${if (on) "allowed for" else "taken from"} $origin")
        }
        return why
    }

    fun isAllowed(url: String): Boolean = webOriginOf(url) in _allowed.value

    companion object {
        const val PARAM = "web_on_hn.webapp_ble_scan_allowed_origins"
        private const val PREFS = "web_apps"
        private const val KEY = "bluetooth_origins"
        private const val READ_MS = 5 * 60_000L
    }
}
