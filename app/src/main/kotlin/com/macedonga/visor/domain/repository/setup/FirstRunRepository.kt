package com.macedonga.visor.domain.repository.setup

/** Whether the setup has ever been closed. */
interface FirstRunRepository {
    /** The first launch, before any glasses are set up or the setup was ever closed: it opens on the welcome. */
    val pending: Boolean
    fun done()
}
