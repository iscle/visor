package com.macedonga.visor.data.media

import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.domain.model.media.Capture
import java.util.concurrent.ConcurrentHashMap

/**
 * Asks the glasses again for what of a capture did not come, as the Meta app's DeviceRedeliveryRequester does: the
 * whole capture when none of it came, else each missing asset, at most [MAX_TRIES] times a capture.
 */
class Redelivery {
    private val tries = ConcurrentHashMap<String, Int>()

    /** What to send for [capture] with the asset ids in [missing] still to come; null when none are or its tries are spent. */
    fun next(capture: Capture, missing: Set<String>): (suspend (DataXConnection) -> Unit)? {
        val ids = capture.wanted.map { it.id }.filter { it in missing }
        if (ids.isEmpty()) return null
        val tried = tries.getOrDefault(capture.handle, 0)
        if (tried >= MAX_TRIES) return null
        tries[capture.handle] = tried + 1
        if (ids.size == capture.wanted.size) return { it.requestRedelivery(capture.handle) }
        return { link -> for (id in ids) link.requestAsset(capture.handle, id) }
    }

    private companion object {
        const val MAX_TRIES = 3
    }
}
