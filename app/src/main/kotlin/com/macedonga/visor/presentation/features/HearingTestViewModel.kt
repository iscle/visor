package com.macedonga.visor.presentation.features

import androidx.compose.foundation.layout.size
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.assistant.Ear
import com.macedonga.visor.domain.model.assistant.HearingAppState
import com.macedonga.visor.domain.model.assistant.HearingMode
import com.macedonga.visor.domain.model.assistant.HearingRefusal
import com.macedonga.visor.domain.model.assistant.HearingState
import com.macedonga.visor.domain.model.assistant.Thresholds
import com.macedonga.visor.domain.repository.assistant.HearingRepository
import com.macedonga.visor.domain.repository.settings.FeatureRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The hearing test: four tones an ear from 40 dB HL in 5 dB steps; the last 1 kHz one counts. */
/** What the hearing test shows: the step it is at. */
data class HearingTestUiState(val step: TestStep)

@HiltViewModel
class HearingTestViewModel @Inject constructor(private val hearing: HearingRepository, private val features: FeatureRepository) : ViewModel(), HearingTestActions {
    private val _step = MutableStateFlow<TestStep>(TestStep.Who)
    val state: StateFlow<HearingTestUiState> = uiState(_step) { HearingTestUiState(_step.value) }

    private val levels = IntArray(TONES.size) { START_DBHL }
    private var testing = false

    // One tone at a time, 600 ms after the last answer; stop the old one first or the glasses refuse the next.
    private val tones = Mutex()
    private var asked = 0
    private var visits = 0
    private var moving: Job? = null

    override fun answer(rating: Int) {
        _step.value = when (rating) {
            RATING_MILD -> TestStep.Ready
            RATING_NONE -> TestStep.NotFor(R.string.hct_not_none)
            RATING_SEVERE -> TestStep.NotFor(R.string.hct_not_severe)
            else -> TestStep.NotFor(R.string.hct_not_implant)
        }
    }

    override fun begin() {
        if (_step.value != TestStep.Ready) return
        _step.value = TestStep.Starting
        val visit = visits
        viewModelScope.launch {
            hearing.startCorrection(test = true)
            val running = hearing.awaitRunning(HearingMode.CORRECTION_SETUP, START_MS)
            // Gone while the glasses got ready: the setup they started is stopped again.
            if (visit != visits) {
                if (running) hearing.stop()
                return@launch
            }
            if (!running) {
                _step.value = TestStep.Failed(R.string.hct_failed_start)
                return@launch
            }
            testing = true
            levels.fill(START_DBHL)
            show(0)
        }
    }

    /** Louder or quieter by one step, and play it again. */
    override fun nudge(up: Boolean) {
        val s = _step.value as? TestStep.Tone ?: return
        if (moving?.isActive == true) return
        val level = (s.level + if (up) STEP_DBHL else -STEP_DBHL).coerceIn(HearingState.MIN_DBHL, HearingState.MAX_DBHL)
        if (level != s.level) show(s.index, level)
    }

    /** Can't hear it: the loudest, played again. */
    override fun loudest() {
        val s = _step.value as? TestStep.Tone ?: return
        if (moving?.isActive == true || s.level == HearingState.MAX_DBHL) return
        show(s.index, HearingState.MAX_DBHL)
    }

    override fun next() {
        val s = _step.value as? TestStep.Tone ?: return
        if (moving?.isActive == true) return
        levels[s.index] = s.level
        moving = viewModelScope.launch {
            silence(s.index)
            if (s.index + 1 < TONES.size) show(s.index + 1) else fit()
        }
    }

    override fun retry() {
        _step.value = TestStep.Ready
    }

    private fun show(index: Int, level: Int = START_DBHL) {
        if (!testing) return
        _step.value = TestStep.Tone(index, level)
        val ask = ++asked
        viewModelScope.launch {
            tones.withLock {
                if (ask != asked) return@withLock
                val (ear, hz) = TONES[index]
                if (hearing.playTone(ear, hz, level)) delay(BETWEEN_MS) else _step.value = TestStep.Failed(R.string.hct_failed_tone)
            }
        }
    }

    /** Stop [index]'s tone, waited for; a refusal to stop is no failure. */
    private suspend fun silence(index: Int) {
        asked++
        tones.withLock {
            val (ear, hz) = TONES[index]
            if (hearing.playTone(ear, hz, levels[index], on = false)) delay(BETWEEN_MS)
        }
    }

    private fun fit() {
        _step.value = TestStep.Fitting
        val visit = visits
        viewModelScope.launch {
            // Tone 1 is practice; tone 4, 1 kHz again, is the one sent.
            fun ear(from: Int) = Thresholds(at1k = levels[from + 3], at2k = levels[from + 1], at4k = levels[from + 2])
            val made = hearing.fit(ear(0), ear(TONES_PER_EAR))
            if (made) {
                testing = false
                features.hearingTested()
            }
            // Gone while the glasses fitted: leave hearing correction as it is.
            if (visit != visits) return@launch
            if (!made) {
                _step.value = TestStep.Failed(R.string.hct_failed_fit)
                return@launch
            }
            val now = hearing.state.value
            val on = (now.mode == HearingMode.CORRECTION && now.run == HearingAppState.ON) || run {
                hearing.stop()
                hearing.awaitStopped()
                hearing.startCorrection()
                hearing.awaitRunning(HearingMode.CORRECTION, START_MS)
            }
            _step.value = if (on) TestStep.Done
            else TestStep.Saved(if (hearing.state.value.refusal == HearingRefusal.ENABLE_FAILED) R.string.hc_refused_chip else R.string.cf_refused)
        }
    }

    /** Each visit starts from the first question: the model outlives the screen. */
    fun enter() {
        visits++
        asked++
        levels.fill(START_DBHL)
        _step.value = TestStep.Who
    }

    /** Leaving mid-test stops the hearing app, as the Meta app does. */
    fun leave() {
        visits++
        asked++
        if (testing) {
            testing = false
            hearing.stop()
        }
    }

    override fun onCleared() = leave()

    companion object {
        const val RATING_NONE = 0
        const val RATING_MILD = 1
        const val RATING_SEVERE = 2
        const val RATING_IMPLANT = 3
        const val TONES_PER_EAR = 4
        private const val START_DBHL = 40
        const val STEP_DBHL = 5
        private const val BETWEEN_MS = 600L
        private const val START_MS = 10_000L
        private val TONES = listOf(Ear.LEFT, Ear.RIGHT).flatMap { ear -> listOf(1000, 2000, 4000, 1000).map { ear to it } }
    }
}

/** What the test's steps can do, for the parts of the screen that show them. */
interface HearingTestActions {
    fun answer(rating: Int)
    fun begin()
    fun nudge(up: Boolean)
    fun loudest()
    fun next()
    fun retry()
}
