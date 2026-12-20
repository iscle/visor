package com.macedonga.visor.presentation.reminders

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.assistant.Reminder
import com.macedonga.visor.domain.model.assistant.ReminderSync
import com.macedonga.visor.presentation.components.ActionPill
import com.macedonga.visor.presentation.components.Footnote
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.components.SIDE
import com.macedonga.visor.presentation.components.SheetAnswers
import com.macedonga.visor.presentation.components.SheetBody
import com.macedonga.visor.presentation.components.SheetField
import com.macedonga.visor.presentation.components.SheetTitle
import com.macedonga.visor.presentation.components.TimeSheet
import com.macedonga.visor.presentation.components.ToggleRow
import com.macedonga.visor.presentation.components.ValueRow
import com.macedonga.visor.presentation.components.VisorSheet
import com.macedonga.visor.presentation.components.WidePill
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.theme.Visor
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** A reminder being written: [id] null for a new one. */
private data class Draft(val id: String?, val title: String, val date: LocalDate?, val minute: Int, val done: Boolean = false)

private enum class Step { TEXT, DATE, TIME }

// An edit lasts while Android keeps the app's state, as after the process was let go in the background.
private val DraftSaver = listSaver<Draft?, Any?>(
    save = { d -> if (d == null) emptyList() else listOf(d.id, d.title, d.date?.toEpochDay(), d.minute, d.done) },
    restore = { l -> if (l.isEmpty()) null else Draft(l[0] as String?, l[1] as String, (l[2] as Long?)?.let(LocalDate::ofEpochDay), l[3] as Int, l[4] as Boolean) },
)

/** The reminders, which ring on the phone and the glasses, and Meta's copy of them. */
@Composable
fun RemindersScreen(model: RemindersViewModel = hiltViewModel()) {
    val ui by model.state.collectAsStateWithLifecycle()
    val exact by model.exact.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refreshExact() }
    var draft by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf<Draft?>(null) }
    var step by rememberSaveable { mutableStateOf(Step.TEXT) }
    val context = LocalContext.current
    val now = System.currentTimeMillis()

    SettingsPage(
        stringResource(R.string.reminders_title),
        sheet = {
            draft?.let { d ->
                when (step) {
                    Step.TEXT -> Editor(d, { draft = it }, { step = it }, onDone = {
                        // What was typed stays, done or not.
                        d.id?.let { id ->
                            if (d.title.isNotBlank()) model.save(id, d.title, d.date?.let { day -> atOf(day, d.minute) })
                            model.setDone(id, !d.done)
                        }
                        draft = null
                    }, onDelete = {
                        d.id?.let(model::delete)
                        draft = null
                    }, onSave = {
                        model.save(d.id, d.title, d.date?.let { day -> atOf(day, d.minute) })
                        draft = null
                    }, onDismiss = { draft = null })
                    Step.DATE -> DateSheet(d.date ?: LocalDate.now(), { draft = d.copy(date = it); step = Step.TEXT }, { step = Step.TEXT })
                    // A time with no day is the next time the clock shows it.
                    Step.TIME -> TimeSheet(d.minute, { m ->
                        val today = LocalDate.now()
                        draft = d.copy(minute = m, date = d.date ?: if (atOf(today, m) > System.currentTimeMillis()) today else today.plusDays(1))
                    }, { step = Step.TEXT })
                }
            }
        },
    ) {
        item(key = "list") {
            Column {
                if (ui.reminders.isEmpty()) {
                    Footnote(stringResource(R.string.reminders_none))
                } else {
                    Rows(*ui.reminders.map { r ->
                        @Composable {
                            ValueRow(
                                r.title, r.at?.let { DateUtils.getRelativeDateTimeString(context, it, DateUtils.MINUTE_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, 0).toString() },
                                onClick = { draft = draftOf(r); step = Step.TEXT },
                                sub = when {
                                    r.done -> stringResource(R.string.reminders_done_sub)
                                    r.at != null && r.at!! <= now -> stringResource(R.string.reminders_past)
                                    else -> null
                                },
                                dim = r.done || !r.ahead(now) && r.at != null,
                            )
                        }
                    }.toTypedArray())
                }
                WidePill(stringResource(R.string.reminders_new), {
                    val next = LocalTime.now().plusHours(1).withMinute(0)
                    draft = Draft(null, "", LocalDate.now().let { if (next.hour == 0) it.plusDays(1) else it }, next.hour * 60)
                    step = Step.TEXT
                }, Modifier.padding(horizontal = SIDE).padding(top = 20.dp))
                Footnote(stringResource(R.string.reminders_how))
                if (!exact) {
                    Rows({
                        ValueRow(stringResource(R.string.reminders_exact), null, sub = stringResource(R.string.reminders_exact_sub), onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + context.packageName)))
                            }
                        })
                    })
                }
            }
        }
        item(key = "meta") {
            Column(Modifier.padding(top = 20.dp)) {
                Rows({
                    ToggleRow(
                        stringResource(R.string.reminders_on_meta), ui.onMeta, model::setOnMeta,
                        sub = when (ui.sync) {
                            ReminderSync.OFF -> null
                            ReminderSync.SAVED -> stringResource(R.string.reminders_meta_saved)
                            ReminderSync.WAITING -> stringResource(R.string.reminders_meta_waiting)
                            ReminderSync.NO_ACCOUNT -> stringResource(R.string.reminders_meta_no_account)
                        },
                    )
                })
                Footnote(stringResource(R.string.reminders_meta_how))
            }
        }
    }
}

