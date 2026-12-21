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
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the accounts screen shows. */
data class AccountsUiState(
    val glasses: GlassesState,
    val meta: Boolean?,
    /** Each row's last link; a row not in it is [RowState.Idle]. */
    val rows: Map<AccountRow, RowState>,
    val accounts: Map<LinkedAccountType, LinkedAccountRef>?,
    val asked: LinkedAccountType?,
) {
    fun row(row: AccountRow): RowState = rows[row] ?: RowState.Idle

    /** One link at a time. */
    val busy: Boolean get() = rows.values.any { it is RowState.Working }
}

/** A row's link. */
sealed interface RowState {
    /** The outcome shown on the row. */
    val outcome: LinkOutcome? get() = null

    data object Idle : RowState

    /** Linking, with the outcome of the row's link before still shown meanwhile. */
    data class Working(override val outcome: LinkOutcome? = null) : RowState
    data class Done(override val outcome: LinkOutcome) : RowState

    /** The link failed without an outcome. */
    data object Failed : RowState
}

@HiltViewModel
class AccountsViewModel @Inject constructor(
    private val connection: GlassesRepository,
    private val linking: AccountLinkRepository,
    private val prompt: LinkPromptRepository,
    private val log: EventLogRepository,
) : ViewModel() {

    /** The account the glasses asked for from one of their apps; its row leads. */
    private val asked: StateFlow<LinkedAccountType?> = prompt.asked

    // Null until the glasses answer.
    private val _meta = MutableStateFlow<Boolean?>(null)
    private val meta: StateFlow<Boolean?> = _meta.asStateFlow()

    private val _rows = MutableStateFlow<Map<AccountRow, RowState>>(emptyMap())
    private val rows: StateFlow<Map<AccountRow, RowState>> = _rows.asStateFlow()

    // The provider accounts Meta lists for the user, null until read.
    private val _accounts = MutableStateFlow<Map<LinkedAccountType, LinkedAccountRef>?>(null)
    private val accounts: StateFlow<Map<LinkedAccountType, LinkedAccountRef>?> = _accounts.asStateFlow()

    val state: StateFlow<AccountsUiState> = uiState(connection.state, meta, rows, accounts, asked) {
        AccountsUiState(
            glasses = connection.state.value,
            meta = meta.value,
            rows = rows.value,
            accounts = accounts.value,
            asked = asked.value,
        )
    }
    fun refreshMeta() {
        viewModelScope.launch { linking.metaPresent()?.let { _meta.value = it } }
    }

    fun refreshAccounts() {
        viewModelScope.launch { linking.linkedAccounts()?.let { list -> _accounts.value = list.associateBy { it.type } } }
    }

    fun linkMeta() = task(AccountRow.META) {
        linking.syncMeta().also { if (it == LinkOutcome.LINKED) _meta.value = true }
    }

    fun linkProvider(row: AccountRow) {
        val type = row.type ?: return
        task(row) {
            linking.syncLinked(type).also { if (it == LinkOutcome.LINKED && prompt.asked.value == type) prompt.answered() }
        }
    }

    /** Links [row] with [work], unless a link is running already. */
    private fun task(row: AccountRow, work: suspend () -> LinkOutcome) {
        if (_rows.value.values.any { it is RowState.Working }) return
        set(row, RowState.Working(_rows.value[row]?.outcome))
        viewModelScope.launch {
            val end = try {
                RowState.Done(work())
            } catch (error: CancellationException) {
                set(row, RowState.Idle)
                throw error
            } catch (error: Exception) {
                // Reported on the row; a failure must not take the app down.
                log.add("Accounts: ${error.javaClass.simpleName}: ${error.message}")
                RowState.Failed
            }
            set(row, end)
        }
    }

    private fun set(row: AccountRow, to: RowState) = _rows.update { it + (row to to) }
}
