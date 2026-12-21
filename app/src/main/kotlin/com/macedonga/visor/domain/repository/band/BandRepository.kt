package com.macedonga.visor.domain.repository.band

import com.macedonga.visor.domain.model.band.BandGesture
import com.macedonga.visor.domain.model.band.BandOutcome
import com.macedonga.visor.domain.model.band.BandState
import com.macedonga.visor.domain.model.band.ShareState
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** The Neural Band's link. */
interface BandRepository {
    /** True while the band stays on the phone and the Display reaches it through the relay. */
    val shared: StateFlow<Boolean>

    /** Where sharing is, and why it stopped on its own. */
    val shareState: StateFlow<ShareState>
    val gestures: SharedFlow<BandGesture>
    val state: StateFlow<BandState>

    /**
     * Shares the band between the phone and the Display, or stops: shared, the band stays on the phone, where apps get
     * its gestures and buzz it at once, and the Display reaches it through the phone as on Meta's relay lease.
     */
    fun share(on: Boolean)

    /** Have the band's gestures come here: the band is taken from the Display for as long as it lasts. */
    fun startLesson()
    fun endLesson()

    /** A buzz the wearer cannot miss: done once sent, unless the band answers with an error. */
    suspend fun vibrate(): BandOutcome

    /** A buzz of [millis] at [amplitude], 1 to 255. */
    suspend fun vibrate(millis: Long, amplitude: Int): BandOutcome

    /**
     * Puts the band on the [left] or the right wrist and reads it back, three tries a second apart.
     * The wrist shown changes only with the band's answer.
     */
    suspend fun setWrist(left: Boolean): BandOutcome
}
