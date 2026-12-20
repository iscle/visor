package com.macedonga.visor.presentation.notes

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.assistant.NoteAsk
import com.macedonga.visor.domain.model.assistant.NoteState
import com.macedonga.visor.domain.model.assistant.VoiceNote
import com.macedonga.visor.presentation.components.ActionPill
import com.macedonga.visor.presentation.components.Footnote
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.components.SIDE
import com.macedonga.visor.presentation.components.SectionLabel
import com.macedonga.visor.presentation.components.SheetTitle
import com.macedonga.visor.presentation.components.TextSheet
import com.macedonga.visor.presentation.components.ValueRow
import com.macedonga.visor.presentation.components.VisorSheet
import com.macedonga.visor.presentation.components.WidePill
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.theme.Visor
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement

/** The glasses' voice notes, written down on the phone and summed up by the wearer's own model. */
@Composable
fun VoiceNotesScreen(model: VoiceNotesViewModel = hiltViewModel()) {
    val ui by model.state.collectAsStateWithLifecycle()
    // By id, so a turn of the phone keeps the open note.
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val recording = ui.notes.firstOrNull { it.state == NoteState.RECORDING || it.state == NoteState.PAUSED }

    SettingsPage(
        stringResource(R.string.notes_title),
        sheet = {
            ui.notes.firstOrNull { it.id == open }?.let { n ->
                if (renaming) {
                    TextSheet(stringResource(R.string.notes_rename), n.title, { model.rename(n.id, it); renaming = false }, { renaming = false })
                } else {
                    NoteSheet(n, onRename = { renaming = true }, onRetry = { model.summarize(n.id) }, onDelete = { model.delete(n.id); open = null }, onDismiss = { open = null })
                }
            }
        },
    ) {
        item(key = "record") {
            Column {
                if (recording == null) {
                    WidePill(stringResource(R.string.notes_start), model::start, Modifier.padding(horizontal = SIDE).padding(top = 8.dp), enabled = ui.ask == NoteAsk.IDLE || ui.ask == NoteAsk.NO_ANSWER || ui.ask == NoteAsk.NOT_CONNECTED)
                } else {
                    val paused = recording.state == NoteState.PAUSED
                    Row(Modifier.padding(horizontal = SIDE).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        WidePill(stringResource(if (paused) R.string.notes_resume else R.string.notes_pause), { model.pause(!paused) }, Modifier.weight(1f), quiet = true)
                        WidePill(stringResource(R.string.notes_stop), model::stop, Modifier.weight(1f), enabled = ui.ask != NoteAsk.STOPPING)
                    }
                }
                Footnote(
                    when (ui.ask) {
                        NoteAsk.STARTING -> stringResource(R.string.notes_starting)
                        NoteAsk.STOPPING -> stringResource(R.string.notes_stopping)
                        NoteAsk.NO_ANSWER -> stringResource(R.string.notes_no_answer)
                        NoteAsk.NOT_CONNECTED -> stringResource(R.string.notes_not_connected)
                        NoteAsk.IDLE -> if (recording != null) recording.transcript.lines().lastOrNull { it.isNotBlank() } ?: stringResource(R.string.notes_listening)
                            else stringResource(R.string.notes_how)
                    },
                )
            }
        }
        item(key = "list") {
            Column(Modifier.padding(top = 12.dp)) {
                val done = ui.notes.filter { it.id != recording?.id }
                if (done.isEmpty()) {
                    Footnote(stringResource(R.string.notes_none))
                } else {
                    Rows(*done.map { n ->
                        @Composable {
                            ValueRow(
                                n.title.ifBlank { stringResource(R.string.notes_untitled) },
                                DateUtils.getRelativeTimeSpanString(n.startedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
                                onClick = { open = n.id },
                                sub = when (n.state) {
                                    NoteState.SUMMARIZING -> stringResource(R.string.notes_summarizing)
                                    NoteState.FAILED -> stringResource(R.string.notes_failed)
                                    else -> if (n.transcript.isBlank()) stringResource(R.string.notes_nothing_heard) else n.summary.lineSequence().firstOrNull()?.take(120)
                                },
                                busy = n.state == NoteState.SUMMARIZING,
                            )
                        }
                    }.toTypedArray())
                }
            }
        }
    }
}

@Composable
private fun NoteSheet(n: VoiceNote, onRename: () -> Unit, onRetry: () -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    VisorSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            SheetTitle(
                n.title.ifBlank { stringResource(R.string.notes_untitled) },
                when {
                    n.state == NoteState.FAILED -> listOfNotNull(stringResource(R.string.notes_failed), n.problem).joinToString(": ")
                    n.transcript.isBlank() && n.state == NoteState.DONE -> stringResource(R.string.notes_nothing_heard)
                    else -> null
                },
            )
            SelectionContainer {
                Column {
                    if (n.summary.isNotBlank()) Body(n.summary)
                    if (n.actions.isNotEmpty()) {
                        SectionLabel(stringResource(R.string.notes_actions))
                        Body(n.actions.joinToString("\n") { "• $it" })
                    }
                    if (n.transcript.isNotBlank()) {
                        SectionLabel(stringResource(R.string.notes_transcript))
                        Body(n.transcript)
                    }
                }
            }
            Row(Modifier.padding(horizontal = SIDE).padding(top = 20.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionPill(stringResource(R.string.notes_rename), onRename)
                if (n.state == NoteState.FAILED || n.state == NoteState.DONE && n.transcript.isNotBlank()) ActionPill(stringResource(R.string.notes_summarize_again), onRetry, quiet = true)
                ActionPill(stringResource(R.string.notes_delete), onDelete, quiet = true)
            }
        }
    }
}

@Composable
private fun Body(text: String) =
    Text(text, style = Visor.type.body, color = Visor.colors.textPrimary, modifier = Modifier.padding(horizontal = SIDE).padding(bottom = 8.dp))
