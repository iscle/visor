package com.macedonga.visor.presentation.findmy

import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.glasses.RingPhase
import com.macedonga.visor.presentation.components.Footnote
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.components.SIDE
import com.macedonga.visor.presentation.components.ValueRow
import com.macedonga.visor.presentation.components.WidePill
import com.macedonga.visor.presentation.components.row
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.theme.Visor
import java.util.Locale
import kotlin.math.roundToInt

/** Where the phone last had the glasses, and a sound to find them by. */
@Composable
fun FindMyScreen(model: FindMyViewModel = hiltViewModel()) {
    val ui by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    SettingsPage(stringResource(R.string.findmy_title)) {
        item(key = "place") {
            val place = ui.place
            Column {
                if (place == null) {
                    Footnote(stringResource(R.string.findmy_nowhere))
                } else {
                    val time = DateUtils.formatDateTime(context, place.at, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
                    Rows(
                        row {
                            ValueRow(
                                stringResource(if (place.connected) R.string.findmy_with_phone else R.string.findmy_left, time), null,
                                sub = place.accuracyM?.let { stringResource(R.string.findmy_accuracy, it.roundToInt()) },
                                onClick = {
                                    val geo = String.format(Locale.ROOT, "geo:0,0?q=%.6f,%.6f", place.lat, place.lng)
                                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, geo.toUri())) }
                                },
                            )
                        },
                    )
                    Footnote(stringResource(R.string.findmy_open_map) + " · " + stringResource(R.string.findmy_kept))
                }
            }
        }
        item(key = "sound") {
            Column(Modifier.padding(horizontal = SIDE).padding(top = 24.dp)) {
                // Glasses without the find-my sound get no button that could only fail.
                if (!ui.soundable) {
                    Text(stringResource(R.string.findmy_unsupported), style = Visor.type.label, color = Visor.colors.textSecondary)
                    return@Column
                }
                val ringing = ui.ring == RingPhase.RINGING
                WidePill(
                    stringResource(if (ringing) R.string.findmy_stop else R.string.findmy_play),
                    { if (ringing) model.stop() else model.ring() },
                    quiet = ringing,
                    busy = ui.ring == RingPhase.ASKING || ui.ring == RingPhase.STOPPING,
                    enabled = ui.ring != RingPhase.UNSUPPORTED,
                )
                ringWords(ui.ring, ui.connected)?.let { (words, warn) ->
                    Text(stringResource(words), style = Visor.type.label, color = if (warn) Visor.colors.signal else Visor.colors.textSecondary, modifier = Modifier.padding(top = 10.dp))
                }
            }
        }
    }
}

private fun ringWords(ring: RingPhase, connected: Boolean): Pair<Int, Boolean>? = when (ring) {
    RingPhase.RINGING -> R.string.findmy_ringing to false
    RingPhase.QUEUED -> R.string.findmy_queued to false
    RingPhase.UNSUPPORTED -> R.string.findmy_unsupported to true
    RingPhase.REFUSED -> R.string.findmy_refused to true
    RingPhase.FAILED -> R.string.findmy_failed to true
    RingPhase.NOT_CONNECTED -> R.string.findmy_away to true
    else -> if (!connected) R.string.findmy_away to false else null
}
