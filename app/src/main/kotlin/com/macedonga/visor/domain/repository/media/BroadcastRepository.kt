package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.media.AacFormat
import com.macedonga.visor.domain.model.media.BroadcastState
import com.macedonga.visor.domain.model.media.BroadcastTarget
import kotlinx.coroutines.flow.StateFlow

/** The stream sent on to an RTMP server. */
interface BroadcastRepository {
    val state: StateFlow<BroadcastState>
    val running: Boolean
    fun start(target: BroadcastTarget, config: ByteArray, frameRate: Int, bitrate: Int, audio: () -> AacFormat?)
    fun stop()
}
