package com.macedonga.visor.presentation.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.presentation.settings.components.ActionPill
import com.macedonga.visor.presentation.settings.components.ConfirmSheet
import com.macedonga.visor.presentation.settings.components.Footnote
import com.macedonga.visor.presentation.settings.components.LocalHost
import com.macedonga.visor.presentation.settings.components.Pills
import com.macedonga.visor.presentation.settings.components.RowFrame
import com.macedonga.visor.presentation.settings.components.Rows
import com.macedonga.visor.presentation.settings.components.SIDE
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.settings.components.SheetField
import com.macedonga.visor.presentation.settings.components.SheetTitle
import com.macedonga.visor.presentation.settings.components.Spinner
import com.macedonga.visor.presentation.settings.components.ValueRow
import com.macedonga.visor.presentation.settings.components.VisorSheet
import com.macedonga.visor.presentation.settings.components.words
import com.macedonga.visor.presentation.theme.Visor

enum class WifiResult { SAVED, WRONG_PASSWORD, REMOVED, FAILED }

/** The Wi-Fi networks a Display's glasses keep, with the means to add and remove them. */
@Composable
fun WifiNetworksScreen(model: WifiNetworksViewModel = hiltViewModel()) {
    val ui by model.state.collectAsStateWithLifecycle()
    val ready = ui.glasses.link == LinkState.READY
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(ready) { if (ready) model.refresh() }

    SettingsPage(stringResource(R.string.wifi_networks_title), light = 0f, sheet = {
        if (adding) {
            val phone = remember { model.phoneNetwork().orEmpty() }
            val nameFirst = remember { phone.isEmpty() }
            var name by remember { mutableStateOf(phone) }
            var password by remember { mutableStateOf("") }
            var open by remember { mutableStateOf(false) }
            var failed by remember { mutableStateOf<WifiResult?>(null) }
            VisorSheet({ adding = false }) {
                SheetTitle(stringResource(R.string.wifi_add))
                SheetField(name, { name = it; failed = null }, hint = stringResource(R.string.wifi_network_name), focus = nameFirst)
                Box(Modifier.padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 10.dp)) {
                    Pills(listOf(false to stringResource(R.string.wifi_password), true to stringResource(R.string.wifi_open)), open) { open = it; failed = null }
                }
                if (!open) {
                    SheetField(password, { password = it; failed = null }, hint = stringResource(R.string.wifi_password_hint), secret = true, focus = !nameFirst)
                }
                failed?.let { r ->
                    Text(
                        stringResource(if (r == WifiResult.WRONG_PASSWORD) R.string.wifi_wrong_password else R.string.wifi_failed),
                        style = Visor.type.label,
                        color = Visor.colors.signal,
                        modifier = Modifier.padding(horizontal = SIDE).padding(top = 8.dp),
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 16.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (ui.busy) Spinner(Modifier.padding(end = 12.dp))
                    ActionPill(stringResource(R.string.settings_save), {
                        model.save(name.trim(), if (open) "" else password) { r -> if (r == WifiResult.SAVED) adding = false else failed = r }
                    }, enabled = name.isNotBlank() && (open || password.length >= 8) && !ui.busy)
                }
            }
        }

        removing?.let { ssid ->
            ConfirmSheet(ssid, null, stringResource(R.string.wifi_remove), onConfirm = { model.remove(ssid) }, onDismiss = { removing = null })
        }
    }) {
        item(key = "networks") {
            val host = LocalHost.current
            val savedWords = stringResource(R.string.wifi_saved)
            val removedWords = stringResource(R.string.wifi_removed)
            LaunchedEffect(ui.result) {
                val words = when (ui.result) {
                    WifiResult.SAVED -> savedWords
                    WifiResult.REMOVED -> removedWords
                    else -> null
                } ?: return@LaunchedEffect
                host.notice.show(words)
                model.clearResult()
            }
            Column {
                val saved = ui.networks.orEmpty()
                Rows(
                    *saved.map { ssid ->
                        @Composable {
                            RowFrame(ssid, onClick = null, locked = !ready) {
                                ActionPill(
                                    stringResource(R.string.wifi_remove), { removing = ssid },
                                    quiet = true, modifier = Modifier.padding(start = 12.dp), enabled = ready && !ui.busy,
                                )
                            }
                        }
                    }.toTypedArray(),
                    { ValueRow(stringResource(R.string.wifi_add), null, onClick = { adding = true }, locked = !ready, busy = ui.busy) },
                )
                if (ui.result == WifiResult.FAILED) Footnote(stringResource(R.string.wifi_failed), color = Visor.colors.signal)
                if (ui.networks != null && saved.isEmpty()) Footnote(stringResource(R.string.wifi_none))
                if (ui.tried && ui.networks == null && ready && !ui.busy) {
                    Footnote(stringResource(R.string.wifi_unread))
                    ActionPill(stringResource(R.string.try_again), { model.refresh() }, Modifier.padding(start = 32.dp, top = 10.dp), quiet = true)
                }
            }
        }
    }
}
