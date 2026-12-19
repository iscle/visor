package com.macedonga.visor.domain.model.glasses

/** Why a link would not open. */
enum class ConnectFailure {
    /** No Bluetooth on this phone at all. */
    BLUETOOTH_UNSUPPORTED,

    /** There is a radio and it is turned off. */
    BLUETOOTH_OFF,

    /** The app has not been given the Bluetooth permission. */
    PERMISSION_REFUSED,

    /** The address is not an address. A bug or a bad config, never the user's doing. */
    BAD_ADDRESS,

    /** The glasses are not bonded to this phone, so RFCOMM will not open. */
    NOT_PAIRED,

    /** Everything was in place and nothing answered. Asleep, in the case, out of range. */
    NO_ANSWER,
}
