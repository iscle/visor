package com.macedonga.visor.domain.model.assistant

import com.macedonga.visor.domain.model.settings.Feature

/** Where the hearing app is on the glasses. */
enum class HearingAppState(val number: Long) {
    UNKNOWN(0), ON(1), PAUSED(2), PAUSED_BY_USER(4), OFF(3);

    val paused: Boolean get() = this == PAUSED || this == PAUSED_BY_USER

    companion object {
        fun of(n: Long) = entries.firstOrNull { it.number == n } ?: UNKNOWN
    }
}

/** What the hearing app runs: conversation focus, hearing correction, or the hearing test that sets it up. */
enum class HearingMode(val number: Long) {
    UNSET(0), FOCUS(1), CORRECTION(2), CORRECTION_SETUP(3), CORRECTION_FITTING(4), CORRECTION_NARROW(10);

    companion object {
        fun of(n: Long) = entries.firstOrNull { it.number == n } ?: UNSET
    }
}

enum class Ear(val side: Long) { LEFT(1), RIGHT(2) }

/** One ear's hearing test: the quietest level heard at 1, 2 and 4 kHz, in dB HL. */
data class Thresholds(val at1k: Int, val at2k: Int, val at4k: Int)

/** Hearing correction's sound: amplification, sharpness and balance (-3 to 3, balance negative to the left), and the louder-places style. */
data class CorrectionTone(val volume: Int = 0, val sharpness: Int = 0, val balance: Int = 0, val noisy: Boolean = false)

/** Why the glasses paused or ended it, as they report it. */
enum class HearingCause(val number: Long) {
    NONE(0), PHONE_CALL(1), MUSIC(2), LIVE_STREAMING(3), STREAMING_AUDIO(4), CAPTURING_VIDEO(5), THERMAL(7), SHUTDOWN(8), TIMEOUT(9), CRASH(10);

    companion object {
        fun of(n: Long) = entries.firstOrNull { it.number == n } ?: NONE
    }
}

/** Why the glasses refused to start it. */
enum class HearingRefusal(val number: Long) {
    UNKNOWN(0), NUX_REQUIRED(1), FREE_TRIAL_ENDED(2), SUBSCRIPTION_EXPIRED(3), GEOGATED(4), BT_REQUIRED(5),
    OUTSIDE_GRACE_PERIOD(6), INVALID_DEVICE(7), USER_SETTINGS_FAILED(8), NO_ACCESS(9), ENABLE_FAILED(10);

    companion object {
        fun of(n: Long) = entries.firstOrNull { it.number == n } ?: UNKNOWN
    }
}

/** The two styles the glasses take: Standard brings voices closer, Boosted further. */
enum class FocusStyle(val preset: Int) { STANDARD(1), BOOSTED(2) }

data class HearingState(
    val run: HearingAppState = HearingAppState.UNKNOWN,
    val cause: HearingCause = HearingCause.NONE,
    val style: FocusStyle? = null,
    /** How much louder the voice is, -2 to 2. */
    val volume: Int? = null,
    val refusal: HearingRefusal? = null,
    val mode: HearingMode = HearingMode.UNSET,
    /** Whether hearing correction has a profile from a hearing test; null until the glasses say. */
    val fitted: Boolean? = null,
    val correction: CorrectionTone? = null,
    /** When the glasses last said anything here. */
    val at: Long = 0,
) {
    /** [feature]'s run: the hearing app runs one mode at a time. */
    fun runFor(feature: Feature): HearingAppState {
        val modes = if (feature == Feature.CONVERSATION_FOCUS) setOf(HearingMode.FOCUS, HearingMode.UNSET) else setOf(HearingMode.CORRECTION, HearingMode.CORRECTION_NARROW)
        return if (mode in modes) run else HearingAppState.OFF
    }

    // What the hearing features take.
    companion object {
        const val MIN_VOLUME = -2
        const val MAX_VOLUME = 2
        const val DEFAULT_VOLUME = 1
        const val MIN_TONE = -3
        const val MAX_TONE = 3
        const val MIN_DBHL = 10
        const val MAX_DBHL = 70
    }
}
