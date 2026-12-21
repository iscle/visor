package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.developer.ROBUSTA
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.Shutter
import com.macedonga.visor.data.glasses.connection.VideoKind
import com.macedonga.visor.data.live.DefaultLiveRepository
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.domain.model.assistant.CameraAction
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.LivePhase
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** The glasses' camera for the assistant: the Live AI stream, and the photos and videos asked by voice. */
@Singleton
class AssistantCamera @Inject constructor(
    private val live: DefaultLiveRepository,
    private val shutter: Shutter,
    private val config: DefaultAssistantConfigRepository,
    private val glassesConfig: DefaultGlassesConfigRepository,
    private val connection: DefaultGlassesRepository,
) : LiveAiCamera {

    // A Live view already running is the camera; only a stream Live AI opened is Live AI's to close.
    override fun on() = live.startLiveAi()

    override fun off() {
        if (live.forLiveAi) live.stop()
    }

    override val frames: Flow<Boolean> =
        live.status.map { it.phase == LivePhase.RUNNING }.distinctUntilChanged()

    suspend fun act(action: CameraAction): Boolean = when (action) {
        CameraAction.TAKE_PHOTO -> {
            // The switch as the wearer left it, and the glasses told so: a value from before it went off does not count.
            check(config.config.value.voicePhotos) { VOICE_PHOTOS_OFF }
            check(glassesConfig.state.value.values[ROBUSTA] == true) { "the glasses are not set up for voice photos yet; try again in a minute" }
            shutter.photo()
        }

        CameraAction.RECORD_VIDEO, CameraAction.RECORD_HYPERLAPSE -> {
            check(!shutter.recording.first()) { "a video is already recording; stop it before starting another" }
            shutter.video(if (action == CameraAction.RECORD_HYPERLAPSE) VideoKind.HYPERLAPSE else VideoKind.VIDEO)
        }

        CameraAction.STOP_RECORDING -> {
            // Away, or before the glasses said what the camera does, stop() would answer "stopped" unasked.
            val state = connection.state.value
            check(state.link == LinkState.READY) { "the glasses are not connected" }
            check(state.deviceState?.camera != null) { "the glasses have not said whether they are recording" }
            shutter.stop()
        }
    }
}
