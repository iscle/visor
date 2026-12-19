package com.macedonga.visor.domain.repository.media

/** The last moments of the stream, kept to be saved. */
interface ReplayRepository {
    /** How far back it reaches. */
    var windowUs: Long

    /** How much is held, in microseconds. */
    val heldUs: Long
}
