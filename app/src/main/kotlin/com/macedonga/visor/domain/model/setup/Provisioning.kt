package com.macedonga.visor.domain.model.setup

open class ProvisioningError(message: String) : Exception(message)

/** 0x1042: the glasses already have an owner, and Meta's receipt names a different account. */
class WrongOwnerError : ProvisioningError("These glasses belong to another Meta account")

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
    FINISH_CHANGE_OWNER,
}

/** The setup steps in plain words, for the event log. */
fun ProvisionStep.words(): String = when (this) {
    ProvisionStep.TOKEN -> "getting a pairing token from Meta"
    ProvisionStep.CONNECT -> "reaching the glasses over Bluetooth"
    ProvisionStep.SECURE_LINK -> "setting up the encrypted link"
    ProvisionStep.IDENTITY -> "asking the glasses who they are"
    ProvisionStep.SKIP_CHALLENGE -> "asking the glasses to skip the button press"
    ProvisionStep.PAIR_REQUEST -> "asking Meta to start the pairing"
    ProvisionStep.START_CHANGE_OWNER -> "handing the glasses the pending pairing"
    ProvisionStep.PRESS_BUTTON -> "waiting for a press of the glasses' button"
    ProvisionStep.PAIR -> "asking Meta to finish the pairing"
    ProvisionStep.FINISH_CHANGE_OWNER -> "the glasses saving this phone's key"
}
