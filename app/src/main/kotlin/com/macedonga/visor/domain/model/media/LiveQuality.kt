package com.macedonga.visor.domain.model.media

/** One step of the automatic ladder. */
data class Rung(val quality: StreamQuality, val bitrate: Int, val frameRate: Int) {
    val words: String get() = "${quality.label}, ${bitrate / 1000} kbit/s, $frameRate fps"
}

/**
 * From the best a 2.4 GHz group has held (1080p at 4 Mbit/s and 30 fps) down to 360p at 600 kbit/s.
 * The 24 fps rung under it keeps the size and eases the bitrate first.
 */
val LADDER = listOf(
    Rung(StreamQuality.FULL_HD, 4_000_000, 30),
    Rung(StreamQuality.FULL_HD, 3_500_000, 24),
    Rung(StreamQuality.HIGH, 2_500_000, 30),
    Rung(StreamQuality.MEDIUM, 1_500_000, 30),
    Rung(StreamQuality.LOW, 1_000_000, 24),
    Rung(StreamQuality.VERY_LOW, 600_000, 24),
)
