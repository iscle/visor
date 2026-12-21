package com.macedonga.visor.domain.model.setup

/** A setup that stopped, and what the person is told about it. */
open class ProvisioningError(message: String, val failure: ProvisionFailure = ProvisionFailure.Stopped) : Exception(message)

/** 0x1042: the glasses already have an owner, and Meta's receipt names a different account. */
class WrongOwnerError : ProvisioningError("These glasses belong to another Meta account", ProvisionFailure.WrongOwner)

/** The steps a setup reports as it reaches each one, for the person watching it. */
enum class ProvisionStep {
    TOKEN,
    CONNECT,
    SECURE_LINK,
    IDENTITY,
    SKIP_CHALLENGE,
    PAIR_REQUEST,
    START_CHANGE_OWNER,
    /** The glasses still wait for a press of their button. */
    PRESS_BUTTON,
    PAIR,
    FINISH_CHANGE_OWNER;


    /** The setup steps in plain words, for the event log. */
    fun words(): String = when (this) {
        TOKEN -> "getting a pairing token from Meta"
        CONNECT -> "reaching the glasses over Bluetooth"
        SECURE_LINK -> "setting up the encrypted link"
        IDENTITY -> "asking the glasses who they are"
        SKIP_CHALLENGE -> "asking the glasses to skip the button press"
        PAIR_REQUEST -> "asking Meta to start the pairing"
        START_CHANGE_OWNER -> "handing the glasses the pending pairing"
        PRESS_BUTTON -> "waiting for a press of the glasses' button"
        PAIR -> "asking Meta to finish the pairing"
        FINISH_CHANGE_OWNER -> "the glasses saving this phone's key"
    }
}
