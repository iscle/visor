package com.macedonga.visor.presentation.settings

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.glasses.BondAction
import com.macedonga.visor.domain.model.glasses.BondReason
import com.macedonga.visor.domain.model.glasses.BondStatus
import com.macedonga.visor.domain.model.glasses.BondVerdict
import com.macedonga.visor.domain.repository.glasses.ClassicBondRepository
import com.macedonga.visor.presentation.settings.components.ConfirmSheet
import com.macedonga.visor.presentation.settings.components.Hairline
import com.macedonga.visor.presentation.settings.components.ValueRow
import com.macedonga.visor.presentation.settings.components.words
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class ClassicBondModel @Inject constructor(val bond: ClassicBondRepository) : ViewModel()

/** Bonding over BR/EDR alone became public in Android 17. */
val classicBondOffered: Boolean get() = Build.VERSION.SDK_INT >= 37

/** A Display's classic bond for calls: a tap checks, and once a re-pair can help, a tap asks before it runs. */
@Composable
internal fun ClassicBondRows(model: ClassicBondModel = hiltViewModel()) {
    val status by model.bond.status.collectAsStateWithLifecycle()
    var asking by remember { mutableStateOf<BondAction?>(null) }
    val running = status is BondStatus.Running
    val canRepair = (status as? BondStatus.Probed)?.verdict == BondVerdict.READY
    val undoable by model.bond.undoable.collectAsStateWithLifecycle()
    val words = classicWords(status)
    val failed = status is BondStatus.Failed
    ValueRow(
        stringResource(R.string.classic_bond_title), words.takeIf { !failed },
        onClick = if (running) null else ({ if (canRepair) { asking = BondAction.REBOND } else { model.bond.start(BondAction.PROBE) } }),
        busy = running,
        problem = words.takeIf { failed },
    )
    if (undoable && !running) {
        Hairline()
        ValueRow(stringResource(R.string.classic_bond_undo), null, onClick = { asking = BondAction.UNDO })
    }
    val action = asking ?: return
    ConfirmSheet(
        stringResource(if (action == BondAction.UNDO) R.string.classic_bond_undo_title else R.string.classic_bond_confirm_title),
        stringResource(R.string.classic_bond_confirm_text),
        stringResource(R.string.classic_bond_confirm),
        onConfirm = { model.bond.start(action) },
        onDismiss = { asking = null },
    )
}

@Composable
private fun classicWords(status: BondStatus): String? = when (status) {
    BondStatus.Idle -> null
    is BondStatus.Running -> if (status.repairing) stringResource(R.string.classic_bond_running) else null
    is BondStatus.Probed -> stringResource(
        when (status.verdict) {
            BondVerdict.CLASSIC_PRESENT -> R.string.classic_bond_present
            BondVerdict.CALLS_CONNECTED -> R.string.classic_bond_calls_on
            BondVerdict.UNREACHABLE -> R.string.classic_bond_unreachable
            BondVerdict.READY -> R.string.classic_bond_ready
        },
    )
    is BondStatus.Done -> stringResource(if (status.calls) R.string.classic_bond_calls_on else R.string.classic_bond_calls_off)
    is BondStatus.Failed -> when (status.reason) {
        BondReason.REFUSED -> stringResource(R.string.classic_bond_fail_refused, status.detail)
        BondReason.FAILED -> stringResource(R.string.classic_bond_fail, status.detail)
        BondReason.NOT_CONNECTED -> stringResource(R.string.connect_first)
        BondReason.BLUETOOTH_OFF -> stringResource(R.string.bluetooth_off)
        BondReason.BUSY -> stringResource(R.string.classic_bond_fail_busy)
        BondReason.NO_COMPANION -> stringResource(R.string.classic_bond_fail_companion)
        BondReason.UNREACHABLE -> stringResource(R.string.classic_bond_unreachable)
        BondReason.UNPAIR_FAILED -> stringResource(R.string.classic_bond_fail_unpair)
        BondReason.RESTORED -> stringResource(R.string.classic_bond_fail_restored)
        BondReason.LOST -> stringResource(R.string.classic_bond_fail_lost)
        BondReason.UNSUPPORTED, BondReason.NO_ADDRESS -> stringResource(R.string.classic_bond_fail_unsupported)
    }
}
