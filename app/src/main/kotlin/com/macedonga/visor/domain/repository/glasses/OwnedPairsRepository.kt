package com.macedonga.visor.domain.repository.glasses

import com.macedonga.visor.domain.model.glasses.KnownPair

/** The glasses this phone owns. */
interface OwnedPairsRepository {
    suspend fun pairs(): List<KnownPair>

    /** Forget the glasses with [serial]: their bundle goes, the others stay. */
    suspend fun remove(serial: String)
}
