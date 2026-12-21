package com.macedonga.visor.domain.model.glasses

/** The status of a save or remove: done. */
const val WIFI_STATUS_OK = 0

/** The status of a save: the glasses could not join with that passphrase. */
const val WIFI_STATUS_WRONG_PASSWORD = 6

/** How the glasses answered a save or remove of a Wi-Fi network. */
sealed interface WifiAnswer {
    data object Ok : WifiAnswer
    data object WrongPassword : WifiAnswer
    data class Refused(val code: Int) : WifiAnswer
    data object NoAnswer : WifiAnswer

    companion object {
        /** The answer for svc47's [status], null when none came. */
        fun of(status: Int?): WifiAnswer = when (status) {
            null -> NoAnswer
            WIFI_STATUS_OK -> Ok
            WIFI_STATUS_WRONG_PASSWORD -> WrongPassword
            else -> Refused(status)
        }
    }
}
