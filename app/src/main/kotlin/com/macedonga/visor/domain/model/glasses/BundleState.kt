package com.macedonga.visor.domain.model.glasses

/** The recorded state of a bundle, explicit rather than inferred; [value] is what is stored. */
enum class BundleState(val value: String) {
    UNVERIFIED("unverified"),
    VERIFIED("verified"),
    EVICTED("evicted"),
    ;

    companion object {
        fun of(value: String): BundleState? = entries.firstOrNull { it.value == value }
    }
}
