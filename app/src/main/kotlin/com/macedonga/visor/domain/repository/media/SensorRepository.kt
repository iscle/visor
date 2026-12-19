package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.media.SensorReading
import java.io.File

/** The motion logs kept with a capture. */
interface SensorRepository {
    /** What the logs kept in [originals] say around the shutter; null without a usable one. */
    suspend fun read(originals: File, shutterNs: Long): SensorReading?
}
