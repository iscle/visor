package com.macedonga.visor.domain.model.media

import kotlin.math.roundToInt

/** A capture's sensor logs, read; Y is up, roll and pitch come from the accelerometer. */
class SensorReading(
    val samples: Int,
    val rateHz: Float,
    val spanS: Float,
    /** Degrees; positive is the head tilted to its right. */
    val rollDeg: Float,
    /** Degrees; positive is looking down. */
    val pitchDeg: Float,
    /** m/s² at the shutter. */
    val accel: FloatArray,
    /** °/s at the shutter. */
    val gyroDps: FloatArray,
    val dieC: Float,
    /** Angular speed in °/s across the log, evenly spaced, [MOTION_POINTS] long. */
    val motion: FloatArray,
    /** Where the shutter falls in the log, 0 to 1, if known. */
    val shutterAt: Float?,
    /** The clip's frames, as a span of the log, 0 to 1. */
    val clip: ClosedFloatingPointRange<Float>?,
    /** Exposure of each frame (one for a still), in nanoseconds. */
    val exposuresNs: List<Long>,
    /** The fastest the head turned, sample by sample. */
    val peakDps: Float,
) {

    companion object {
        const val MOTION_POINTS = 120
    }
}

/** 1/60 s, or 0.5 s for the long ones, in the unit [seconds]. */
fun exposureWords(ns: Long, seconds: String): String {
    val s = ns / 1e9
    return if (s >= 0.3) "%.1f %s".format(s, seconds) else "1/%d %s".format((1 / s).roundToInt().coerceAtLeast(1), seconds)
}
