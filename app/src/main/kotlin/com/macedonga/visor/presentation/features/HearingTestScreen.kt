package com.macedonga.visor.presentation.features

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.assistant.Ear
import com.macedonga.visor.domain.model.assistant.HearingState
import com.macedonga.visor.domain.model.glasses.GlassesStatus
import com.macedonga.visor.domain.usecase.HearingTest
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.components.ChoicePill
import com.macedonga.visor.presentation.components.LocalBack
import com.macedonga.visor.presentation.components.RoundIcon
import com.macedonga.visor.presentation.components.StoryWords
import com.macedonga.visor.presentation.components.WidePill
import com.macedonga.visor.presentation.settings.components.LocalHost
import com.macedonga.visor.presentation.settings.components.SettingsHost
import com.macedonga.visor.presentation.stage.LightLook
import com.macedonga.visor.presentation.stage.LocalStage
import com.macedonga.visor.presentation.stage.StageCue
import com.macedonga.visor.presentation.stage.StoryPage
import com.macedonga.visor.presentation.stage.look
import com.macedonga.visor.presentation.stage.nod
import com.macedonga.visor.presentation.stage.shake
import com.macedonga.visor.presentation.theme.Visor
import kotlinx.coroutines.delay

/** Where the hearing test is. */
sealed interface TestStep {
    data object Who : TestStep

    /** The answer means hearing correction is not for this person. */
    data class NotFor(val why: Int) : TestStep
    data object Ready : TestStep
    data object Starting : TestStep
    data class Tone(val index: Int, val level: Int) : TestStep
    data object Fitting : TestStep
    data object Done : TestStep

    /** The profile is made, but the glasses did not start hearing correction with it. */
    data class Saved(val why: Int) : TestStep
    data class Failed(val why: Int) : TestStep
}

/** The hearing test on the stage: the pair turns to the ear under test. */
@Composable
fun HearingTestScreen(model: HearingTestViewModel = hiltViewModel()) = SettingsHost(seeThrough = true) {
    val ui by model.state.collectAsStateWithLifecycle()
    val step = ui.step
    val stage = LocalStage.current
    val host = LocalHost.current
    val colors = Visor.colors
    DisposableEffect(model) {
        model.enter()
        onDispose { model.leave() }
    }

    val cue = remember { StageCue() }
    val tone = step as? TestStep.Tone
    val ear = tone?.let { if (it.index < HearingTest.TONES_PER_EAR) Ear.LEFT else Ear.RIGHT }
    cue.yaw = when (ear) {
        Ear.LEFT -> LEFT_EAR_YAW
        Ear.RIGHT -> RIGHT_EAR_YAW
        null -> 0f
    }
    cue.orbit = step == TestStep.Starting || step == TestStep.Fitting
    cue.source = when (ear) {
        Ear.LEFT -> "temple_l"
        Ear.RIGHT -> "temple_r"
        null -> null
    }
    cue.inward = false
    cue.level = tone?.let { 0.3f + 0.7f * (it.level - HearingState.MIN_DBHL) / (HearingState.MAX_DBHL - HearingState.MIN_DBHL).toFloat() } ?: 0f
    val look = when (step) {
        is TestStep.Tone -> LightLook(colors.lightNeutral, colors.lightWarm, level = 0.9f, spread = 1f, breathSeconds = 1.6f, breathDepth = 0.3f)
        TestStep.Starting, TestStep.Fitting -> GlassesStatus.SEARCHING.look(colors).copy(breathSeconds = 2.2f)
        is TestStep.Failed, is TestStep.Saved, is TestStep.NotFor -> GlassesStatus.FAR.look(colors)
        else -> GlassesStatus.CONNECTED.look(colors)
    }
    val moment = step::class
    LaunchedEffect(moment) {
        when (step) {
            TestStep.Done -> {
                host.haptics.connected()
                stage.light.flash()
                delay(400)
                stage.pose.nod()
            }
            is TestStep.Failed, is TestStep.Saved -> {
                host.haptics.error()
                stage.light.flicker()
                stage.pose.shake()
            }
            else -> Unit
        }
    }

    // During the tones the pair comes closer, so the temple and its sound fill the stage.
    StoryPage(
        stringResource(R.string.hct_title), cue, look, if (tone != null) 1f else 0.8f, step,
        key = { it::class to (it as? TestStep.Tone)?.index },
    ) { shown ->
        TestStepContent(shown, model)
    }
}

