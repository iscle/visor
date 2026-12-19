package com.macedonga.visor.presentation.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.glasses.Mood
import com.macedonga.visor.domain.model.settings.CWW_KEY
import com.macedonga.visor.domain.model.settings.VOICE_KEY
import com.macedonga.visor.domain.model.settings.asBool
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.settings.components.ChoicePill
import com.macedonga.visor.presentation.settings.components.LocalBack
import com.macedonga.visor.presentation.settings.components.LocalHost
import com.macedonga.visor.presentation.settings.components.NavRow
import com.macedonga.visor.presentation.settings.components.SettingsHost
import com.macedonga.visor.presentation.settings.components.StoryWords
import com.macedonga.visor.presentation.settings.components.TextSheet
import com.macedonga.visor.presentation.settings.components.WidePill
import com.macedonga.visor.presentation.settings.components.shown
import com.macedonga.visor.presentation.stage.LightLook
import com.macedonga.visor.presentation.stage.LocalStage
import com.macedonga.visor.presentation.stage.StageCue
import com.macedonga.visor.presentation.stage.StoryPage
import com.macedonga.visor.presentation.stage.lookOf
import com.macedonga.visor.presentation.stage.nod
import com.macedonga.visor.presentation.stage.shake
import com.macedonga.visor.presentation.theme.Visor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Where a custom wake word enrolment is. */
sealed interface WakeStep {
    data object Phrase : WakeStep
    data class Take(val index: Int, val recording: Boolean = false, val missed: Boolean = false) : WakeStep
    data object Enrolling : WakeStep
    data class Enrolled(val phrase: String) : WakeStep

    /** [why] is the glasses' own words when they gave any, else [fallback]. */
    data class Failed(val why: String?, val fallback: Int) : WakeStep
}

/** The enrolment on the stage: the phrase, three takes, the glasses' answer. */
@Composable
fun WakeWordScreen(model: WakeWordViewModel = hiltViewModel()) = SettingsHost(seeThrough = true) {
    val step by model.step.collectAsStateWithLifecycle()
    val phrase by model.phrase.collectAsStateWithLifecycle()
    val level by model.level.collectAsStateWithLifecycle()
    val stage = LocalStage.current
    val host = LocalHost.current
    val colors = Visor.colors
    var editing by remember { mutableStateOf(false) }
    DisposableEffect(model) {
        model.enter()
        onDispose { model.leave() }
    }

    val cue = remember { StageCue() }
    val take = step as? WakeStep.Take
    val recording = take?.recording == true
    cue.yaw = if (take != null) FRONT_YAW else 0f
    cue.orbit = step == WakeStep.Enrolling
    cue.source = if (recording) "front" else null
    cue.inward = true
    cue.level = if (recording) 0.25f + 0.75f * level else 0f
    val look = when {
        recording -> LightLook(colors.lightNeutral, colors.lightWarm, level = 0.85f, spread = 1f, breathSeconds = 2.4f, breathDepth = 0.15f)
        step == WakeStep.Enrolling -> lookOf(Mood.SEARCHING, colors).copy(breathSeconds = 2.2f)
        step is WakeStep.Failed -> lookOf(Mood.FAR, colors)
        else -> lookOf(Mood.CONNECTED, colors)
    }
    // A take that came back with nothing, a take that counted, the end either way.
    val beat = when (val s = step) {
        is WakeStep.Take -> if (s.missed) "missed-${s.index}" else "take-${s.index}"
        else -> s::class.simpleName.orEmpty()
    }
    LaunchedEffect(beat) {
        when (val s = step) {
            is WakeStep.Take -> when {
                s.missed -> {
                    host.haptics.error()
                    stage.light.flicker()
                    stage.pose.shake()
                }
                s.index > 0 && !s.recording -> {
                    host.haptics.tick(0.7f)
                    stage.pose.nod()
                }
            }
            is WakeStep.Enrolled -> {
                host.haptics.connected()
                stage.light.flash()
                delay(400)
                stage.pose.nod()
            }
            is WakeStep.Failed -> {
                host.haptics.error()
                stage.light.flicker()
                stage.pose.shake()
            }
            else -> Unit
        }
    }

    StoryPage(
        stringResource(R.string.ww_title), cue, look, if (take != null) 1f else 0.85f, step,
        key = { it::class to (it as? WakeStep.Take)?.index },
    ) { shown ->
        WakeStepContent(shown, phrase, model) { editing = true }
    }
    if (editing) {
        TextSheet(
            stringResource(R.string.ww_phrase), phrase, onSave = model::setPhrase, onDismiss = { editing = false },
            hint = "Hey Jarvis", valid = { WakeWordViewModel.validPhrase(it) },
        )
    }
}

