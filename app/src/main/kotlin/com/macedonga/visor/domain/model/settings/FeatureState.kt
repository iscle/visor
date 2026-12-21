package com.macedonga.visor.domain.model.settings


/** Where a feature stands, from what the glasses last said. */
enum class Standing {
    /** Visor has not read the glasses' configuration yet, so it cannot tell. */
    UNKNOWN,
    OFF,

    /** Some of its switches are on, not all. */
    PARTLY,

    /** Being written. */
    SENDING,

    /** Sent; the glasses' configuration is being read to see whether they kept it. */
    CHECKING,

    /** Sent, with no reading since to say whether it landed. */
    UNCONFIRMED,

    /** The glasses kept their old values. */
    REFUSED,
    ON,

    /** The glasses hold no configuration Visor can read, so this switch is not theirs to change. */
    UNAVAILABLE,
}

/** What went wrong last: a table that did not go out, or a read the glasses did not answer. */
enum class FeatureFailure { NOT_READ, NOT_SENT }

/** What the screens read. */
data class FeaturesState(
    val standings: Map<Feature, Standing> = emptyMap(),
    /** Which way each feature was last turned, including what is still on its way: what its switch shows. */
    val wanted: Map<Feature, Boolean> = emptyMap(),
    /** The glasses' configuration is being read or written. */
    val busy: Boolean = false,
    /** Visor holds the glasses' configuration, which every MobileConfig switch needs. */
    val configRead: Boolean = false,
    /** Turned on with switches the glasses read when they start: waiting for a restart. */
    val restart: Set<Feature> = emptySet(),
    val problem: FeatureFailure? = null,
    /** The Meta product id of the pair, as [Feature.offeredOn] reads it. */
    val product: Int? = null,
    /** The device in the pair's build, as [Feature.gatesFor] reads it. */
    val device: String? = null,
)

/** The touchpad's tap and hold setting. */
internal const val HOLD_KEY = "tap_and_hold_mapping"

/** A value as the glasses report it against the one a feature wants: 1 and 1L, "true" and true. */
internal fun Any.matches(want: Any): Boolean = when (want) {
    is Boolean -> this == want || this.toString().equals(want.toString(), ignoreCase = true)
    is Number -> (this as? Number)?.toDouble() == want.toDouble() || this.toString() == want.toString()
    else -> this.toString() == want.toString()
}
