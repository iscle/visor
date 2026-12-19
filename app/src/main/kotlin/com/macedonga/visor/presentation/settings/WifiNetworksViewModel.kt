package com.macedonga.visor.presentation.settings

import android.content.Context
import android.net.wifi.WifiManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.WIFI_STATUS_OK
import com.macedonga.visor.domain.model.glasses.WIFI_STATUS_WRONG_PASSWORD
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.WifiNetworkRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the Wi-Fi networks screen shows. */
data class WifiNetworksUiState(
    val glasses: GlassesState,
    val networks: List<String>?,
    val busy: Boolean,
    val result: WifiResult?,
    val tried: Boolean,
)

@HiltViewModel
class WifiNetworksViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: GlassesRepository,
    private val wifi: WifiNetworkRepository,
) : ViewModel() {

    // Null until the glasses answer.
    private val _networks = MutableStateFlow<List<String>?>(null)
    val networks: StateFlow<List<String>?> = _networks.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _result = MutableStateFlow<WifiResult?>(null)
    val result: StateFlow<WifiResult?> = _result.asStateFlow()

    // True once a read of the list has finished, so a failed one shows only after it.
    private val _tried = MutableStateFlow(false)
    val tried: StateFlow<Boolean> = _tried.asStateFlow()

    val state: StateFlow<WifiNetworksUiState> = uiState(connection.state, networks, busy, result, tried) {
        WifiNetworksUiState(connection.state.value, networks.value, busy.value, result.value, tried.value)
    }
    /** The network the phone is on, when Android gives its name. */
    fun phoneNetwork(): String? {
        val info = context.getSystemService(WifiManager::class.java)?.connectionInfo ?: return null
        return info.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
    }

    fun refresh() = task {
        _networks.value = wifi.saved() ?: _networks.value
        _tried.value = true
    }

    /** Saves [ssid], as an open network when [passphrase] is empty; [onDone] hears the outcome on the main thread. */
    fun save(ssid: String, passphrase: String, onDone: (WifiResult) -> Unit) = task {
        val status = try {
            wifi.save(ssid, passphrase, open = passphrase.isEmpty())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val r = when (status) {
            WIFI_STATUS_OK -> WifiResult.SAVED
            WIFI_STATUS_WRONG_PASSWORD -> WifiResult.WRONG_PASSWORD
            else -> WifiResult.FAILED
        }
        if (r == WifiResult.SAVED) _result.value = r
        onDone(r)
        wifi.saved()?.let { _networks.value = it }
    }

    fun remove(ssid: String) = task {
        _result.value = if (wifi.remove(ssid) == WIFI_STATUS_OK) WifiResult.REMOVED else WifiResult.FAILED
        wifi.saved()?.let { _networks.value = it }
    }

    fun clearResult() {
        _result.value = null
    }

    private fun task(work: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _result.value = WifiResult.FAILED
            } finally {
                _busy.value = false
            }
        }
    }
}
