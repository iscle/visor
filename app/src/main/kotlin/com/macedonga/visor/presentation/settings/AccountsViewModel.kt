package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.account.LinkOutcome
import com.macedonga.visor.domain.model.account.LinkedAccountRef
import com.macedonga.visor.domain.model.account.LinkedAccountType
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.repository.account.AccountLinkRepository
import com.macedonga.visor.domain.repository.account.LinkPromptRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.log.EventLogRepository
import com.macedonga.visor.presentation.settings.components.row
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the accounts screen shows. */
data class AccountsUiState(
    val glasses: GlassesState,
    val meta: Boolean?,
    val busy: AccountRow?,
    val metaResult: LinkOutcome?,
    val linked: Map<LinkedAccountType, LinkOutcome>,
    val accounts: Map<LinkedAccountType, LinkedAccountRef>?,
    val asked: LinkedAccountType?,
    val failed: Set<AccountRow>,
)

@HiltViewModel
class AccountsViewModel @Inject constructor(
    private val connection: GlassesRepository,
    private val linking: AccountLinkRepository,
    private val prompt: LinkPromptRepository,
    private val log: EventLogRepository,
) : ViewModel() {

    /** The account the glasses asked for from one of their apps; its row leads. */
    val asked: StateFlow<LinkedAccountType?> = prompt.asked

    // Null until the glasses answer.
    private val _meta = MutableStateFlow<Boolean?>(null)
    val meta: StateFlow<Boolean?> = _meta.asStateFlow()

    private val _busy = MutableStateFlow<AccountRow?>(null)
    val busy: StateFlow<AccountRow?> = _busy.asStateFlow()

    private val _metaResult = MutableStateFlow<LinkOutcome?>(null)
    val metaResult: StateFlow<LinkOutcome?> = _metaResult.asStateFlow()

    private val _linkedResults = MutableStateFlow<Map<LinkedAccountType, LinkOutcome>>(emptyMap())
    val linkedResults: StateFlow<Map<LinkedAccountType, LinkOutcome>> = _linkedResults.asStateFlow()

    // The provider accounts Meta lists for the user, null until read.
    private val _accounts = MutableStateFlow<Map<LinkedAccountType, LinkedAccountRef>?>(null)
    val accounts: StateFlow<Map<LinkedAccountType, LinkedAccountRef>?> = _accounts.asStateFlow()

    // Rows whose last link failed without an outcome.
    private val _failed = MutableStateFlow<Set<AccountRow>>(emptySet())
    val failed: StateFlow<Set<AccountRow>> = _failed.asStateFlow()

    val state: StateFlow<AccountsUiState> = uiState(connection.state, meta, busy, metaResult, linkedResults, accounts, asked, failed) {
        AccountsUiState(
            glasses = connection.state.value,
            meta = meta.value,
            busy = busy.value,
            metaResult = metaResult.value,
            linked = linkedResults.value,
            accounts = accounts.value,
            asked = asked.value,
            failed = failed.value,
        )
    }
    fun refreshMeta() {
        viewModelScope.launch { linking.metaPresent()?.let { _meta.value = it } }
    }

    fun refreshAccounts() {
        viewModelScope.launch { linking.linkedAccounts()?.let { list -> _accounts.value = list.associateBy { it.type } } }
    }

    fun linkMeta() = task(AccountRow.META) {
        _metaResult.value = linking.syncMeta()
        if (_metaResult.value == LinkOutcome.LINKED) _meta.value = true
    }

    fun linkProvider(row: AccountRow) {
        val type = row.type ?: return
        task(row) {
            val outcome = linking.syncLinked(type)
            _linkedResults.value = _linkedResults.value + (type to outcome)
            if (outcome == LinkOutcome.LINKED && prompt.asked.value == type) prompt.answered()
        }
    }

    private fun task(row: AccountRow, work: suspend () -> Unit) {
        if (_busy.value != null) return
        _busy.value = row
        _failed.value -= row
        viewModelScope.launch {
            try {
                work()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // Reported on the row; a failure must not take the app down.
                log.add("Accounts: ${error.javaClass.simpleName}: ${error.message}")
                val type = row.type
                if (type == null) _metaResult.value = null else _linkedResults.value -= type
                _failed.value += row
            } finally {
                _busy.value = null
            }
        }
    }
}
