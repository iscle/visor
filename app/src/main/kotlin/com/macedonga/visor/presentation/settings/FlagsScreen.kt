package com.macedonga.visor.presentation.settings

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.settings.ConfigBusy
import com.macedonga.visor.domain.model.settings.ConfigNote
import com.macedonga.visor.domain.model.settings.McType
import com.macedonga.visor.domain.model.settings.McValue
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.components.ActionPill
import com.macedonga.visor.presentation.components.Footnote
import com.macedonga.visor.presentation.components.RoundIcon
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.components.SIDE
import com.macedonga.visor.presentation.components.SearchField
import com.macedonga.visor.presentation.components.SectionLabel
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.components.SheetBody
import com.macedonga.visor.presentation.components.SheetTitle
import com.macedonga.visor.presentation.components.Spinner
import com.macedonga.visor.presentation.components.ToggleRow
import com.macedonga.visor.presentation.components.ValueRow
import com.macedonga.visor.presentation.components.VisorSheet
import com.macedonga.visor.presentation.components.cardItems

/** Meta's server-side switches (MobileConfig) on the glasses, one by one. */
@Composable
fun FlagsScreen(model: FlagsViewModel = hiltViewModel()) {
    val ui by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val ready = ui.glasses.link == LinkState.READY
    val idle = ready && ui.config.busy == null
    var pending by remember { mutableStateOf(mapOf<String, McValue>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var details by remember { mutableStateOf<String?>(null) }
    // Whatever the glasses already hold is not a change.
    val changes = pending.filter { (k, v) -> ui.config.values[k] != v }
    fun value(name: String) = changes[name] ?: ui.config.values[name]
    val checked = ui.notes.keys.filter { ui.config.params[it]?.type == McType.BOOL }
        .groupBy { ui.notes.getValue(it).product }
        .toSortedMap(compareBy<String>({ PRODUCT_ORDER.indexOf(it).let { i -> if (i < 0) PRODUCT_ORDER.size else i } }, { it }))
    val needle = query.trim().lowercase().replace(' ', '_')
    val found = if (needle.length >= 2) ui.config.params.values.filter { it.type == McType.BOOL && needle in it.name }.map { it.name }.sorted() else null

    SettingsPage(
        stringResource(R.string.settings_flags),
        light = 0.3f,
        actions = {
            if (ui.config.busy != null) Spinner(Modifier.padding(horizontal = 13.dp))
            else if (ready && ui.config.params.isNotEmpty()) RoundIcon(VisorIcons.Refresh, stringResource(R.string.advanced_read_again), { model.read(asked = true) })
        },
        sheet = {
            details?.let { n ->
                VisorSheet({ details = null }) { SheetBody { SheetTitle(n, ui.notes[n]?.let { listOfNotNull(it.does, it.change).joinToString(" ") }) } }
            }
        },
    ) {
        item(key = "state") {
            Column {
                ui.config.readAt?.let { at ->
                    val time = DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
                    Rows({ ValueRow(stringResource(R.string.flags_last_read), time, onClick = null, dense = true) })
                }
                ui.config.busy?.let { Footnote(busyText(it)) }
                ui.config.note?.let { Footnote(noteText(it)) }
                if (!ready) Footnote(stringResource(R.string.settings_connect_to_change))
            }
        }
        if (ui.config.params.isEmpty()) {
            item(key = "read") {
                Row(Modifier.padding(horizontal = SIDE).padding(top = 14.dp)) {
                    ActionPill(stringResource(R.string.flags_read), { model.read(asked = true) }, enabled = idle)
                }
            }
        } else {
            for ((product, names) in checked) {
                item(key = "product:$product") { SectionLabel(product.replaceFirstChar { it.titlecase(LocalLocale.current.platformLocale) }) }
                cardItems(names.sorted(), { "c:$it" }) { n ->
                    ToggleRow(n.substringAfter('.'), value(n) == McValue.Bool(true), { on -> pending = pending + (n to McValue.Bool(on)) }, onLongClick = { details = n }, keyLine = n, dense = true)
                }
            }
            item(key = "all") {
                Column {
                    SectionLabel(stringResource(R.string.flags_all))
                    SearchField(query, { query = it }, stringResource(R.string.flags_search), Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp))
                    if (found != null) {
                        if (found.isEmpty()) Footnote(stringResource(R.string.nothing_found))
                        Rows(found.take(SHOWN)) { n ->
                            ToggleRow(n.substringAfter('.'), value(n) == McValue.Bool(true), { on -> pending = pending + (n to McValue.Bool(on)) }, onLongClick = { details = n }, keyLine = n, dense = true)
                        }
                        if (found.size > SHOWN) Footnote(pluralStringResource(R.plurals.flags_more, found.size - SHOWN, found.size - SHOWN))
                    }
                }
            }
            if (changes.isNotEmpty()) {
                item(key = "changes") {
                    Column {
                        SectionLabel(stringResource(R.string.flags_to_send))
                        Rows(changes.keys.toList()) { k ->
                            ValueRow(k, stringResource(if (changes[k] == McValue.Bool(true)) R.string.sum_on else R.string.sum_off), onClick = null, dense = true)
                        }
                        Row(Modifier.padding(horizontal = SIDE).padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ActionPill(stringResource(R.string.flags_send), { model.apply(changes) }, enabled = idle)
                            ActionPill(stringResource(R.string.flags_discard), { pending = emptyMap() }, quiet = true)
                        }
                    }
                }
            }
            if (ui.config.baseline != null) {
                item(key = "baseline") {
                    Row(Modifier.padding(horizontal = SIDE).padding(top = 28.dp)) {
                        ActionPill(stringResource(R.string.flags_restore), { pending = emptyMap(); model.restore() }, quiet = true, enabled = idle)
                    }
                }
            }
        }
    }
}

@Composable
private fun busyText(b: ConfigBusy) = stringResource(
    when (b) {
        ConfigBusy.READING -> R.string.flags_busy_reading
        ConfigBusy.READING_FULL -> R.string.flags_busy_reading_full
        ConfigBusy.SENDING -> R.string.features_sending
    },
)

@Composable
private fun noteText(n: ConfigNote) = when (n.kind) {
    ConfigNote.Kind.NOT_READ -> stringResource(R.string.flags_note_not_read)
    ConfigNote.Kind.SENT -> stringResource(R.string.flags_note_sent)
    ConfigNote.Kind.RESENT -> stringResource(R.string.flags_note_resent)
    ConfigNote.Kind.NOT_SENT -> stringResource(R.string.flags_note_not_sent, n.why)
}

private const val SHOWN = 60

// Which glasses a param is for, as its namespace says; the firmware is one image for all of them.
private val PRODUCT_ORDER = listOf("glasses", "Ray-Ban Meta", "Oakley", "Ray-Ban Display", "neural band", "Meta AI app", "iPhone app")
