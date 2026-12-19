package com.macedonga.visor.data.media

import com.macedonga.visor.domain.model.media.SensorReading
import com.macedonga.visor.domain.repository.media.SensorRepository
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SensorLogs @Inject constructor() : SensorRepository {
    override suspend fun read(originals: File, shutterNs: Long): SensorReading? =
        withContext(Dispatchers.IO) { runCatching { readSensors(originals, shutterNs) }.getOrNull() }
}
