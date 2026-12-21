package com.macedonga.visor.domain.model.media

/** One step of the automatic ladder. */
data class Rung(val quality: StreamQuality, val bitrate: Int, val frameRate: Int) {
    val words: String get() = "${quality.label}, ${bitrate / 1000} kbit/s, $frameRate fps"
}

/**
 * The Meta app's own fallback ladder: 720p at 1 Mbit/s down to 360p, all at 30 fps. Higher qualities are only asked
 * for by hand.
 */
val LADDER = listOf(
    Rung(StreamQuality.HIGH, 1_000_000, 30),
    Rung(StreamQuality.MEDIUM, 750_000, 30),
    Rung(StreamQuality.LOW, 500_000, 30),
    Rung(StreamQuality.VERY_LOW, 270_000, 30),
)

/** Seconds between keyframes on the ladder, as the Meta app's ladder has it. */
const val LADDER_KEYFRAME_S = 3
