package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.WifiAnswer
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.WifiNetworkRepository
import com.macedonga.visor.domain.repository.settings.ThisPhoneRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the Wi-Fi networks screen shows. */
data class WifiNetworksUiState(
    val glasses: GlassesState,
    val list: WifiList,
    val busy: Boolean,
    val result: WifiResult?,
    /** The add sheet and why its last save failed. Kept here, so a rotation mid-save loses neither. */
    val sheet: WifiSheet = WifiSheet.Closed,
)

/** The networks the glasses keep, as far as the phone knows them. */
sealed interface WifiList {
    /** Not read yet. */
    data object Unread : WifiList

    /** Read, without an answer, and never known before. */
    data object Failed : WifiList

    data class Loaded(val networks: List<String>) : WifiList
}

/** The add sheet. */
sealed interface WifiSheet {
    data object Closed : WifiSheet

    /** Open, with why its last save failed, if it did. */
    data class Open(val failure: AddFailure? = null) : WifiSheet
}

enum class AddFailure { WRONG_PASSWORD, FAILED }

/** A save or remove, said once on the page. */
enum class WifiResult { SAVED, REMOVED, FAILED }

@HiltViewModel
class WifiNetworksViewModel @Inject constructor(
    private val phone: ThisPhoneRepository,
    private val connection: GlassesRepository,
    private val wifi: WifiNetworkRepository,
) : ViewModel() {

    private val _list = MutableStateFlow<WifiList>(WifiList.Unread)
    private val list: StateFlow<WifiList> = _list.asStateFlow()

    private val _busy = MutableStateFlow(false)
    private val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _result = MutableStateFlow<WifiResult?>(null)
    private val result: StateFlow<WifiResult?> = _result.asStateFlow()

    private val _sheet = MutableStateFlow<WifiSheet>(WifiSheet.Closed)

    val state: StateFlow<WifiNetworksUiState> = uiState(connection.state, list, busy, result, _sheet) {
        WifiNetworksUiState(connection.state.value, list.value, busy.value, result.value, _sheet.value)
    }

    fun startAdding() {
        _sheet.value = WifiSheet.Open()
    }

    fun stopAdding() {
        _sheet.value = WifiSheet.Closed
    }

    /** The person changed what they typed: the last failure no longer applies. */
    fun clearAddFailure() = failed(null)

    // Said only to a sheet still open.
    private fun failed(why: AddFailure?) = _sheet.update { if (it is WifiSheet.Open) WifiSheet.Open(why) else it }

    /** The network the phone is on, when Android gives its name. */
    fun phoneNetwork(): String? = phone.wifiSsid()

    fun refresh() = task {
        // A list once known stays shown when a later read gets no answer.
        val read = wifi.saved()
        _list.update { known -> if (read != null) WifiList.Loaded(read) else known as? WifiList.Loaded ?: WifiList.Failed }
    }

    /** Saves [ssid], as an open network when [passphrase] is empty; saved, the add sheet closes, else it says why. */
    fun save(ssid: String, passphrase: String) = task {
        val answer = try {
            wifi.save(ssid, passphrase, open = passphrase.isEmpty())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            WifiAnswer.NoAnswer
        }
        when (answer) {
            WifiAnswer.Ok -> {
                _result.value = WifiResult.SAVED
                _sheet.value = WifiSheet.Closed
            }
            WifiAnswer.WrongPassword -> failed(AddFailure.WRONG_PASSWORD)
            is WifiAnswer.Refused, WifiAnswer.NoAnswer -> failed(AddFailure.FAILED)
        }
        wifi.saved()?.let { _list.value = WifiList.Loaded(it) }
    }

    fun remove(ssid: String) = task {
        _result.value = when (wifi.remove(ssid)) {
            WifiAnswer.Ok -> WifiResult.REMOVED
            WifiAnswer.WrongPassword, is WifiAnswer.Refused, WifiAnswer.NoAnswer -> WifiResult.FAILED
        }
        wifi.saved()?.let { _list.value = WifiList.Loaded(it) }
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
