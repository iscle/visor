package com.macedonga.visor.domain.repository.setup

/** The glasses as Visor's companion device, which lets Visor open apps and start from the background. */
interface CompanionRepository {
    /** Asks Android to say when the associated glasses appear. */
    fun observe()

    /** Whether to ask for the glasses at [address] as companion device now: true once per pair. */
    fun firstAsk(address: String): Boolean
}
