package com.macedonga.visor.domain.repository.assistant

import com.macedonga.visor.domain.model.assistant.CorrectionTone
import com.macedonga.visor.domain.model.assistant.Ear
import com.macedonga.visor.domain.model.assistant.FocusStyle
import com.macedonga.visor.domain.model.assistant.HearingMode
import com.macedonga.visor.domain.model.assistant.HearingState
import com.macedonga.visor.domain.model.assistant.Thresholds
import kotlinx.coroutines.flow.StateFlow

/** Conversation focus and hearing correction on the glasses. */
interface HearingRepository {
    val state: StateFlow<HearingState>

    /** Start conversation focus now, in [style] when given. */
    fun start(style: FocusStyle?)

    /** Start hearing correction, or with [test] the hearing test that makes its profile. */
    fun startCorrection(test: Boolean = false)
    fun stop()

    /** Wait for the glasses to run [mode]: true once they do, false on a refusal or after [ms]. */
    suspend fun awaitRunning(mode: HearingMode, ms: Long = 5_000L): Boolean

    /** Wait for the hearing app to stop, or [ms]. */
    suspend fun awaitStopped(ms: Long = 5_000L)

    /** Play one test tone in [ear] at [dbHl] (10 to 70), or stop it; true once the glasses say they played it. */
    suspend fun playTone(ear: Ear, hz: Int, dbHl: Int, on: Boolean = true): Boolean

    /** Give the glasses both ears' thresholds; true once they made the profile from them. */
    suspend fun fit(left: Thresholds, right: Thresholds): Boolean

    /** HearingRepository correction's sound, applied at once while it runs. */
    fun tuneCorrection(tone: CorrectionTone)

    /** Carry on after a pause. */
    fun resume()
}
