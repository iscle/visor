package com.macedonga.visor.presentation.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.account.LoginStatus
import com.macedonga.visor.domain.model.glasses.FrameStyleFailure
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LENS_NAMES
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.LookState
import com.macedonga.visor.domain.model.glasses.PAIR_NAME_KEY
import com.macedonga.visor.domain.model.glasses.PAIR_NAME_MAX
import com.macedonga.visor.domain.model.glasses.PeerBuildInfo
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.components.ActionPill
import com.macedonga.visor.presentation.components.ChoiceSheet
import com.macedonga.visor.presentation.components.ConfirmSheet
import com.macedonga.visor.presentation.components.LocalBack
import com.macedonga.visor.presentation.components.RowFrame
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.components.SIDE
import com.macedonga.visor.presentation.components.SectionLabel
import com.macedonga.visor.presentation.components.TextSheet
import com.macedonga.visor.presentation.components.ValueRow
import com.macedonga.visor.presentation.components.row
import com.macedonga.visor.presentation.home.pairName
import com.macedonga.visor.presentation.live.thermalWords
import com.macedonga.visor.presentation.navigation.BatteryKey
import com.macedonga.visor.presentation.navigation.FindMyKey
import com.macedonga.visor.presentation.navigation.LoginKey
import com.macedonga.visor.presentation.navigation.OnboardingKey
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.settings.components.words
import com.macedonga.visor.presentation.theme.Visor
import com.macedonga.visor.util.sizeWords

