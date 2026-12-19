package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.media.StreamStats
import com.macedonga.visor.domain.model.media.VideoFrame
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** The stream's frames as they arrive. */
interface LiveFrameRepository {
    val frames: SharedFlow<VideoFrame>
    val codecConfig: StateFlow<ByteArray?>
    val stats: StateFlow<StreamStats>
}
