package com.macedonga.visor.domain.repository.glasses

import com.macedonga.visor.domain.model.glasses.GlassesLook
import com.macedonga.visor.domain.model.glasses.LookProblem
import kotlinx.coroutines.flow.StateFlow

/** Each pair's look from Meta's records. [Image] is the platform's picture. */
interface LookRepository<Image> {
    /** The look of the glasses Visor is set up for, once known. */
    val look: StateFlow<GlassesLook?>
    val asking: StateFlow<Boolean>
    val problem: StateFlow<LookProblem?>

    /** Every pair's look known so far, by serial: the home shows each pair as it is. */
    val all: StateFlow<Map<String, GlassesLook>>

    /** The lenses the person chose for [serial] over Meta's record, or null to go by Meta's. */
    fun lensChoice(serial: String): String?

    /**
     * Sets [serial]'s lenses to [lens], one of [LENS_NAMES], or back to Meta's record with null: lenses swapped at an
     * optician's, such as prescription ones, are not in Meta's records.
     */
    fun setLens(serial: String, lens: String?)

    /** Ask again now, whatever was answered before. */
    fun retry()

    /** Each pair as Meta pictures it, by serial: only in memory, asked for again at each launch. */
    val pictures: StateFlow<Map<String, Image>>
}
