package com.macedonga.visor.domain.model.glasses

/** What one trust check says about the key. */
enum class Diagnosis {
    /** Trust completed and the canary answered. Nothing is wrong. */
    HEALTHY,

    /**
     * The glasses answered, the canary or their own credential, and did not accept ours. They no longer know
     * this key.
     */
    EVICTED,

    /** Nothing answered. This says nothing about the key, because nothing was asked. */
    LINK_DOWN,

    /** Trust reported success and the canary said nothing. */
    UNKNOWN;

    fun words(): String = when (this) {
        HEALTHY -> "the glasses accepted this phone's key and answered"
        EVICTED -> "the glasses answered but no longer accept this phone's key"
        LINK_DOWN -> "nothing answered, so nothing is known about the key"
        UNKNOWN -> "the key was accepted but the glasses did not answer the check"
    }

    companion object {
        /** The verdict from trust, the canary and the glasses' own credential. */
        fun of(trustOk: Boolean, canaryAnswered: Boolean, credentialReceived: Boolean): Diagnosis {
            if (!canaryAnswered) {
                // Glasses that refuse the key also withhold their EndLinkSetup, so the canary is never asked. Their own
                // credential arriving is the answer then: identity is working, and ours is what it turned down.
                if (!trustOk && credentialReceived) return Diagnosis.EVICTED
                // Nothing below identity is working, so nothing can be concluded about the key.
                return if (!trustOk) Diagnosis.LINK_DOWN else Diagnosis.UNKNOWN
            }
            return if (trustOk) Diagnosis.HEALTHY else Diagnosis.EVICTED
        }
    }
}

/** The bundle's recorded state after a check. */
fun BundleState.stateAfter(diagnosis: Diagnosis): BundleState = when (diagnosis) {
    Diagnosis.HEALTHY -> BundleState.VERIFIED
    Diagnosis.EVICTED -> BundleState.EVICTED
    Diagnosis.LINK_DOWN, Diagnosis.UNKNOWN -> this
}
