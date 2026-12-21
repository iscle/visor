package com.macedonga.visor.presentation.features

import androidx.compose.foundation.layout.size
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.assistant.HearingState
import com.macedonga.visor.domain.usecase.HearingTest
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** What the hearing test shows: the step it is at. */
data class HearingTestUiState(val step: TestStep)

/** The hearing test's steps, from the first question to the correction on; [HearingTest] does them with the glasses. */
@HiltViewModel
class HearingTestViewModel @Inject constructor(private val test: HearingTest) : ViewModel(), HearingTestActions {
    private val _step = MutableStateFlow<TestStep>(TestStep.Who)
    val state: StateFlow<HearingTestUiState> = uiState(_step) { HearingTestUiState(_step.value) }

    private val levels = IntArray(HearingTest.TONES.size) { HearingTest.START_DBHL }
    private var testing = false

    // The tone last asked for: one asked for since is not played.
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
            val running = test.start()
            // Gone while the glasses got ready: the setup they started is stopped again.
            if (visit != visits) {
                if (running) test.stop()
                return@launch
            }
            if (!running) {
                _step.value = TestStep.Failed(R.string.hct_failed_start)
                return@launch
            }
            testing = true
            levels.fill(HearingTest.START_DBHL)
            show(0)
        }
    }

    /** Louder or quieter by one step, and play it again. */
    override fun nudge(up: Boolean) {
        val s = _step.value as? TestStep.Tone ?: return
        if (moving?.isActive == true) return
        val level = (s.level + if (up) HearingTest.STEP_DBHL else -HearingTest.STEP_DBHL).coerceIn(HearingState.MIN_DBHL, HearingState.MAX_DBHL)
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
            if (s.index + 1 < HearingTest.TONES.size) show(s.index + 1) else fit()
        }
    }

    override fun retry() {
        _step.value = TestStep.Ready
    }

    private fun show(index: Int, level: Int = HearingTest.START_DBHL) {
        if (!testing) return
        _step.value = TestStep.Tone(index, level)
        val ask = ++asked
        viewModelScope.launch {
            if (!test.tone(index, level) { ask == asked }) _step.value = TestStep.Failed(R.string.hct_failed_tone)
        }
    }

    /** Stop [index]'s tone, waited for; a refusal to stop is no failure. */
    private suspend fun silence(index: Int) {
        asked++
        test.tone(index, levels[index], on = false)
    }

    private fun fit() {
        _step.value = TestStep.Fitting
        val visit = visits
        viewModelScope.launch {
            val made = test.fit(levels)
            if (made) testing = false
            // Gone while the glasses fitted: leave hearing correction as it is.
            if (visit != visits) return@launch
            if (!made) {
                _step.value = TestStep.Failed(R.string.hct_failed_fit)
                return@launch
            }
            _step.value = when (test.turnOn()) {
                HearingTest.Correction.ON -> TestStep.Done
                HearingTest.Correction.ENABLE_FAILED -> TestStep.Saved(R.string.hc_refused_chip)
                HearingTest.Correction.REFUSED -> TestStep.Saved(R.string.cf_refused)
            }
        }
    }

    /** Each visit starts from the first question: the model outlives the screen. */
    fun enter() {
        visits++
        asked++
        levels.fill(HearingTest.START_DBHL)
        _step.value = TestStep.Who
    }

    /** Leaving mid-test stops the hearing app, as the Meta app does. */
    fun leave() {
        visits++
        asked++
        if (testing) {
            testing = false
            test.stop()
        }
    }

    override fun onCleared() = leave()

    companion object {
        const val RATING_NONE = 0
        const val RATING_MILD = 1
        const val RATING_SEVERE = 2
        const val RATING_IMPLANT = 3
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
