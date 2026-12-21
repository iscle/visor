package com.macedonga.visor.domain.repository.glasses

import com.macedonga.visor.domain.model.glasses.KnownPair
import kotlinx.coroutines.flow.StateFlow

/** The pairs set up on this phone. */
interface PairRepository {
    /** The pairs in the identity store; null until it has been read. */
    val saved: StateFlow<List<KnownPair>?>
    val shown: StateFlow<List<KnownPair>>

    /** The pair being looked at right now, if any. */
    val peeking: StateFlow<String?>
    fun refresh()

    /** Connect to [serial] instead of the pair connected now; not while the Live or an import has the glasses. */
    fun connect(serial: String)

    /** A quick look at [serial], a pair that is not connected: at most once a minute, never during a Live or an import. */
    fun peek(serial: String)
    fun stopPeek()
}