/** The glasses themselves: how charged, what they are, how they are linked, whose they are. */
@Composable
fun GlassesPage(open: (NavKey) -> Unit, model: GlassesPageViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val back = LocalBack.current
    val ui by model.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        model.refresh()
    }
    val ready = ui.glasses.link == LinkState.READY
    val searching = ui.running && !ready && ui.glasses.link != LinkState.DISCONNECTED && ui.glasses.link != LinkState.LOST
    val device = ui.glasses.deviceState
    val info = ui.glasses.buildInfo
    val serial = ui.glasses.target?.serial ?: info?.serial
    val name = pairName(serial?.let { ui.seen[it] }, ui.look)
    var renaming by remember { mutableStateOf(false) }
    var pickingLens by remember { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf(false) }

    SettingsPage(
        name, light = 0.6f,
        sheet = {
            if (pickingLens && serial != null) {
                val chosen = remember { model.lensChoice(serial) ?: "" }
                ChoiceSheet(
                    stringResource(R.string.glasses_lenses),
                    listOf(Triple("", stringResource(R.string.glasses_lens_meta), null)) +
                        LENS_NAMES.map { (code, name) -> Triple(code, stringResource(name), null) },
                    chosen,
                    onPick = { model.setLens(serial, it.ifEmpty { null }) },
                    onDismiss = { pickingLens = false },
                )
            }
            if (renaming) {
                TextSheet(
                    stringResource(R.string.glasses_name), serial?.let { ui.seen[it]?.name }.orEmpty(),
                    onSave = { serial?.let { s -> model.rename(s, it.trim()) } },
                    onDismiss = { renaming = false },
                    hint = pairName(null, ui.look),
                    valid = { it.isNotBlank() },
                    filter = { it.take(PAIR_NAME_MAX) },
                )
            }
            if (forgetting && serial != null) {
                ConfirmSheet(
                    stringResource(R.string.glasses_forget_title), stringResource(R.string.glasses_forget_text), stringResource(R.string.glasses_forget),
                    onConfirm = {
                        model.forget(serial, back)
                    },
                    onDismiss = { forgetting = false },
                )
            }
        },
    ) {
        item(key = "power") {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(36.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Away, the last reading the home kept, dimmed.
                val last = ui.lastBattery
                val glassesNow = device?.battery?.percent?.toInt()
                val caseNow = device?.caseBattery?.levelPercent()
                Readout(
                    stringResource(R.string.glasses_battery),
                    (glassesNow ?: last?.glasses)?.let { "$it%" },
                    device?.battery?.charging == true, fresh = glassesNow != null,
                    critical = glassesNow != null && glassesNow <= 10 && device.battery?.charging != true,
                )
                (caseNow ?: last?.case)?.let { case ->
                    Readout(
                        stringResource(R.string.glasses_case_label), "$case%",
                        device?.caseBattery?.charging == true, fresh = caseNow != null,
                    )
                }
            }
        }
        item(key = "battery") {
            Rows(
                { ValueRow(stringResource(R.string.battery_title), null, onClick = { open(BatteryKey) }) },
                { ValueRow(stringResource(R.string.findmy_title), null, onClick = { open(FindMyKey) }) },
            )
        }
        item(key = "identity") {
            val heat = device?.thermal?.let { heatWords(it.health, it.throttling) }
            Column {
                SectionLabel(stringResource(R.string.glasses_section_these))
                Rows(
                    {
                        ValueRow(
                            stringResource(R.string.glasses_name), name, onClick = { renaming = true }, locked = !ready,
                            busy = PAIR_NAME_KEY in ui.settings.pending && PAIR_NAME_KEY !in ui.settings.quiet,
                            problem = if (PAIR_NAME_KEY in ui.settings.kept && PAIR_NAME_KEY !in ui.settings.quiet) stringResource(R.string.settings_kept) else null,
                        )
                    },
                    // As Meta's records have them; nothing on the glasses says.
                    {
                        RowFrame(
                            stringResource(R.string.glasses_frame), onClick = null,
                            value = when (val look = ui.lookState) {
                                is LookState.Known -> look.look.styleName ?: look.look.style
                                LookState.Asking -> null
                                LookState.Unasked, is LookState.Failed -> stringResource(R.string.settings_unknown)
                            },
                            busy = ui.lookState == LookState.Asking,
                        ) {
                            if (ui.lookState == LookState.Failed(FrameStyleFailure.FAILED)) {
                                ActionPill(stringResource(R.string.try_again), model::retryLook, quiet = true, modifier = Modifier.padding(start = 12.dp))
                            }
                        }
                    },
                    ui.look?.let { l -> l.colorName ?: l.color }?.let { v -> @Composable { ValueRow(stringResource(R.string.glasses_color), v, onClick = null) } },
                    // Meta knows the lenses the pair was made with; the person may have others put in.
                    ui.look?.let { l -> l.lensName ?: l.lens }?.let { v ->
                        @Composable { ValueRow(stringResource(R.string.glasses_lenses), v, onClick = serial?.let { { pickingLens = true } }) }
                    },
                    {
                        FirmwareRow(info)
                    },
                    { ValueRow(stringResource(R.string.glasses_serial), serial ?: stringResource(R.string.settings_unknown), onClick = null) },
                    heat?.let { v -> @Composable { ValueRow(stringResource(R.string.glasses_heat), v, onClick = null) } },
                    device?.storage?.let { s -> @Composable { ValueRow(stringResource(R.string.glasses_storage), stringResource(R.string.glasses_storage_free, context.sizeWords(s.freeMb * MIB), context.sizeWords(s.totalMb * MIB)), onClick = null) } },
                )
            }
        }
        item(key = "link") {
            Column {
                SectionLabel(stringResource(R.string.glasses_section_link))
                Rows(
                    {
                        RowFrame(
                            stringResource(
                                when {
                                    ready && ui.glasses.target?.link is GlassesLink.Wifi -> R.string.glasses_link_wifi
                                    ready -> if (ui.overLe) R.string.glasses_link_le else R.string.glasses_link_rfcomm
                                    searching -> R.string.glasses_searching
                                    else -> R.string.glasses_link_off
                                },
                            ),
                            onClick = null,
                            busy = searching,
                        ) {
                            if (ui.running) {
                                ActionPill(stringResource(R.string.glasses_disconnect), { model.disconnect() }, quiet = true, modifier = Modifier.padding(start = 12.dp))
                            } else if (serial != null) {
                                ActionPill(stringResource(R.string.glasses_connect), { model.connect() }, modifier = Modifier.padding(start = 12.dp))
                            }
                        }
                    },
                    *ui.bundles.filter { it.serial != serial }.map { b ->
                        @Composable {
                            val other = ui.seen[b.serial]
                            RowFrame(
                                pairName(other, ui.allLooks[b.serial]), onClick = null,
                                sub = other?.glasses?.let { g -> other.case?.let { c -> stringResource(R.string.glasses_other_batteries, g, c) } ?: "$g%" },
                            ) {
                                ActionPill(stringResource(R.string.glasses_connect), {
                                    model.connect(GlassesTarget(GlassesLink.Bluetooth(b.address), b.serial))
                                }, quiet = true, modifier = Modifier.padding(start = 12.dp))
                            }
                        }
                    }.toTypedArray(),
                )
            }
        }
        item(key = "account") {
            Column {
                SectionLabel(stringResource(R.string.glasses_section_account))
                Rows(
                    {
                        RowFrame(
                            stringResource(if (ui.loginStatus == LoginStatus.LoggedIn) R.string.glasses_logged_in else R.string.glasses_logged_out),
                            onClick = null, busy = ui.loginStatus == LoginStatus.Working,
                        ) {
                            if (ui.loginStatus == LoginStatus.LoggedIn) {
                                ActionPill(stringResource(R.string.glasses_log_out), { model.logOut() }, quiet = true, modifier = Modifier.padding(start = 12.dp))
                            } else {
                                // The login page reads the request begin() leaves pending.
                                ActionPill(
                                    stringResource(R.string.onboard_login_button), { model.beginLogin(); open(LoginKey) },
                                    modifier = Modifier.padding(start = 12.dp), enabled = ui.loginStatus != LoginStatus.Working,
                                )
                            }
                        }
                    },
                    { ValueRow(stringResource(R.string.glasses_change_owner), null, onClick = { open(OnboardingKey(login = true, address = (ui.glasses.target?.link as? GlassesLink.Bluetooth)?.address)) }) },
                )
            }
        }
        item(key = "setup") {
            Column {
                SectionLabel(stringResource(R.string.glasses_section_setup))
                Rows(
                    {
                        ValueRow(
                            stringResource(if (serial == null && ui.bundles.isEmpty()) R.string.home_set_up else R.string.glasses_set_up_new),
                            null, onClick = { open(OnboardingKey()) },
                        )
                    },
                    if (serial != null) row {
                        RowFrame(stringResource(R.string.glasses_forget), onClick = { forgetting = true })
                    } else null,
                )
            }
        }
    }
}

