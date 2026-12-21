package com.macedonga.visor.domain.usecase

import com.macedonga.visor.domain.model.assistant.Ear
import com.macedonga.visor.domain.model.assistant.HearingAppState
import com.macedonga.visor.domain.model.assistant.HearingMode
import com.macedonga.visor.domain.model.assistant.HearingRefusal
import com.macedonga.visor.domain.repository.assistant.HearingRepository
import com.macedonga.visor.domain.model.assistant.Thresholds
import com.macedonga.visor.domain.repository.settings.FeatureRepository
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The hearing test with the glasses: their correction set up for it, four tones an ear from 40 dB HL in 5 dB steps,
 * the levels heard fitted into a correction, and that correction turned on. The steps on the screen are the caller's.
 */
class HearingTest @Inject constructor(private val hearing: HearingRepository, private val features: FeatureRepository) {
    // One tone at a time, 600 ms after the last; stop the old one first or the glasses refuse the next.
    private val tones = Mutex()

    /** Sets the glasses up for the test; false when they did not get there in time. */
    suspend fun start(): Boolean {
        hearing.startCorrection(test = true)
        return hearing.awaitRunning(HearingMode.CORRECTION_SETUP, START_MS)
    }

    fun stop() = hearing.stop()

    /**
     * Plays tone [index] at [level], or stops it; false when the glasses refused. [stillWanted] is asked once it is
     * this tone's turn: a tone asked for again since is not played.
     */
    suspend fun tone(index: Int, level: Int, on: Boolean = true, stillWanted: () -> Boolean = { true }): Boolean = tones.withLock {
        if (!stillWanted()) return@withLock true
        val (ear, hz) = TONES[index]
        hearing.playTone(ear, hz, level, on).also { if (it) delay(BETWEEN_MS) }
    }

    /** Fits a correction to the [levels] heard, one a tone; true when the glasses made it. */
    suspend fun fit(levels: IntArray): Boolean {
        // Tone 1 is practice; tone 4, 1 kHz again, is the one sent.
        fun ear(from: Int) = Thresholds(at1k = levels[from + 3], at2k = levels[from + 1], at4k = levels[from + 2])
        val made = hearing.fit(ear(0), ear(TONES_PER_EAR))
        if (made) features.hearingTested()
        return made
    }

    /** Turns the fitted correction on, from the test's setup; what came of it. */
    suspend fun turnOn(): Correction {
        val now = hearing.state.value
        val on = (now.mode == HearingMode.CORRECTION && now.run == HearingAppState.ON) || run {
            hearing.stop()
            hearing.awaitStopped()
            hearing.startCorrection()
            hearing.awaitRunning(HearingMode.CORRECTION, START_MS)
        }
        return when {
            on -> Correction.ON
            hearing.state.value.refusal == HearingRefusal.ENABLE_FAILED -> Correction.ENABLE_FAILED
            else -> Correction.REFUSED
        }
    }

    /** A fitted correction, turned on or why not. */
    enum class Correction { ON, ENABLE_FAILED, REFUSED }

    companion object {
        const val TONES_PER_EAR = 4
        const val START_DBHL = 40
        const val STEP_DBHL = 5
        private const val BETWEEN_MS = 600L
        private const val START_MS = 10_000L

        /** Each tone's ear and pitch, in the order played. */
        val TONES = listOf(Ear.LEFT, Ear.RIGHT).flatMap { ear -> listOf(1000, 2000, 4000, 1000).map { ear to it } }
    }
}
