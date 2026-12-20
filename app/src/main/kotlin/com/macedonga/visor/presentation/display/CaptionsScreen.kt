package com.macedonga.visor.presentation.display

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.display.CaptionLine
import com.macedonga.visor.domain.model.display.CaptionsChoice
import com.macedonga.visor.domain.model.display.CaptionsMode
import com.macedonga.visor.domain.model.display.CaptionsPhase
import com.macedonga.visor.domain.model.display.PackStep
import com.macedonga.visor.domain.model.display.PackTrouble
import com.macedonga.visor.domain.model.display.PackWork
import com.macedonga.visor.domain.model.display.packFeature
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.common.rememberHaptics
import com.macedonga.visor.presentation.components.ChoiceSheet
import com.macedonga.visor.presentation.components.PillsRow
import com.macedonga.visor.presentation.components.RoundIcon
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.components.SectionLabel
import com.macedonga.visor.presentation.components.ValueRow
import com.macedonga.visor.presentation.components.WidePill
import com.macedonga.visor.presentation.components.row
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.theme.Visor
import com.macedonga.visor.util.shareText
import com.macedonga.visor.util.sizeWords
import java.text.DateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Captions and translation on the Display: what and in which languages, then what the glasses hear, turn by turn. */
@Composable
fun CaptionsScreen(model: CaptionsViewModel = hiltViewModel()) {
    val ui by model.state.collectAsStateWithLifecycle()
    val ready = ui.glasses.link == LinkState.READY
    val feature = packFeature(ui.choice.mode, ui.choice.self, ui.choice.heard)
    LaunchedEffect(feature, ready) { if (ready) model.lookForPacks(feature) }
    var picking by remember { mutableStateOf<Side?>(null) }
    val haptics = rememberHaptics()
    val context = LocalContext.current
    val list = rememberLazyListState()
    // The session before, which after a restart comes from the phone's files.
    val before =
        ui.saved.lastOrNull { it.session != ui.captions.session }?.lines ?: ui.captions.earlier
    val last = ui.captions.lines.lastOrNull()
    // Follow the newest turn, unless the transcript was scrolled back to read.
    LaunchedEffect(ui.captions.lines.size, last?.text) {
        val info = list.layoutInfo
        val end = info.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
        if (end >= info.totalItemsCount - 3) list.animateScrollToItem(info.totalItemsCount - 1)
    }
    SettingsPage(
        stringResource(R.string.captions_title),
        list = list,
        actions = {
            if (before.isNotEmpty() || ui.captions.lines.isNotEmpty()) RoundIcon(
                VisorIcons.Share,
                stringResource(R.string.captions_share),
                { share(context, before, ui.captions.lines) })
        },
        sheet = {
            CaptionsBar(
                ready = ready,
                phase = ui.captions.phase,
                refusal = ui.captions.refusal,
                pack = PackView(
                    feature in ui.installed,
                    ui.offers[feature]?.size,
                    ui.work.takeIf { it is PackWork.Working || (it is PackWork.Failed && it.feature == feature) }),
                onGet = { haptics.done(); model.install(feature) },
                onCancel = { model.cancelInstall() },
                onStart = {
                    haptics.done(); model.start(
                    ui.choice.mode,
                    ui.choice.self,
                    ui.choice.heard
                )
                },
                onStop = { haptics.toggle(); model.stop() },
            )
            picking?.let { side ->
                // A translation is between two languages: the other side's is not offered.
                val taken = if (side == Side.SELF) ui.choice.other else ui.choice.self
                ChoiceSheet(
                    stringResource(side.title(ui.choice.mode)),
                    languageOptions().filter { ui.choice.mode == CaptionsMode.CAPTIONS || it.first != taken },
                    if (side == Side.SELF) ui.choice.self else ui.choice.other,
                    {
                        model.choose(
                            if (side == Side.SELF) ui.choice.copy(self = it) else ui.choice.copy(
                                other = it
                            )
                        )
                    },
                    { picking = null },
                )
            }
        },
    ) {
        item(key = "choice") {
            Rows(
                row {
                    PillsRow(
                        stringResource(R.string.captions_mode),
                        listOf(
                            CaptionsMode.CAPTIONS to stringResource(R.string.captions_mode_captions),
                            CaptionsMode.TRANSLATION to stringResource(R.string.captions_mode_translation)
                        ),
                        ui.choice.mode,
                        { m ->
                            val other =
                                if (m == CaptionsMode.TRANSLATION && ui.choice.other == ui.choice.self) LANGUAGES.first { it != ui.choice.self } else ui.choice.other
                            model.choose(ui.choice.copy(mode = m, other = other))
                        },
                    )
                },
                row {
                    ValueRow(
                        stringResource(Side.SELF.title(ui.choice.mode)),
                        languageName(ui.choice.self),
                        { picking = Side.SELF })
                },
                if (ui.choice.mode == CaptionsMode.TRANSLATION) row {
                    ValueRow(
                        stringResource(R.string.captions_other),
                        languageName(ui.choice.other),
                        { picking = Side.OTHER })
                } else null,
            )
        }
        if (before.isNotEmpty()) {
            item(key = "earlier-label") {
                SectionLabel(
                    DateUtils.formatSameDayTime(
                        before.first().time,
                        System.currentTimeMillis(),
                        DateFormat.MEDIUM,
                        DateFormat.SHORT
                    ).toString()
                )
            }
            items(before, key = { "earlier-" + it.id }) { line ->
                Turn(
                    line.text,
                    line.source,
                    current = false
                )
            }
        }
        if (ui.captions.lines.isNotEmpty() || ui.captions.phase == CaptionsPhase.LIVE) {
            item(key = "heard") { SectionLabel(stringResource(R.string.captions_heard)) }
        }
        if (ui.captions.lines.isEmpty() && ui.captions.phase == CaptionsPhase.LIVE) {
            item(key = "listening") {
                Turn(
                    stringResource(R.string.captions_listening),
                    null,
                    current = false
                )
            }
        }
        items(ui.captions.lines, key = { "line-" + it.id }) { line ->
            Turn(
                line.text,
                line.source,
                current = line === last && ui.captions.phase == CaptionsPhase.LIVE
            )
        }
        item(key = "foot") { Spacer(Modifier.height(BAR_ROOM)) }
    }
}

