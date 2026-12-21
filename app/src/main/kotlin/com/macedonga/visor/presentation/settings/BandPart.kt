package com.macedonga.visor.presentation.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.band.BandOutcome
import com.macedonga.visor.domain.model.band.BandPairFailure
import com.macedonga.visor.domain.model.band.BandPairStatus
import com.macedonga.visor.domain.model.band.BandPairStep
import com.macedonga.visor.domain.model.band.BandSetupFailure
import com.macedonga.visor.domain.model.band.BandSetupStatus
import com.macedonga.visor.domain.model.band.ShareFailure
import com.macedonga.visor.domain.model.band.ShareState
import com.macedonga.visor.domain.model.glasses.BandOrientation
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.presentation.components.PillsRow
import com.macedonga.visor.presentation.components.RowFrame
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.components.ToggleRow
import com.macedonga.visor.presentation.components.ValueRow
import com.macedonga.visor.presentation.components.row
import com.macedonga.visor.presentation.settings.components.words
import kotlinx.coroutines.launch

/** The Neural Band as the Display holds it, and for a band set up here its wrist, buzz and firmware. */
@Composable
internal fun BandPart(model: BandViewModel = hiltViewModel()) {
    val ui by model.state.collectAsStateWithLifecycle()
    val ready = ui.glasses.link == LinkState.READY
    LaunchedEffect(ready) { if (ready) model.askBands() }
    val device = ui.glasses.deviceState
    val band = ui.paired?.firstOrNull()
    // Set up here: the phone owns the band and can reach it.
    val owned = ui.all.any { it.glasses == ui.pair }
    val running = ui.pairing is BandPairStatus.Running
    val showPair = running || (ready && ui.paired != null && (band == null || !band.connected))
    val setupRunning = ui.setup is BandSetupStatus.Running && !running
    val showSetUp = setupRunning || (!running && !owned && ready && band?.connected == true)
    val battery = device?.bandBattery?.let { it to device.bandCharging } ?: ui.own.battery?.takeIf { owned }?.let { it to ui.own.charging }
    val scope = rememberCoroutineScope()
    var wristBusy by remember { mutableStateOf(false) }
    var wristOutcome by remember { mutableStateOf<BandOutcome?>(null) }
    var buzzing by remember { mutableStateOf(false) }
    var buzzOutcome by remember { mutableStateOf<BandOutcome?>(null) }
    Rows(
        {
            ValueRow(
                stringResource(R.string.band_glasses),
                when {
                    !ready || ui.paired == null -> stringResource(R.string.settings_unknown)
                    band == null -> stringResource(R.string.band_not_paired)
                    band.connected -> stringResource(R.string.band_paired_connected)
                    else -> stringResource(R.string.band_paired_away)
                },
                onClick = null,
            )
        },
        if (showPair) row {
            val words = pairWords(ui.pairing)
            ValueRow(
                stringResource(R.string.band_pair), words.takeIf { running },
                onClick = if (running) null else model::pair,
                busy = running,
                problem = words.takeIf { ui.pairing is BandPairStatus.Failed },
            )
        } else null,
        if (showSetUp) row {
            RowFrame(
                stringResource(R.string.band_set_up),
                onClick = if (setupRunning) null else model::setUp,
                value = if (setupRunning) stringResource(R.string.band_pair_setting_up) else null,
                busy = setupRunning,
                problem = setupProblem(ui.setup),
            )
        } else null,
        battery?.let { (percent, charging) -> row { ValueRow(stringResource(R.string.band_battery), batteryWords(percent, charging), onClick = null) } },
        fitWords(device?.bandFit)?.let { fit ->
            row {
                ValueRow(
                    stringResource(R.string.band_fit), fit, onClick = null,
                    problem = if (device?.bandOrientation == BandOrientation.Incorrect) stringResource(R.string.band_wrong_way) else null,
                )
            }
        },
        if (owned) row {
            PillsRow(
                stringResource(R.string.band_wrist),
                listOf(true to stringResource(R.string.band_left), false to stringResource(R.string.band_right)),
                selected = ui.own.leftHanded,
                onPick = { left ->
                    if (!wristBusy) scope.launch {
                        wristBusy = true
                        wristOutcome = null
                        wristOutcome = model.setWrist(left)
                        wristBusy = false
                    }
                },
                busy = wristBusy,
                problem = errandProblem(wristOutcome),
            )
        } else null,
        if (owned) row {
            ToggleRow(
                stringResource(R.string.band_share), ui.shared, model::share,
                sub = stringResource(
                    when (ui.share) {
                        ShareState.On -> R.string.band_share_on
                        ShareState.Connecting -> R.string.band_share_connecting
                        ShareState.Waiting -> R.string.band_share_waiting
                        ShareState.Off, is ShareState.Stopped -> R.string.band_share_sub
                    },
                ),
                busy = ui.share == ShareState.Connecting,
                problem = (ui.share as? ShareState.Stopped)?.let {
                    stringResource(
                        when (it.problem) {
                            ShareFailure.BAND_UNREACHABLE -> R.string.band_share_stopped_unreachable
                            ShareFailure.DISPLAY_SILENT -> R.string.band_share_stopped_silent
                            ShareFailure.KEPT_DROPPING -> R.string.band_share_stopped_dropping
                        },
                    )
                },
            )
        } else null,
        if (owned) row {
            RowFrame(
                stringResource(R.string.band_vibrate),
                onClick = {
                    if (!buzzing) scope.launch {
                        buzzing = true
                        buzzOutcome = null
                        buzzOutcome = model.vibrate()
                        buzzing = false
                    }
                },
                busy = buzzing,
                problem = errandProblem(buzzOutcome),
            )
        } else null,
        if (owned) row {
            ValueRow(
                stringResource(R.string.glasses_firmware), ui.own.firmware?.toString() ?: stringResource(R.string.settings_unknown),
                onClick = null,
            )
        } else null,
    )
}

