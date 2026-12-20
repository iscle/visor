package com.macedonga.visor.data.glasses.transport

import javax.inject.Inject
import javax.inject.Singleton

/** When a link last received, cheaply enough to sit on the read path of a video stream. */
@Singleton
class LinkMeter @Inject constructor() : WireLog {

    @Volatile
    var lastRxAt = 0L
        private set

    override fun trace(outbound: Boolean, frame: ByteArray) {
        if (outbound) return
        lastRxAt = System.currentTimeMillis()
    }
}
