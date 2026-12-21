package com.macedonga.visor.presentation.battery

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.glasses.BATTERY_KEPT_MS
import com.macedonga.visor.domain.model.settings.Feature
import com.macedonga.visor.presentation.components.ActionPill
import com.macedonga.visor.presentation.components.Card
import com.macedonga.visor.presentation.components.Footnote
import com.macedonga.visor.presentation.components.Pills
import com.macedonga.visor.presentation.components.RowFrame
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.components.SIDE
import com.macedonga.visor.presentation.components.TimeSheet
import com.macedonga.visor.presentation.components.ToggleRow
import com.macedonga.visor.presentation.components.ValueRow
import com.macedonga.visor.presentation.components.row
import com.macedonga.visor.presentation.features.featureSection
import com.macedonga.visor.presentation.settings.components.LocalHost
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.theme.Visor
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** The battery over a day or a week, when it will be full, and how the glasses charge overnight. */
@Composable
fun BatteryScreen(open: (NavKey) -> Unit, model: BatteryViewModel = hiltViewModel()) {
    val ui by model.state.collectAsStateWithLifecycle()
    var week by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    SettingsPage(
        stringResource(R.string.battery_title),
        sheet = { if (picking) TimeSheet(ui.wakeAt ?: DEFAULT_WAKE, model::setWakeAt, onDismiss = { picking = false }) },
    ) {
        item(key = "now") {
            val host = LocalHost.current
            LaunchedEffect(host.ready) { if (host.ready) model.refresh() }
            Column(Modifier.padding(horizontal = SIDE).padding(bottom = 16.dp)) {
                Text(ui.last?.let { "${it.glasses}%" } ?: "–", style = Visor.type.readout, color = Visor.colors.textPrimary)
                if (ui.charging && ui.last?.glasses != 100) {
                    val words = ui.history.fullAt?.let { stringResource(R.string.battery_full_at, context.clock(it)) } ?: stringResource(R.string.battery_full_unknown)
                    Text(words, style = Visor.type.body, color = Visor.colors.textSecondary)
                }
            }
        }
        item(key = "chart") {
            Column {
                Card {
                    Column(Modifier.padding(16.dp)) {
                        Pills(listOf(false to stringResource(R.string.battery_day), true to stringResource(R.string.battery_week)), week, on = Visor.colors.control) { week = it }
                        if (ui.history.points.isEmpty()) {
                            Text(stringResource(R.string.battery_empty), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(top = 16.dp))
                        } else {
                            BatteryChart(ui.history.points, if (week) BATTERY_KEPT_MS else DateUtils.DAY_IN_MILLIS, ui.now, Modifier.padding(top = 16.dp))
                        }
                    }
                }
                if (ui.history.points.isNotEmpty()) Footnote(stringResource(R.string.battery_hint))
            }
        }
        if (ui.history.charges > 0) item(key = "stats") {
            Rows(
                row { ValueRow(stringResource(R.string.battery_charges), ui.history.charges.toString(), onClick = null) },
                ui.history.chargeMs?.let { ms -> row { ValueRow(stringResource(R.string.battery_charge_time), lengthWords(ms), onClick = null) } },
            )
        }
        featureSection(listOf(Feature.BATTERY_HISTORY, Feature.ADAPTIVE_CHARGING), open)
        // Firmware without it never asks, so neither the answer nor the time would reach the glasses; its feature row says so.
        if (ui.adaptiveAsked) item(key = "wake") {
            Rows(
                row { ToggleRow(stringResource(R.string.battery_adaptive), ui.adaptiveCharging, model::setAdaptiveCharging, sub = stringResource(R.string.battery_adaptive_sub)) },
                row {
                    RowFrame(
                        stringResource(R.string.battery_wake), onClick = { picking = true },
                        value = ui.wakeAt?.let { context.clock(atMinute(it)) } ?: stringResource(R.string.settings_not_set),
                        sub = stringResource(R.string.battery_wake_sub),
                    ) {
                        if (ui.wakeAt != null) ActionPill(stringResource(R.string.battery_wake_clear), { model.setWakeAt(null) }, Modifier.padding(start = 12.dp), quiet = true)
                    }
                },
            )
        }
    }
}

internal fun Context.clock(at: Long): String = DateUtils.formatDateTime(this, at, DateUtils.FORMAT_SHOW_TIME)

private fun atMinute(minute: Int): Long = LocalDate.now().atTime(LocalTime.of(minute / 60, minute % 60)).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

@Composable
private fun lengthWords(ms: Long): String {
    val minutes = (ms / DateUtils.MINUTE_IN_MILLIS).toInt()
    return if (minutes < 60) stringResource(R.string.battery_minutes, minutes) else stringResource(R.string.battery_hours, minutes / 60, minutes % 60)
}

private const val DEFAULT_WAKE = 7 * 60
