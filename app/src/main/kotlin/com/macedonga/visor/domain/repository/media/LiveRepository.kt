package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.glasses.DeviceState
import com.macedonga.visor.domain.model.media.LiveSettings
import com.macedonga.visor.domain.model.media.LiveStatus
import com.macedonga.visor.domain.model.media.Rung
import com.macedonga.visor.domain.model.media.StreamHealth
import com.macedonga.visor.domain.model.media.StreamQuality
import com.macedonga.visor.domain.model.media.VideoSize
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** The camera's live stream. */
interface LiveRepository {
    val receiver: LiveFrameRepository
    val outputs: LiveOutputRepository
    val running: StateFlow<Boolean>

    /** The size the decoder says the frames are. */
    val decodedSize: MutableStateFlow<VideoSize?>

    /** Frames not shown because one before them was lost, counted by the decoder's feeder. */
    val skipped: MutableStateFlow<Int>

    /** Frames the decoder put on screen in the last second. */
    val shownFps: MutableStateFlow<Int>

    /** How long the latest frame waited between arriving and going into the decoder. */
    val waitMs: MutableStateFlow<Long>
    val generation: StateFlow<Int>
    val status: StateFlow<LiveStatus>
    val since: StateFlow<Long>
    val device: StateFlow<DeviceState?>
    val rung: StateFlow<Rung?>
    val auto: StateFlow<Boolean>
    val health: StateFlow<StreamHealth>
    val stopped: SharedFlow<Long>
    val requested: StreamQuality
    val suggestGlassesHost: StateFlow<Boolean>

    /** The Live view's start: over Wi-Fi, automatic quality unless the settings fix one. */
    fun start(settings: LiveSettings)
    fun stop()

    /** The stream that runs on the phone's group or a Wi-Fi network goes on over the glasses' own network instead. */
    fun useGlassesHost()

    /**
     * Configure the stream again with the same settings. The Meta app does this mid-stream to change
     * bitrate; the encoder restarts on a keyframe, which is what a stalled decoder needs.
     */
    fun requestKeyframe()

    /**
     * A photo from the camera while it streams, as the glasses encode it: a HEIC at their frame-capture size.
     * Asked for with a UserEventNotification; null if none came in a few seconds.
     */
    suspend fun capturePhoto(): ByteArray?

    /** A line in the log from outside, such as the decoder. */
    fun note(text: String)
}
