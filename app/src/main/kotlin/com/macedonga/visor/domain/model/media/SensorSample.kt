package com.macedonga.visor.domain.model.media

/** One IMU sample, ~960 Hz. Monotonic nanoseconds; m/s², rad/s, and the IMU die's own temperature in °C. */
class ImuSample(
    val timeNs: Long,
    val ax: Float, val ay: Float, val az: Float,
    val gx: Float, val gy: Float, val gz: Float,
    val dieC: Float,
)

/** One camera frame: the camera's own frame counter, the time on the IMU's clock, and the exposure. */
class FrameRecord(val frame: Int, val timeNs: Long, val exposureNs: Long)
