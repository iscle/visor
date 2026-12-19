package com.macedonga.visor.domain.repository.glasses

import com.macedonga.visor.domain.model.glasses.IdentityBundle

/** The glasses this phone owns. */
interface IdentityRepository {
    fun all(): List<IdentityBundle>

    /** Forget the glasses with [serial]: their bundle goes, the others stay. */
    fun remove(serial: String)
}