private enum class Side { SELF, OTHER }

private fun Side.title(mode: CaptionsMode): Int = when {
    this == Side.OTHER -> R.string.captions_other
    mode == CaptionsMode.CAPTIONS -> R.string.captions_language
    else -> R.string.captions_self
}

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

/** Plain text, one turn per line as `HH:mm  said`, a translation on the line under it; a blank line between the sessions. */
private fun share(context: Context, before: List<CaptionLine>, now: List<CaptionLine>) {
    val text = listOf(before, now).filter { it.isNotEmpty() }.joinToString("\n\n") { lines ->
        lines.joinToString("\n") { line ->
            val time = CLOCK.format(Instant.ofEpochMilli(line.time).atZone(ZoneId.systemDefault()))
            if (line.source == null) "$time  ${line.text}" else "$time  ${line.source}\n${line.text}"
        }
    }
    shareText(context, text)
}

/** One turn: the newest one bright while the glasses listen, what was said under a translation. */
@Composable
private fun Turn(text: String, source: String?, current: Boolean) {
    val colors = Visor.colors
    Column(Modifier
        .fillMaxWidth()
        .padding(horizontal = 32.dp, vertical = 8.dp)) {
        Text(
            text,
            style = Visor.type.body,
            color = if (current) colors.textPrimary else colors.textSecondary
        )
        if (source != null) Text(
            source,
            style = Visor.type.label,
            color = colors.textTertiary,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

/** At the foot of the page, over a fade: whether the glasses are captioning, and Start or Stop. */
@Composable
private fun CaptionsBar(
    ready: Boolean,
    phase: CaptionsPhase,
    refusal: Int?,
    pack: PackView,
    onGet: () -> Unit,
    onCancel: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val work = pack.work
    val context = LocalContext.current
    val (line, bad) = when {
        work is PackWork.Working -> stringResource(
            when (work.step) {
                PackStep.DOWNLOADING -> R.string.language_downloading
                PackStep.SENDING -> R.string.language_sending
                PackStep.INSTALLING -> R.string.captions_installing
            },
        ) + (if (work.total > 0) " · ${sizeWords(context, work.done)} / ${
            sizeWords(
                context,
                work.total
            )
        }" else "") to false

        !ready -> stringResource(R.string.connect_first) to false
        phase == CaptionsPhase.LIVE -> stringResource(R.string.captions_live) to false
        work is PackWork.Failed -> when (work.trouble) {
            PackTrouble.NO_PACK -> stringResource(R.string.captions_no_pack)
            PackTrouble.NO_SPACE -> stringResource(
                R.string.captions_no_space,
                sizeWords(context, work.bytes)
            )

            PackTrouble.DOWNLOAD -> stringResource(R.string.captions_download_stopped)
            PackTrouble.GLASSES -> stringResource(R.string.captions_not_installed)
        } to true

        refusal != null && phase == CaptionsPhase.IDLE -> refusalWords(refusal) to true
        else -> null to false
    }
    val busy =
        ready && work !is PackWork.Working && (phase == CaptionsPhase.STARTING || phase == CaptionsPhase.STOPPING)
    ToolBar(line, bad, busy) {
        when {
            work is PackWork.Working -> WidePill(
                stringResource(R.string.cancel),
                onCancel,
                Modifier.fillMaxWidth(),
                quiet = true
            )

            !ready -> Unit
            phase == CaptionsPhase.IDLE && !pack.installed -> Row(
                horizontalArrangement = Arrangement.spacedBy(
                    10.dp
                )
            ) {
                WidePill(
                    stringResource(R.string.captions_start_anyway),
                    onStart,
                    Modifier.weight(1f),
                    quiet = true
                )
                WidePill(
                    pack.size?.let {
                        stringResource(
                            R.string.captions_get_size,
                            sizeWords(context, it)
                        )
                    } ?: stringResource(R.string.language_download),
                    onGet, Modifier.weight(1f),
                )
            }

            phase == CaptionsPhase.LIVE -> WidePill(
                stringResource(R.string.captions_stop),
                onStop,
                Modifier.fillMaxWidth(),
                quiet = true
            )

            else -> WidePill(
                stringResource(R.string.captions_start),
                onStart,
                Modifier.fillMaxWidth()
            )
        }
    }
}

/** Whether this phone sent the choice's pack, how big Meta's is, and a download or send under way. */
private data class PackView(val installed: Boolean, val size: Long?, val work: PackWork?)

/** The card's line: the language, or the two of a translation. */
@Composable
fun captionsSummary(choice: CaptionsChoice): String =
    if (choice.mode == CaptionsMode.CAPTIONS) languageName(choice.self)
    else stringResource(
        R.string.captions_pair,
        languageName(choice.other),
        languageName(choice.self)
    )

private fun languageName(code: String): String =
    Locale.forLanguageTag(code).let {
        it.getDisplayLanguage(Locale.getDefault())
            .replaceFirstChar { c -> c.titlecase(Locale.getDefault()) }
    }

private fun languageOptions(): List<Triple<String, String, String?>> =
    LANGUAGES.map { Triple(it, languageName(it), null) }.sortedBy { it.second }

// The languages the Display's Captions app lists.
private val LANGUAGES = listOf(
    "en",
    "es",
    "it",
    "fr",
    "de",
    "pt",
    "zh",
    "ja",
    "ko",
    "hi",
    "te",
    "bn",
    "nl",
    "tl",
    "gu",
    "pa",
    "kn",
    "ml",
    "da",
    "fi",
    "sv",
    "ru",
    "vi",
    "tr",
    "he",
    "pl",
    "hu",
    "cs",
    "hr",
    "el",
    "ms",
    "ta",
    "mr",
    "ar",
    "id",
    "th",
    "ur",
)