@Composable
private fun WakeStepContent(step: WakeStep, phrase: String, model: WakeWordViewModel, edit: () -> Unit) {
    val back = LocalBack.current
    // The step that is shown, not the newest: a take keeps its own words while the next one comes in.
    val current by model.step.collectAsStateWithLifecycle()
    when (step) {
        WakeStep.Phrase -> {
            val phase by model.phase.collectAsStateWithLifecycle()
            val state by model.settingsState.collectAsStateWithLifecycle()
            val linked = phase == AssistantPhase.LISTENING || phase == AssistantPhase.THINKING || phase == AssistantPhase.SPEAKING
            val on = (state.stored[CWW_KEY] ?: model.value(CWW_KEY))?.let { asBool(it) } == true
            StoryWords(stringResource(R.string.ww_phrase_title), null)
            Box(Modifier.padding(top = 20.dp)) {
                ChoicePill(phrase.ifEmpty { stringResource(R.string.ww_phrase) }, edit)
            }
            // The glasses use a custom phrase only in en_US.
            if (model.value(VOICE_KEY)?.startsWith("en_US") != true) {
                Text(stringResource(R.string.ww_english), style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(top = 12.dp))
            }
            val host = LocalHost.current
            // The headset fallback records with the phone's microphone permission: ask before the first take (#175).
            val context = LocalContext.current
            val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { model.begin() }
            val begin = { if (Need.MIC.granted(context)) model.begin() else askMic.launch(Manifest.permission.RECORD_AUDIO) }
            Row(Modifier.padding(top = 28.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (on) {
                    WidePill(stringResource(R.string.ww_turn_off), model::turnOff, quiet = true, enabled = host.ready && CWW_KEY !in state.pending)
                    Spacer(Modifier.width(12.dp))
                }
                WidePill(stringResource(R.string.ww_continue), begin, Modifier.weight(1f), enabled = linked && WakeWordViewModel.validPhrase(phrase))
            }
            when (phase) {
                AssistantPhase.OFF -> R.string.ww_no_link
                AssistantPhase.WAITING -> R.string.settings_locked
                else -> null
            }?.let { Text(stringResource(it), style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(top = 12.dp)) }
        }
        is WakeStep.Take -> {
            val live = (current as? WakeStep.Take)?.takeIf { it.index == step.index } ?: step
            val count = stringResource(R.string.ww_take_count, live.index + 1, WakeWordViewModel.TAKES)
            TakeDots(live.index, Modifier.padding(bottom = 14.dp).clearAndSetSemantics { contentDescription = count })
            StoryWords(
                stringResource(R.string.ww_take_title, phrase),
                when {
                    live.recording -> stringResource(R.string.ww_listening)
                    live.missed -> stringResource(R.string.ww_missed)
                    else -> null
                },
            ) {
                WidePill(stringResource(R.string.ww_record), model::record, Modifier.fillMaxWidth(), enabled = !live.recording)
            }
        }
        WakeStep.Enrolling -> StoryWords(stringResource(R.string.ww_enrolling), null)
        is WakeStep.Enrolled -> StoryWords(stringResource(R.string.ww_done_title), stringResource(R.string.ww_done_body, step.phrase)) {
            WidePill(stringResource(R.string.done), back, Modifier.fillMaxWidth())
        }
        is WakeStep.Failed -> StoryWords(stringResource(R.string.ww_failed_title), step.why ?: stringResource(step.fallback)) {
            WidePill(stringResource(R.string.try_again), model::retry, Modifier.fillMaxWidth())
        }
    }
}

/** Three takes: done ones white, the rest grey. */
@Composable
private fun TakeDots(done: Int, modifier: Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (k in 0 until WakeWordViewModel.TAKES) {
            val fill by animateColorAsState(if (k < done) Color.White else Visor.colors.control, tween(300), label = "dot")
            Box(Modifier.size(width = 22.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(fill))
        }
    }
}

/** The pair faces the viewer square on while it listens: rest is -24 degrees. */
private const val FRONT_YAW = 24f

/**
 * The custom wake word's row on the Meta AI page. The glasses' own switch says whether there is one (they set it when
 * an enrolment takes); the phrase is what Visor kept from that enrolment, if it saw the answer.
 */
@Composable
fun WakeWordRow(onClick: () -> Unit, model: WakeWordViewModel = hiltViewModel()) {
    val enrolled by model.enrolled.collectAsStateWithLifecycle()
    val state by model.settingsState.collectAsStateWithLifecycle()
    val on = (state.stored[CWW_KEY] ?: model.value(CWW_KEY))?.let { asBool(it) }
    val value = when (on) {
        true -> enrolled ?: stringResource(R.string.ww_on)
        false -> stringResource(R.string.settings_not_set)
        null -> enrolled ?: stringResource(R.string.settings_not_set)
    }
    NavRow(VisorIcons.Mic, stringResource(R.string.ww_title), value, onClick = onClick, onCard = true)
}
