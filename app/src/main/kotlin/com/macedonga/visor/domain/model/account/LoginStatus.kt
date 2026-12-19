package com.macedonga.visor.domain.model.account

sealed interface LoginStatus {
    data object LoggedOut : LoginStatus
    data object Working : LoginStatus
    data object LoggedIn : LoginStatus
    data object Failed : LoginStatus
}
