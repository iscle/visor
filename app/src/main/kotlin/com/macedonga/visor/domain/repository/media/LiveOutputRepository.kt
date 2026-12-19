package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.media.AacFormat
import com.macedonga.visor.domain.model.media.RecordStart
import com.macedonga.visor.domain.model.media.RecordingState
import kotlinx.coroutines.flow.StateFlow

/** Where the stream goes besides the screen. */
interface LiveOutputRepository {
    val replay: ReplayRepository
    val broadcast: BroadcastRepository

    /** The stream's codec config and audio format, null until they came. */
    val config: ByteArray?
    val aac: AacFormat?
    val recording: StateFlow<RecordingState?>

    /** The glasses' microphones in the phone's speaker. */
    var listening: Boolean

    /** Starts writing an MP4 from the next keyframe. */
    suspend fun startRecording(): RecordStart
    suspend fun stopRecording(): String?

    /** What the replay ring holds, written out as its own video. Null if there was nothing to save; throws if the phone refused the file. */
    suspend fun saveReplay(): String?

    /** The picture now, decoded from the ring and saved to the photos album. */
    suspend fun saveFrame(): String?

    /** A photo into the photos album, as the gallery lists it: a JPEG from the screen, or the glasses' own HEIC. */
    suspend fun savePhoto(bytes: ByteArray, takenAt: Long, heic: Boolean = false): String?
}
