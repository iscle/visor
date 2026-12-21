package com.macedonga.visor.data.glasses.connection

import kotlinx.coroutines.CoroutineScope

/** Something the glasses' service starts with each session, to keep in line with the connection while it runs. */
interface SessionWatcher {
    /** Starts watching in [scope], which ends with the service. */
    fun start(scope: CoroutineScope)
}
