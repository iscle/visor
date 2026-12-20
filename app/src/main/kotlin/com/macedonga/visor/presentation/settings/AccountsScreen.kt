package com.macedonga.visor.presentation.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.account.LinkOutcome
import com.macedonga.visor.domain.model.account.LinkedAccountRef
import com.macedonga.visor.domain.model.account.LinkedAccountType
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.presentation.components.ActionPill
import com.macedonga.visor.presentation.components.RowFrame
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.components.row

enum class AccountRow(val type: LinkedAccountType?, @StringRes val label: Int) {
    META(null, R.string.accounts_meta),
    FACEBOOK(LinkedAccountType.FACEBOOK, R.string.accounts_facebook_messenger),
    INSTAGRAM(LinkedAccountType.INSTAGRAM, R.string.accounts_instagram),
    THREADS(LinkedAccountType.THREADS, R.string.accounts_threads),
}

/** The accounts the Display's apps log in with: the Meta account and its linked Facebook (with Messenger), Instagram and Threads. */
@Composable
fun AccountsScreen(model: AccountsViewModel = hiltViewModel()) {
    val ui by model.state.collectAsStateWithLifecycle()
    val ready = ui.glasses.link == LinkState.READY
    LaunchedEffect(ready) { if (ready) model.refreshMeta() }
    // Read again on return: an account linked meanwhile gets its Link.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        model.refreshAccounts()
    }
    val providers = AccountRow.entries.filter { it.type != null }.sortedByDescending { it.type == ui.asked }

    SettingsPage(stringResource(R.string.accounts_title), light = 0f) {
        item(key = "accounts") {
            Rows(
                {
                    RowFrame(
                        stringResource(AccountRow.META.label),
                        onClick = null,
                        sub = ui.metaResult?.takeIf(::settled)?.let { outcomeWords(it) } ?: when (ui.meta) {
                            true -> stringResource(R.string.accounts_linked)
                            false -> stringResource(R.string.accounts_not_linked)
                            null -> stringResource(R.string.settings_unknown)
                        },
                        problem = failure(ui.metaResult, AccountRow.META in ui.failed),
                        locked = !ready,
                        busy = ui.busy == AccountRow.META,
                    ) {
                        if (ui.meta != true) {
                            ActionPill(
                                stringResource(R.string.accounts_link), { model.linkMeta() },
                                quiet = true, modifier = Modifier.padding(start = 12.dp), enabled = ready && ui.busy == null,
                            )
                        }
                    }
                },
                *providers.map { row ->
                    @Composable { LinkedRow(model::linkProvider, row, ready, ui.busy, ui.linked, ui.accounts, failed = row in ui.failed, lead = row.type == ui.asked) }
                }.toTypedArray(),
            )
        }
    }
}

@Composable
private fun LinkedRow(
    linkProvider: (AccountRow) -> Unit,
    row: AccountRow,
    ready: Boolean,
    busy: AccountRow?,
    results: Map<LinkedAccountType, LinkOutcome>,
    accounts: Map<LinkedAccountType, LinkedAccountRef>?,
    failed: Boolean,
    lead: Boolean,
) {
    val account = row.type?.let { accounts?.get(it) }
    val result = row.type?.let { results[it] }
    RowFrame(
        stringResource(row.label),
        onClick = null,
        sub = result?.takeIf(::settled)?.let { outcomeWords(it) } ?: when {
            accounts == null -> null
            account == null -> stringResource(R.string.accounts_not_linked)
            account.forGlasses -> account.name
            else -> stringResource(R.string.accounts_off_for_glasses, account.name)
        },
        problem = failure(result, failed),
        locked = !ready,
        busy = busy == row,
    ) {
        // Meta must list the account, and a row just linked has nothing left to do.
        if ((accounts == null || account != null) && result != LinkOutcome.LINKED) {
            ActionPill(
                stringResource(R.string.accounts_link), { linkProvider(row) },
                quiet = !lead, modifier = Modifier.padding(start = 12.dp), enabled = ready && busy == null,
            )
        }
    }
}

/** An outcome that is the row's state rather than an error. */
private fun settled(outcome: LinkOutcome): Boolean = outcome == LinkOutcome.LINKED || outcome == LinkOutcome.NOT_LINKED

/** What went wrong with the row's last link, if anything. */
@Composable
private fun failure(outcome: LinkOutcome?, failed: Boolean): String? = when {
    failed -> stringResource(R.string.accounts_failed)
    outcome != null && !settled(outcome) -> outcomeWords(outcome)
    else -> null
}

@Composable
private fun outcomeWords(outcome: LinkOutcome): String = stringResource(
    when (outcome) {
        LinkOutcome.LINKED -> R.string.accounts_linked
        LinkOutcome.LOGGED_OUT -> R.string.accounts_logged_out
        LinkOutcome.UNREACHABLE -> R.string.accounts_unreachable
        LinkOutcome.NO_ANSWER -> R.string.accounts_no_answer
        LinkOutcome.REFUSED -> R.string.accounts_refused
        LinkOutcome.META_REFUSED -> R.string.accounts_meta_refused
        LinkOutcome.NOT_LINKED -> R.string.accounts_not_linked
        LinkOutcome.NEEDS_INTERNET -> R.string.accounts_needs_internet
    },
)
