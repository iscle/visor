package com.macedonga.visor.presentation.log

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.util.runSuspendCatching
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.components.ConfirmSheet
import com.macedonga.visor.presentation.components.Footnote
import com.macedonga.visor.presentation.components.MONO
import com.macedonga.visor.presentation.components.RoundIcon
import com.macedonga.visor.presentation.components.cardItems
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.theme.Visor
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

private val FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")

/** The log as one card of lines, opened at the end: what matters is what just happened. */
@Composable
fun EventLogScreen(model: EventLogViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val ui by model.state.collectAsStateWithLifecycle()
    val lines = ui.lines
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var clearing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (lines.isNotEmpty()) list.scrollToItem(lines.size + 1) }
    val create =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) scope.launch {
                runSuspendCatching { model.save(uri) }.onFailure { model.note("Could not save the log: ${it.message}") }
            }
        }

    SettingsPage(
        stringResource(R.string.settings_event_log),
        light = 0.3f,
        list = list,
        actions = {
            RoundIcon(
                VisorIcons.Download,
                stringResource(R.string.event_log_save),
                { create.launch("visor-log-${LocalDateTime.now().format(FILE_TIME)}.txt") })
            RoundIcon(VisorIcons.Share, stringResource(R.string.event_log_share), {
                scope.launch {
                    runSuspendCatching {
                        share(
                            context,
                            model.file(),
                            model.head()
                        )
                    }.onFailure { model.note("Could not share the log: ${it.message}") }
                }
            })
            RoundIcon(
                VisorIcons.Trash,
                stringResource(R.string.event_log_clear),
                { clearing = true })
        },
        sheet = {
            if (clearing) {
                ConfirmSheet(
                    stringResource(R.string.event_log_clear_title),
                    null,
                    stringResource(R.string.event_log_clear),
                    onConfirm = { model.clear() },
                    onDismiss = { clearing = false },
                )
            }
        },
    ) {
        if (lines.isEmpty()) item(key = "empty") { Footnote(stringResource(R.string.event_log_empty)) }
        // Keyed by place: the same line can come twice.
        cardItems(lines.withIndex().toList(), { it.index }) { LogRow(it.value) }
    }
}

/** `HH:mm:ss.SSS  what happened`: the time in the margin, a failure in the signal colour. */
@Composable
private fun LogRow(line: String) {
    val colors = Visor.colors
    val time = line.substringBefore("  ", "")
    val text = line.substringAfter("  ", line)
    val failed = text.startsWith("Warning") || text.contains(
        "failed",
        ignoreCase = true
    ) || text.contains("crashed")
    Row(Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(
            time.dropLast(4),
            style = MONO,
            color = colors.textTertiary,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .widthIn(min = 56.dp)
                .padding(top = 3.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text,
            style = Visor.type.label,
            color = if (failed) colors.signal else colors.textPrimary
        )
    }
}

/** The log for mail or chat. */
private fun share(context: Context, file: File, head: String) {
    val intent = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.settings_event_log))
        .putExtra(Intent.EXTRA_TEXT, head)
        .putExtra(
            Intent.EXTRA_STREAM,
            FileProvider.getUriForFile(context, context.packageName + ".files", file)
        )
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, null))
}
