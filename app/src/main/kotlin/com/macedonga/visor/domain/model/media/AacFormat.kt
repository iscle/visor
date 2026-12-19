package com.macedonga.visor.domain.model.media

/** AAC-LC as the recorder and RTMP take it: [asc] is the AudioSpecificConfig. */
class AacFormat(val sampleRate: Int, val channels: Int, val asc: ByteArray)
