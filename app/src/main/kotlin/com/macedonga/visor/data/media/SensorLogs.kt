package com.macedonga.visor.data.media

import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.media.SensorReading
import com.macedonga.visor.domain.repository.media.SensorRepository
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

class SensorLogs @Inject constructor(@param:IoDispatcher private val ioDispatcher: CoroutineDispatcher) : SensorRepository {
    override suspend fun read(originals: File, shutterNs: Long): SensorReading? =
        withContext(ioDispatcher) {
            runCatching {
                readSensors(
                    originals,
                    shutterNs
                )
            }.getOrNull()
        }
}
