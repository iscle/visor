package com.macedonga.visor.domain.model.media

/** Where a broadcast goes: a server address like rtmp://a.rtmp.youtube.com/live2 and its stream key. */
data class BroadcastTarget(val url: String, val key: String, val codec: BroadcastCodec)

/** A broadcast's way out. [problem] is what the last try ran into, in the server's or the phone's words. */
sealed interface BroadcastState {
    data object Off : BroadcastState
    data object Connecting : BroadcastState

    /** On air [since], by the wall clock, sending [kbps] over the last second. */
    data class Live(val since: Long, val kbps: Int = 0) : BroadcastState
    data class Reconnecting(val problem: String) : BroadcastState
    data class Failed(val problem: String) : BroadcastState

    /** Starting, on air or getting back on: not off, not given up. */
    val airing: Boolean get() = this != Off && this !is Failed
}
