package com.macedonga.visor.data.media

import com.macedonga.visor.domain.model.media.FrameRecord
import com.macedonga.visor.domain.model.media.ImuSample
import com.macedonga.visor.domain.model.media.SensorReading
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/** The logs a capture kept in [originals], read around its shutter; null without a usable one. */
fun readSensors(originals: File, shutterNs: Long): SensorReading? {
    val imu = readImu(File(originals, Assembly.IMU)) ?: return null
    if (imu.size < 2) return null
    val frames = readFrames(File(originals, Assembly.FRAMES)).orEmpty()
    val t0 = imu.first().timeNs
    val t1 = imu.last().timeNs
    val span = (t1 - t0).coerceAtLeast(1)
    fun at(t: Long) = ((t - t0).toFloat() / span).coerceIn(0f, 1f)

    val shutter = shutterNs.takeIf { it in t0..t1 }
    // Around the shutter, ±40 ms; a video, all of it.
    val around =
        if (shutter != null) imu.filter { abs(it.timeNs - shutter) <= 40_000_000L } else imu
    val window = around.ifEmpty { imu }
    val ax = window.map { it.ax }.average().toFloat()
    val ay = window.map { it.ay }.average().toFloat()
    val az = window.map { it.az }.average().toFloat()
    val nearest = shutter?.let { s -> imu.minBy { abs(it.timeNs - s) } } ?: imu[imu.size / 2]

    return SensorReading(
        samples = imu.size,
        rateHz = (imu.size - 1) / (span / 1e9f),
        spanS = span / 1e9f,
        rollDeg = Math.toDegrees(atan2(-ax.toDouble(), ay.toDouble())).toFloat(),
        pitchDeg = Math.toDegrees(atan2(az.toDouble(), ay.toDouble())).toFloat(),
        accel = floatArrayOf(nearest.ax, nearest.ay, nearest.az),
        gyroDps = floatArrayOf(deg(nearest.gx), deg(nearest.gy), deg(nearest.gz)),
        dieC = nearest.dieC,
        motion = motion(imu, t0, span),
        shutterAt = shutter?.let(::at),
        clip = frames.takeIf { it.size > 1 }?.let { at(it.first().timeNs)..at(it.last().timeNs) },
        exposuresNs = frames.map(FrameRecord::exposureNs).filter { it > 0 },
        peakDps = imu.maxOf { it.speedDps() },
    )
}

/** Angular speed, averaged over each slice: the sensor's own tremor stays out of the line. */
private fun motion(imu: List<ImuSample>, t0: Long, span: Long): FloatArray {
    val sum = FloatArray(SensorReading.MOTION_POINTS)
    val count = IntArray(SensorReading.MOTION_POINTS)
    for (s in imu) {
        val i = (((s.timeNs - t0).toDouble() / span) * (SensorReading.MOTION_POINTS - 1)).toInt()
            .coerceIn(0, SensorReading.MOTION_POINTS - 1)
        sum[i] += s.speedDps()
        count[i]++
    }
    return FloatArray(SensorReading.MOTION_POINTS) { if (count[it] > 0) sum[it] / count[it] else 0f }
}

private fun deg(radPerS: Float) = Math.toDegrees(radPerS.toDouble()).toFloat()

private fun ImuSample.speedDps() = deg(sqrt(gx * gx + gy * gy + gz * gz))