@Composable
internal fun batteryWords(percent: Int, charging: Boolean?): String =
    stringResource(if (charging == true) R.string.glasses_battery_charging else R.string.band_percent, percent)

@Composable
private fun fitWords(fit: String?): String? = when (fit) {
    "LOOSE" -> stringResource(R.string.band_fit_loose)
    "TIGHT" -> stringResource(R.string.band_fit_tight)
    else -> null
}

@Composable
internal fun errandProblem(outcome: BandOutcome?): String? = when (outcome) {
    BandOutcome.NO_ANSWER -> stringResource(R.string.band_pair_fail_no_answer)
    BandOutcome.NOT_CHANGED -> stringResource(R.string.band_not_changed)
    BandOutcome.REFUSED -> stringResource(R.string.band_refused)
    BandOutcome.DONE, null -> null
}

@Composable
private fun setupProblem(status: BandSetupStatus): String? {
    val failed = status as? BandSetupStatus.Failed ?: return null
    return when (failed.reason) {
        BandSetupFailure.NO_GLASSES -> stringResource(R.string.connect_first)
        BandSetupFailure.NOT_PAIRED -> stringResource(R.string.band_pair_fail_no_band)
        BandSetupFailure.NO_ANSWER -> stringResource(R.string.band_pair_fail_no_answer)
        BandSetupFailure.REFUSED -> stringResource(R.string.band_pair_fail_band_refused)
        BandSetupFailure.WRONG_OWNER -> stringResource(R.string.band_pair_fail_wrong_owner)
        BandSetupFailure.BLUETOOTH_OFF -> stringResource(R.string.bluetooth_off)
        BandSetupFailure.FAILED -> stringResource(R.string.band_failed)
    }
}

@Composable
fun pairWords(status: BandPairStatus): String? = when (status) {
    is BandPairStatus.Running -> stringResource(
        when (status.step) {
            BandPairStep.SETUP -> R.string.band_pair_setting_up
            BandPairStep.MANIFEST -> R.string.band_pair_manifest
            BandPairStep.WEAR -> R.string.band_pair_wear
            BandPairStep.BAND -> R.string.band_pair_reaching
            BandPairStep.PAIRING -> R.string.band_pair_pairing
            BandPairStep.CONNECTING -> R.string.band_pair_connecting
        },
    )
    is BandPairStatus.Failed -> when (status.reason) {
        BandPairFailure.NOT_CONNECTED -> stringResource(R.string.connect_first)
        BandPairFailure.NO_BAND -> stringResource(R.string.band_pair_fail_no_band)
        BandPairFailure.NO_ANSWER -> stringResource(R.string.band_pair_fail_no_answer)
        BandPairFailure.BAND_REFUSED -> stringResource(R.string.band_pair_fail_band_refused)
        BandPairFailure.WRONG_OWNER -> stringResource(R.string.band_pair_fail_wrong_owner)
        BandPairFailure.UNSUPPORTED -> stringResource(R.string.band_pair_fail_unsupported)
        BandPairFailure.REFUSED -> stringResource(R.string.band_refused)
        BandPairFailure.FAILED -> stringResource(R.string.band_failed)
    }
    else -> null
}