@Composable
internal fun TestStepContent(step: TestStep, model: HearingTestActions) {
    val back = LocalBack.current
    when (step) {
        TestStep.Who -> {
            StoryWords(stringResource(R.string.hct_who_title), stringResource(R.string.hct_who_body))
            Text(stringResource(R.string.hct_question), style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(top = 24.dp, bottom = 10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((rating, words) in listOf(
                    HearingTestViewModel.RATING_MILD to R.string.hct_rating_mild,
                    HearingTestViewModel.RATING_NONE to R.string.hct_rating_none,
                    HearingTestViewModel.RATING_SEVERE to R.string.hct_rating_severe,
                    HearingTestViewModel.RATING_IMPLANT to R.string.hct_rating_implant,
                )) ChoicePill(stringResource(words)) { model.answer(rating) }
            }
        }
        is TestStep.NotFor -> StoryWords(stringResource(R.string.hct_not_title), stringResource(step.why)) {
            WidePill(stringResource(R.string.done), back, Modifier.fillMaxWidth())
        }
        TestStep.Ready -> StoryWords(stringResource(R.string.hct_ready_title), stringResource(R.string.hct_ready_body)) {
            WidePill(stringResource(R.string.hct_begin), model::begin, Modifier.fillMaxWidth())
        }
        TestStep.Starting -> StoryWords(stringResource(R.string.hct_starting), null)
        is TestStep.Tone -> ToneControls(step, model)
        TestStep.Fitting -> StoryWords(stringResource(R.string.hct_fitting), null)
        is TestStep.Saved -> StoryWords(stringResource(R.string.hct_saved_title), stringResource(step.why)) {
            WidePill(stringResource(R.string.done), back, Modifier.fillMaxWidth())
        }
        TestStep.Done -> StoryWords(stringResource(R.string.hct_done_title), stringResource(R.string.hct_done_body)) {
            WidePill(stringResource(R.string.done), back, Modifier.fillMaxWidth())
        }
        is TestStep.Failed -> StoryWords(stringResource(R.string.hct_failed_title), stringResource(step.why)) {
            WidePill(stringResource(R.string.try_again), model::retry, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun ToneControls(s: TestStep.Tone, model: HearingTestActions) {
    val perEar = HearingTest.TONES_PER_EAR
    val last = s.index == perEar * 2 - 1
    Text(stringResource(if (s.index < perEar) R.string.hct_left else R.string.hct_right), style = Visor.type.label, color = Visor.colors.textSecondary)
    Text(stringResource(R.string.hct_tone, s.index % perEar + 1, perEar), style = Visor.type.title, color = Visor.colors.textPrimary, modifier = Modifier.padding(top = 4.dp))
    if (s.index == 0) Text(stringResource(R.string.hct_tone_body), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.fillMaxWidth().padding(vertical = 22.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        RoundIcon(VisorIcons.Minus, stringResource(R.string.hct_quieter), { model.nudge(up = false) }, size = 68.dp, background = Visor.colors.control)
        LevelDots(s.level, Modifier.padding(horizontal = 24.dp))
        RoundIcon(VisorIcons.Plus, stringResource(R.string.hct_louder), { model.nudge(up = true) }, size = 68.dp, background = Visor.colors.control)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (s.level < HearingState.MAX_DBHL) {
            WidePill(stringResource(R.string.hct_cant_hear), model::loudest, quiet = true)
            Spacer(Modifier.width(8.dp))
        }
        WidePill(stringResource(if (last) R.string.hct_finish else R.string.hct_next), model::next, Modifier.weight(1f))
    }
}

/** The tone's level as a column of steps, the lit ones up to where it is. */
@Composable
private fun LevelDots(level: Int, modifier: Modifier) {
    val steps = (HearingState.MAX_DBHL - HearingState.MIN_DBHL) / HearingTest.STEP_DBHL + 1
    val lit = (level - HearingState.MIN_DBHL) / HearingTest.STEP_DBHL + 1
    val words = stringResource(R.string.hct_level, level)
    Column(modifier.semantics { contentDescription = words },verticalArrangement = Arrangement.spacedBy(3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        for (k in steps downTo 1) {
            val on = k <= lit
            Box(Modifier.size(width = (10 + k * 2).dp, height = 3.dp).clip(RoundedCornerShape(2.dp)).background(if (on) Color.White else Visor.colors.control))
        }
    }
}

// The pair rests at -24 degrees; these show the left temple, then the right, to the viewer.
private const val LEFT_EAR_YAW = -46f
private const val RIGHT_EAR_YAW = 70f
