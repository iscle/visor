package com.macedonga.visor.domain.model.setup

/** Meta glasses the phone can hear or is bonded with. [rssi] is null for a bonded pair that is not advertising. */
data class NearbyPair(
    val address: String,
    val name: String,
    val rssi: Int?,
    /** Advertising that they take a new phone: pairing mode. */
    val pairing: Boolean,
    val bonded: Boolean,
)

/** Why a bond did not happen. */
class BondFailed(val why: Why) : Exception(why.name) {
    enum class Why { REFUSED, NO_ANSWER, BLUETOOTH_OFF }
}