/** A large reading with its name over it, and a bolt while it charges. */
@Composable
private fun Readout(label: String, value: String?, charging: Boolean, fresh: Boolean, critical: Boolean = false) {
    Column(Modifier.alpha(if (fresh) 1f else 0.45f)) {
        Text(label, style = Visor.type.label, color = Visor.colors.textSecondary)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(value ?: "–", style = Visor.type.readout, color = if (critical) Visor.colors.signal else Visor.colors.textPrimary)
            if (charging) Icon(VisorIcons.Bolt, stringResource(R.string.mood_charging), Modifier.padding(start = 6.dp).size(22.dp), tint = Visor.colors.textPrimary)
        }
    }
}

/** The firmware's release, as Meta names it, over the build it was made from. */
@Composable
internal fun FirmwareRow(info: PeerBuildInfo?) {
    val build = info?.buildId()?.takeIf { it != info.firmware() }
    ValueRow(
        stringResource(R.string.glasses_firmware), info?.firmware() ?: stringResource(R.string.settings_unknown),
        onClick = null, sub = build?.let { stringResource(R.string.glasses_build, it) },
    )
}

// The glasses count their storage in mebibytes.
private const val MIB = 1_048_576L

@Composable
private fun heatWords(health: String, throttling: Boolean): String? {
    val words = stringResource(health.thermalWords() ?: return null)
    return if (throttling) stringResource(R.string.glasses_heat_throttling, words) else words
}