@Composable
private fun Editor(
    d: Draft,
    change: (Draft) -> Unit,
    go: (Step) -> Unit,
    onDone: () -> Unit,
    onDelete: () -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    VisorSheet(onDismiss) {
        SheetTitle(stringResource(if (d.id == null) R.string.reminders_new else R.string.reminders_edit))
        SheetField(d.title, { change(d.copy(title = it.take(TITLE_MAX))) }, hint = stringResource(R.string.reminders_hint), focus = d.id == null)
        Row(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            val at = d.date?.let { atOf(it, d.minute) }
            ActionPill(at?.let { DateUtils.formatDateTime(context, it, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL or DateUtils.FORMAT_SHOW_WEEKDAY) }
                ?: stringResource(R.string.reminders_no_time), { go(Step.DATE) }, quiet = true)
            ActionPill(at?.let { DateUtils.formatDateTime(context, it, DateUtils.FORMAT_SHOW_TIME) } ?: stringResource(R.string.reminders_set_time), { go(Step.TIME) }, quiet = true)
            if (d.date != null) ActionPill(stringResource(R.string.reminders_clear_time), { change(d.copy(date = null)) }, quiet = true)
        }
        if (d.id != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionPill(stringResource(if (d.done) R.string.reminders_not_done else R.string.reminders_done), onDone, quiet = true)
                ActionPill(stringResource(R.string.reminders_delete), onDelete, quiet = true)
                Spacer(Modifier.weight(1f))
            }
        }
        SheetAnswers(stringResource(R.string.settings_save), onSave, stringResource(R.string.cancel), onDismiss, enabled = d.title.isNotBlank())
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateSheet(day: LocalDate, onSet: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    // The picker counts in UTC midnights.
    val picker = rememberDatePickerState(initialSelectedDateMillis = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    VisorSheet(onDismiss) {
        SheetBody { DatePicker(picker, title = null, headline = null, showModeToggle = false, colors = DatePickerDefaults.colors(containerColor = Visor.colors.surface)) }
        SheetAnswers(stringResource(R.string.adv_set), {
            picker.selectedDateMillis?.let { onSet(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) } ?: onDismiss()
        }, stringResource(R.string.cancel), onDismiss)
    }
}

private fun draftOf(r: Reminder): Draft {
    val at = r.at?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()) }
    return Draft(r.id, r.title, at?.toLocalDate(), at?.let { it.hour * 60 + it.minute } ?: (9 * 60), r.done)
}

private fun atOf(day: LocalDate, minute: Int): Long =
    day.atTime(minute / 60 % 24, minute % 60).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

// Meta's app cuts a title for the glasses at 255 bytes.
private const val TITLE_MAX = 200
