package com.macedonga.visor.domain.repository.assistant

import com.macedonga.visor.domain.model.assistant.WakeWordResult
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** Enrolls a wake word of the wearer's own on the glasses. */
interface WakeWordRepository {
    /** Every answer the glasses give, also one that comes after [enroll] stopped waiting. */
    val results: SharedFlow<WakeWordResult>

    /** Open an enrolment session for [phrase]; the id it returns closes it again. Null without a link. */
    suspend fun begin(phrase: String): String?

    /** How loud the voice is in the recording under way, 0 to 1; 0 between recordings. */
    val level: StateFlow<Float>

    /**
     * Record one sample on the glasses' microphone, up to [ms] long, as 16 kHz 16-bit mono PCM with the silence around
     * it cut; null when nothing was said or nothing came. The glasses stream it to the phone, as the Meta app takes it.
     * Some pairs open that stream and send next to no audio: after such a take the samples come from the glasses'
     * microphone as a Bluetooth headset, when they are one to this phone.
     */
    suspend fun record(ms: Long = 3_000L): ByteArray?

    /** Send the phrase and its recordings (16 kHz 16-bit mono PCM); the glasses' answer, or null after three minutes. */
    suspend fun enroll(phrase: String, clips: List<ByteArray>): WakeWordResult?

    /** Close the session; false when the close could not go out. */
    suspend fun end(session: String): Boolean
}
