package com.macedonga.visor.presentation.settings

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.apps.CatalogueApp
import com.macedonga.visor.domain.model.apps.WebApp
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.settings.ConfigBusy
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.common.lineLimit
import com.macedonga.visor.presentation.components.ActionPill
import com.macedonga.visor.presentation.components.ConfirmSheet
import com.macedonga.visor.presentation.components.Footnote
import com.macedonga.visor.presentation.components.NavRow
import com.macedonga.visor.presentation.components.RowFrame
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.components.SIDE
import com.macedonga.visor.presentation.components.SectionLabel
import com.macedonga.visor.presentation.components.SheetAnswers
import com.macedonga.visor.presentation.components.SheetBody
import com.macedonga.visor.presentation.components.SheetField
import com.macedonga.visor.presentation.components.SheetTitle
import com.macedonga.visor.presentation.components.Spinner
import com.macedonga.visor.presentation.components.ToggleRow
import com.macedonga.visor.presentation.components.VisorSheet
import com.macedonga.visor.presentation.kit.known
import com.macedonga.visor.presentation.kit.nameRes
import com.macedonga.visor.presentation.theme.Visor
import com.macedonga.visor.util.webOrigin

sealed interface CatalogueState {
    data object Loading : CatalogueState
    data class Loaded(val apps: List<CatalogueApp>) : CatalogueState
    data object Failed : CatalogueState
}

/**
 * The Display's web apps on the Apps page, as the glasses list them: each one's access, adding one, and their
 * tools for the assistant.
 */
@Composable
fun WebAppsSection(model: WebAppsViewModel = hiltViewModel()) {
    val ui by model.state.collectAsStateWithLifecycle()
    val ready = ui.glasses.link == LinkState.READY
    var adding by remember { mutableStateOf(false) }
    var browsing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<WebApp?>(null) }
    var selected by remember { mutableStateOf<WebApp?>(null) }
    Column {
        SectionLabel(stringResource(R.string.apps_display))
        Rows(ui.apps) { app ->
            val origin = app.url.webOrigin()
            val held = origin?.let { ui.access[it] }.orEmpty()
            val summary = when {
                held.isNotEmpty() -> stringResource(R.string.webapps_summary_visor, scopeList(held))
                origin != null && origin in ui.scanning -> stringResource(R.string.webapps_summary_bluetooth)
                else -> null
            }
            val where = Uri.parse(app.url).host ?: app.url
            WebAppRow(app, listOfNotNull(where, summary).joinToString(" · "), onClick = { selected = app })
        }
        if (ui.apps.isNotEmpty()) Spacer(Modifier.height(12.dp))
        Rows(
            {
                NavRow(VisorIcons.Plus, stringResource(R.string.apps_webapp_add), null, onClick = {
                    model.clearNote()
                    adding = true
                }, onCard = true, enabled = ready, chevron = false)
            },
            {
                NavRow(VisorIcons.Globe, stringResource(R.string.apps_webapp_browse), null, onClick = {
                    browsing = true
                    model.browse()
                }, onCard = true, enabled = ready)
            },
        )
        ui.note?.takeIf { !browsing }?.let { Footnote(stringResource(it), color = Visor.colors.signal) }
        Spacer(Modifier.height(12.dp))
        val toolsOn by model.toolsOn.collectAsStateWithLifecycle()
        val toolsSaving by model.toolsSaving.collectAsStateWithLifecycle()
        val busy by model.configBusy.collectAsStateWithLifecycle()
        val toolsProblem by model.toolsProblem.collectAsStateWithLifecycle()
        ToolsRow(toolsOn, toolsSaving, busy, toolsProblem, ready, model::setTools)
    }

    selected?.let { app ->
        val access by model.access.collectAsStateWithLifecycle()
        val scanning by model.bluetoothOrigins.collectAsStateWithLifecycle()
        val saving by model.saving.collectAsStateWithLifecycle()
        val busy by model.configBusy.collectAsStateWithLifecycle()
        val problem by model.problem.collectAsStateWithLifecycle()
        val saved by model.saved.collectAsStateWithLifecycle()
        LaunchedEffect(saved) {
            if (saved == app.key) {
                selected = null
                model.savedSeen()
            }
        }
        AppSheet(
            app, AppSheetUi(access, scanning, saving, busy, problem), ready, model::save,
            onRemove = {
                selected = null
                removing = app
            },
            onDismiss = {
                selected = null
                model.clearProblem()
            },
        )
    }
    if (browsing) {
        VisorSheet({ browsing = false }) {
            SheetTitle(stringResource(R.string.apps_webapp_browse))
            when (val c = ui.catalogue) {
                CatalogueState.Loading -> Spinner(Modifier.padding(SIDE).padding(top = 16.dp))
                CatalogueState.Failed -> {
                    Text(stringResource(R.string.webapps_catalogue_failed), style = Visor.type.label, color = Visor.colors.signal, modifier = Modifier.padding(horizontal = SIDE))
                    ActionPill(stringResource(R.string.try_again), model::browse, Modifier.padding(start = SIDE, top = 12.dp), quiet = true)
                }
                is CatalogueState.Loaded -> if (c.apps.isEmpty()) {
                    Text(stringResource(R.string.webapps_catalogue_none), style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(horizontal = SIDE))
                } else {
                    SheetBody {
                        Rows(c.apps) { app ->
                            val on = ui.apps.any { it.url == app.url }
                            RowFrame(app.name, onClick = null, sub = app.url, value = if (on) stringResource(R.string.webapps_on_glasses) else null) {
                                if (!on) ActionPill(stringResource(R.string.webapps_add), { model.addFromCatalogue(app) }, quiet = true, modifier = Modifier.padding(start = 12.dp))
                            }
                        }
                    }
                }
            }
            ui.note?.let { Footnote(stringResource(it), color = Visor.colors.signal) }
        }
    }
    if (adding) {
        var name by rememberSaveable { mutableStateOf("") }
        var url by rememberSaveable { mutableStateOf("https://") }
        VisorSheet({ adding = false }) {
            SheetTitle(stringResource(R.string.apps_webapp_add))
            SheetField(name, { name = it }, hint = stringResource(R.string.webapps_name), focus = true)
            Spacer(Modifier.height(10.dp))
            SheetField(url, { url = it }, hint = stringResource(R.string.webapps_url), keyboard = KeyboardType.Uri)
            Row(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 16.dp), horizontalArrangement = Arrangement.End) {
                ActionPill(stringResource(R.string.settings_save), {
                    model.add(name.trim(), url.trim())
                    adding = false
                }, enabled = Uri.parse(url.trim()).let { it.scheme == "https" && !it.host.isNullOrEmpty() })
            }
        }
    }
    removing?.let { app ->
        ConfirmSheet(app.name, app.url, stringResource(R.string.webapps_remove), onConfirm = { model.remove(app) }, onDismiss = { removing = null })
    }
}

