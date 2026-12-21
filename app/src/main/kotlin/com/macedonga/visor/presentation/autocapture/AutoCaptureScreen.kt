package com.macedonga.visor.presentation.autocapture

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.media.AutoCapture
import com.macedonga.visor.domain.model.media.AutoCaptureMode
import com.macedonga.visor.domain.model.media.AutoCaptureProblem
import com.macedonga.visor.domain.model.media.AutoCaptureRequest
import com.macedonga.visor.presentation.components.Footnote
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.components.SIDE
import com.macedonga.visor.presentation.components.ValueRow
import com.macedonga.visor.presentation.components.WidePill
import com.macedonga.visor.presentation.settings.components.SettingsPage

/** Autocapture: the glasses take photos and clips by themselves until it is stopped. */
@Composable
fun AutoCaptureScreen(model: AutoCaptureViewModel = hiltViewModel()) {
    val ui by model.state.collectAsStateWithLifecycle()
    SettingsPage(stringResource(R.string.autocapture_title)) {
        item(key = "state") {
            Column {
                val session = ui.session
                if (session == AutoCapture.Off) {
                    Rows(
                        { ValueRow(stringResource(R.string.autocapture_lifestyle), null, onClick = { model.start(AutoCaptureMode.LIFESTYLE) }, sub = stringResource(R.string.autocapture_lifestyle_sub), busy = ui.busy) },
                        { ValueRow(stringResource(R.string.autocapture_workout), null, onClick = { model.start(AutoCaptureMode.WORKOUT) }, sub = stringResource(R.string.autocapture_workout_sub), busy = ui.busy) },
                    )
                } else {
                    val paused = session is AutoCapture.Paused
                    Footnote(stringResource(if (paused) R.string.autocapture_paused else R.string.autocapture_on))
                    Row(Modifier.padding(horizontal = SIDE).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        WidePill(stringResource(if (paused) R.string.notes_resume else R.string.notes_pause), { model.pause(!paused) }, Modifier.weight(1f), quiet = true, enabled = !ui.busy)
                        WidePill(stringResource(R.string.notes_stop), model::stop, Modifier.weight(1f), enabled = !ui.busy)
                    }
                }
                when (val request = ui.request) {
                    AutoCaptureRequest.Idle, AutoCaptureRequest.Busy -> Unit
                    is AutoCaptureRequest.Failed -> Footnote(
                        when (val p = request.problem) {
                            AutoCaptureProblem.NotConnected -> stringResource(R.string.autocapture_not_connected)
                            AutoCaptureProblem.NoAnswer -> stringResource(R.string.autocapture_no_answer)
                            is AutoCaptureProblem.Refused -> stringResource(R.string.autocapture_refused, p.why)
                        },
                    )
                }
                Footnote(stringResource(R.string.autocapture_how))
            }
        }
    }
}
