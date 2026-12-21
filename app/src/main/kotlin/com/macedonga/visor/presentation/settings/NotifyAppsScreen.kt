package com.macedonga.visor.presentation.settings

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.settings.PhoneApp
import com.macedonga.visor.presentation.components.ActionPill
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.components.SIDE
import com.macedonga.visor.presentation.components.SectionLabel
import com.macedonga.visor.presentation.components.Spinner
import com.macedonga.visor.presentation.components.ToggleRow
import com.macedonga.visor.presentation.components.ValueRow
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.theme.Visor

/** Which phone apps reach the glasses: recent senders first, the rest behind "Show every app". */
@Composable
fun NotifyAppsScreen(model: NotifyAppsViewModel = hiltViewModel()) {
    val ui by model.state.collectAsStateWithLifecycle()
    var apps by remember { mutableStateOf<List<PhoneApp<Bitmap>>?>(null) }
    var every by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { apps = model.installed() }

    SettingsPage(stringResource(R.string.notify_apps_title), light = 0.35f) {
        val all = apps
        if (all == null) {
            item(key = "loading") {
                Row(Modifier.padding(horizontal = SIDE, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Spinner()
                    Text(stringResource(R.string.notify_apps_loading), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 12.dp))
                }
            }
            return@SettingsPage
        }
        val byPkg = all.associateBy { it.pkg }
        val recent = ui.seen.entries.sortedByDescending { it.value }.mapNotNull { byPkg[it.key] }
        val rest = all.filter { it.pkg !in ui.seen }
        item(key = "actions") {
            Row(Modifier.padding(horizontal = SIDE).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionPill(stringResource(R.string.notify_apps_all_on), { model.setAll(all.map { it.pkg }, true) }, quiet = true, enabled = all.any { it.pkg in ui.muted })
                ActionPill(stringResource(R.string.notify_apps_all_off), { model.setAll(all.map { it.pkg }, false) }, quiet = true, enabled = all.any { it.pkg !in ui.muted })
            }
        }
        if (recent.isNotEmpty()) {
            item(key = "recent") {
                SectionLabel(stringResource(R.string.notify_apps_recent))
                Rows(*recent.map { app -> @Composable { AppRow(app, app.pkg !in ui.muted) { on -> model.set(app.pkg, on) } } }.toTypedArray())
            }
        }
        if (!every && recent.isNotEmpty()) {
            item(key = "every") {
                Box(Modifier.padding(top = 12.dp)) {
                    Rows({ ValueRow(stringResource(R.string.notify_apps_every), pluralStringResource(R.plurals.notify_apps_count, rest.size, rest.size), onClick = { every = true }) })
                }
            }
        } else {
            item(key = "rest") {
                SectionLabel(stringResource(if (recent.isEmpty()) R.string.notify_apps_installed else R.string.notify_apps_others))
                Rows(*rest.map { app -> @Composable { AppRow(app, app.pkg !in ui.muted) { on -> model.set(app.pkg, on) } } }.toTypedArray())
            }
        }
    }
}

@Composable
private fun AppRow(app: PhoneApp<Bitmap>, on: Boolean, onChange: (Boolean) -> Unit) {
    ToggleRow(app.name, on, onChange, leading = { AppIcon(app) })
}

@Composable
private fun AppIcon(app: PhoneApp<Bitmap>) {
    val icon = remember(app.icon) { app.icon?.asImageBitmap() }
    if (icon != null) Image(icon, null, Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)))
    else Box(Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(Visor.colors.control))
}