/** A web app on the glasses: a globe where a phone app has its icon, its address and what it holds. */
@Composable
private fun WebAppRow(app: WebApp, sub: String, onClick: () -> Unit) {
    val colors = Visor.colors
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(colors.control), contentAlignment = Alignment.Center) {
            Icon(VisorIcons.Globe, null, Modifier.size(20.dp), tint = colors.textPrimary)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(app.name, style = Visor.type.body, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, style = Visor.type.label, color = colors.textSecondary, maxLines = lineLimit(2), overflow = TextOverflow.Ellipsis)
        }
        Icon(VisorIcons.Chevron, null, Modifier.padding(start = 8.dp).size(16.dp), tint = colors.textTertiary)
    }
}

/** Whether web apps open on the glasses may give the assistant tools. A change writes the glasses' configuration. */
@Composable
private fun ToolsRow(on: Boolean?, saving: Boolean, busy: ConfigBusy?, problem: String?, ready: Boolean, setTools: (Boolean) -> Unit) {
    Rows({
        ToggleRow(
            stringResource(R.string.webapps_tools), on == true, setTools,
            sub = when {
                saving && busy != null && busy != ConfigBusy.SENDING -> stringResource(R.string.webapps_saving_read)
                saving -> stringResource(R.string.webapps_saving_send)
                else -> stringResource(R.string.webapps_tools_sub)
            },
            busy = saving,
            locked = !ready || saving,
            problem = problem?.let { stringResource(R.string.webapps_bluetooth_failed, it) },
        )
    })
}

/**
 * One web app: what it may do, saved to the glasses in one go, and its removal. A save that has to read the glasses'
 * configuration first says so, because that takes a minute the first time.
 */
@Composable
private fun AppSheet(
    app: WebApp, sheet: AppSheetUi, ready: Boolean,
    save: (WebApp, Boolean, Set<Scope>) -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit,
) {
    val origin = app.url.webOrigin()
    val (access, scanning, saving, busy, problem) = sheet
    var scan by remember(app.key) { mutableStateOf(origin != null && origin in scanning) }
    var scopes by remember(app.key) { mutableStateOf(origin?.let { access[it] }.orEmpty()) }
    VisorSheet(onDismiss) {
        SheetTitle(app.name, origin ?: app.url)
        SheetBody {
            ToggleRow(
                stringResource(R.string.webapps_bluetooth), scan || scopes.isNotEmpty(), { scan = it },
                // Visor access travels over the scans, so they stay on with it.
                locked = scopes.isNotEmpty() || saving,
            )
            SectionLabel(stringResource(R.string.webapps_access))
            // Raw DataX stays with Developer mode's own clients.
            for (s in Scope.known - Scope.RAW) {
                ToggleRow(
                    s.nameRes?.let { stringResource(it) } ?: s.id, s in scopes,
                    { scopes = if (it) scopes + s else scopes - s },
                    locked = saving,
                )
            }
        }
        if (saving) {
            Row(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 12.dp)) {
                Spinner()
                Text(
                    stringResource(if (busy != ConfigBusy.SENDING) R.string.webapps_saving_read else R.string.webapps_saving_send),
                    style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 12.dp),
                )
            }
        }
        problem?.let { Footnote(stringResource(R.string.webapps_bluetooth_failed, it), color = Visor.colors.signal) }
        SheetAnswers(
            stringResource(R.string.settings_save),
            { save(app, scan, scopes) },
            stringResource(R.string.webapps_remove),
            onRemove,
            enabled = ready && origin != null && !saving,
        )
    }
}

@Composable
private fun scopeList(scopes: Set<Scope>): String =
    scopes.map { scope -> scope.nameRes?.let { stringResource(it) } ?: scope.id }.joinToString(", ")

/** What a web app's sheet shows of its access and of a save under way. */
private data class AppSheetUi(
    val access: Map<String, Set<Scope>>,
    val scanning: Set<String>,
    val saving: Boolean,
    val busy: ConfigBusy?,
    val problem: String?,
)
